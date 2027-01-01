package com.photosweep.app.pipeline

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.MediaStore
import com.photosweep.app.core.DupCluster
import com.photosweep.app.core.Half
import com.photosweep.app.core.PrototypeModel
import com.photosweep.app.core.TasteModel
import com.photosweep.app.core.VerdictAdjuster
import com.photosweep.app.data.PhotoDao
import com.photosweep.app.data.PhotoEntity
import com.photosweep.app.ml.SiglipEmbedder
import com.photosweep.app.ml.ThumbLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 全量单级流水线：每张照片同一条路径
 *   缩略图 → SigLIP 视觉塔(NPU/CPU) → 768 维 fp16 向量入库 → 原型余弦打分 → 阈值分档
 * 全部推理结束后再做一次 LSH 近重复聚类。
 * 不做任何规则预筛、抽样或跳过。
 */
class ScanPipeline(
    private val context: Context,
    private val dao: PhotoDao,
    private val proto: PrototypeModel,
    private val taste: TasteModel = TasteModel(emptyList()),
    private val embedderProvider: suspend () -> SiglipEmbedder,
    private val isPaused: () -> Boolean,
    private val isStopped: () -> Boolean,
    private val onState: (PipelineState) -> Unit,
) {
    private var state = PipelineState()

    private fun emit(transform: (PipelineState) -> PipelineState = { it }) {
        state = transform(state)
        onState(state)
    }

    suspend fun run() {
        try {
            emit { it.copy(phase = Phase.RUNNING, message = "加载本地模型…") }
            val embedder = embedderProvider()
            // 上次失败（解码/内存等偶发原因）的照片在续跑时重试
            withContext(Dispatchers.IO) { dao.retryFailed() }
            val synced = withContext(Dispatchers.IO) { syncMediaStore() }

            emit {
                it.copy(
                    phase = Phase.RUNNING, total = synced.total, done = synced.done, failed = synced.failed,
                    message = "全量推理中 · 共 ${synced.total} 张",
                )
            }

            val t0 = SystemClock.elapsedRealtime()
            var processed = 0
            var done = synced.done
            var failed = synced.failed
            var lastNotify = 0L

            outer@ while (!isStopped()) {
                while (isPaused() && !isStopped()) {
                    if (state.phase != Phase.PAUSED) emit { it.copy(phase = Phase.PAUSED, message = "已暂停") }
                    delay(300)
                }
                if (isStopped()) break
                if (state.phase == Phase.PAUSED) emit { it.copy(phase = Phase.RUNNING, message = "全量推理中") }

                val batch = withContext(Dispatchers.IO) { dao.pending(BATCH) }
                if (batch.isEmpty()) break
                for (p in batch) {
                    currentCoroutineContext().ensureActive()
                    if (isStopped()) break@outer
                    while (isPaused() && !isStopped()) {
                        if (state.phase != Phase.PAUSED) emit { it.copy(phase = Phase.PAUSED, message = "已暂停") }
                        emit { it.copy(runProcessed = processed) }
                        delay(300)
                    }
                    try {
                        val bmp = withContext(Dispatchers.IO) { ThumbLoader.load(context, p.id) }
                        val vec = embedder.embed(bmp)
                        bmp.recycle()
                        val base = proto.score(vec)
                        val adjusted = VerdictAdjuster.adjust(base, vec, taste, proto.thresholds)
                        val v = adjusted.verdict
                        val reason = VerdictAdjuster.reason(proto, base, adjusted)
                        val baseReason = base.label?.let { proto.reason(it, base.score, base.margin) }
                        withContext(Dispatchers.IO) {
                            dao.saveEmbedding(
                                id = p.id, status = PhotoEntity.STATUS_EMBEDDED, vec = Half.encode(vec),
                                label = v.label, score = v.score, margin = v.margin, tier = v.tier, reason = reason,
                                keepProtected = adjusted.keepProtected,
                                baseLabel = base.label, baseScore = base.score, baseMargin = base.margin,
                                baseTier = base.tier, baseReason = baseReason, baseReady = true,
                            )
                        }
                        done++
                        processed++
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        withContext(Dispatchers.IO) {
                            dao.markFailed(p.id, t.message ?: t.javaClass.simpleName)
                        }
                        failed++
                    }
                    val elapsed = (SystemClock.elapsedRealtime() - t0) / 1000.0
                    val speed = if (elapsed > 0.2) processed / elapsed else 0.0
                    val remain = (state.total - done).coerceAtLeast(0)
                    val eta = if (speed > 0.01) (remain / speed).toLong() else -1
                    emit {
                        it.copy(
                            done = done, failed = failed, runProcessed = processed,
                            speedPerSec = speed, etaSeconds = eta,
                        )
                    }
                    lastNotify = SystemClock.elapsedRealtime()
                }

                // 温控：避免全量跑把手机烤热
                val temp = batteryTempC()
                if (temp >= TEMP_PAUSE) {
                    emit { it.copy(message = "机身 ${"%.0f".format(temp)}℃ 偏热，降温 30 秒…") }
                    delay(30_000)
                } else if (temp >= TEMP_THROTTLE) {
                    delay(1_500)
                }
                kotlinx.coroutines.yield()
            }

            if (isStopped()) {
                emit { it.copy(phase = Phase.STOPPED, message = "已停止 · 已保留进度，可继续") }
                return
            }

            emit { it.copy(phase = Phase.ANALYZING, message = "全量推理完成 · 正在聚类重复照片…") }
            val (groupCount, memberCount) = withContext(Dispatchers.IO) { analyzeDuplicates() }
            emit {
                it.copy(
                    phase = Phase.DONE, done = done, failed = failed, runProcessed = processed,
                    message = "已完成 · 共 $done 张 · 重复组 $groupCount 组（${memberCount} 张）",
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            emit { it.copy(phase = Phase.ERROR, message = "出错：${t.message ?: t.javaClass.simpleName}") }
        }
    }

    // ---------- MediaStore 同步（只读索引，不移动任何文件） ----------

    private data class SyncResult(val total: Int, val done: Int, val failed: Int)

    private suspend fun syncMediaStore(): SyncResult {
        val rows = queryMedia()
        val existing = dao.allIds().toSet()
        val mediaIds = rows.mapTo(HashSet()) { it.id }
        existing.filter { it !in mediaIds }.chunked(500).forEach { dao.deleteIds(it) }
        rows.chunked(200).forEach { dao.insertAll(it) }
        return SyncResult(dao.countAll(), dao.countEmbedded(), 0)
    }

    private fun queryMedia(): List<PhotoEntity> {
        val cr = context.contentResolver
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.SIZE,
        )
        val selection = "${MediaStore.MediaColumns.IS_TRASHED} = 0 AND ${MediaStore.MediaColumns.SIZE} > 0"
        val out = ArrayList<PhotoEntity>()
        cr.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            null,
            "${MediaStore.Images.Media._ID} ASC",
        )?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val iName = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val iPath = c.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)
            val iTaken = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val iAdded = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val iW = c.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val iH = c.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
            val iSize = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            while (c.moveToNext()) {
                val taken = if (c.isNull(iTaken)) 0L else c.getLong(iTaken)
                val date = if (taken > 0) taken else c.getLong(iAdded) * 1000L
                out.add(
                    PhotoEntity(
                        id = c.getLong(iId),
                        name = c.getString(iName) ?: "IMG_${c.getLong(iId)}",
                        path = if (c.isNull(iPath)) "" else c.getString(iPath),
                        dateTaken = date,
                        width = c.getInt(iW),
                        height = c.getInt(iH),
                        sizeBytes = c.getLong(iSize),
                    )
                )
            }
        }
        return out
    }

    // ---------- 近重复聚类 ----------

    private suspend fun analyzeDuplicates(): Pair<Int, Int> {
        dao.clearDuplicates()
        val rows = dao.embeddedForCluster()
        val items = rows.mapNotNull { r -> r.vec?.let { DupCluster.Item(r.id, r.dateTaken, Half.decode(it)) } }
        val groups = DupCluster.cluster(items, proto.thresholds.dupCosine)
        var members = 0
        for (g in groups) {
            val leaderName = rows.firstOrNull { it.id == g.leaderId }?.name ?: "IMG_${g.leaderId}"
            dao.markDupLeader(g.leaderId, 1f)
            for ((id, sim) in g.simToLeader) {
                dao.markDupMember(
                    id, g.leaderId, sim,
                    "与「$leaderName」高度相似 ${"%.3f".format(sim)} · 保留组长，其余可清理",
                )
                members++
            }
        }
        return groups.size to members
    }

    private fun batteryTempC(): Float {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val t = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        return t / 10f
    }

    companion object {
        const val BATCH = 16
        const val TEMP_THROTTLE = 43f
        const val TEMP_PAUSE = 46f
    }
}
