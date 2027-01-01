package com.photosweep.app.pipeline

import com.photosweep.app.core.Half
import com.photosweep.app.core.PrototypeModel
import com.photosweep.app.core.Taste
import com.photosweep.app.core.TasteExample
import com.photosweep.app.core.TasteModel
import com.photosweep.app.core.Verdict
import com.photosweep.app.core.VerdictAdjuster
import com.photosweep.app.data.AppDatabase
import com.photosweep.app.data.BaseUpdate
import com.photosweep.app.data.VerdictUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/**
 * 反馈偏好与 Room 缓存的桥接：
 * 1. 为 v1.0.4 升级上来的旧行补齐原始（未叠加偏好）判定；
 * 2. 把 feedback 表转成纯 JVM 的 TasteModel；
 * 3. 用已缓存的 768 维向量对全库重算 effective 判定，无需重新跑 SigLIP 推理。
 */
class TasteRescorer(private val db: AppDatabase, private val proto: PrototypeModel) {
    private val mutex = Mutex()
    private val photoDao get() = db.photoDao()
    private val feedbackDao get() = db.feedbackDao()

    suspend fun loadTaste(): TasteModel = withContext(Dispatchers.IO) {
        mutex.withLock { loadTasteLocked() }
    }

    /** 补齐旧行 base 判定 + 载入偏好 + 重算全库，返回当前偏好模型 */
    suspend fun syncWithFeedback(): TasteModel = withContext(Dispatchers.IO) {
        mutex.withLock {
            backfillLocked()
            val taste = loadTasteLocked()
            rescoreLocked(taste)
            taste
        }
    }

    private suspend fun loadTasteLocked(): TasteModel {
        val examples = feedbackDao.all().asSequence()
            .filter { it.label == Taste.KEEP || it.label == Taste.DELETE }
            .take(MAX_EXAMPLES)
            .mapNotNull { f ->
                val vec = runCatching { normalize(Half.decode(f.vec)) }.getOrNull() ?: return@mapNotNull null
                TasteExample(f.photoId, f.label, f.category, vec)
            }
            .toList()
        return TasteModel(examples)
    }

    private suspend fun backfillLocked() {
        val rows = photoDao.missingBase()
        if (rows.isEmpty()) return
        val updates = rows.mapNotNull { row ->
            val vec = row.vec?.let { runCatching { Half.decode(it) }.getOrNull() } ?: return@mapNotNull null
            val b = proto.score(vec)
            BaseUpdate(
                id = row.id, label = b.label, score = b.score, margin = b.margin, tier = b.tier,
                reason = b.label?.let { proto.reason(it, b.score, b.margin) },
            )
        }
        if (updates.isNotEmpty()) photoDao.saveBases(updates)
    }

    private suspend fun rescoreLocked(taste: TasteModel) {
        val rows = photoDao.activeEmbedded()
        if (rows.isEmpty()) return
        val updates = ArrayList<VerdictUpdate>()
        for (row in rows) {
            val vec = row.vec?.let { runCatching { Half.decode(it) }.getOrNull() } ?: continue
            val base = Verdict(row.baseLabel, row.baseScore, row.baseMargin, row.baseTier)
            val adjusted = VerdictAdjuster.adjust(base, vec, taste, proto.thresholds)
            val v = adjusted.verdict
            val reason = VerdictAdjuster.reason(proto, base, adjusted)
            if (row.label != v.label || row.score != v.score || row.margin != v.margin ||
                row.tier != v.tier || row.reason != reason || row.keepProtected != adjusted.keepProtected
            ) {
                updates.add(
                    VerdictUpdate(
                        row.id, v.label, v.score, v.margin, v.tier, reason, adjusted.keepProtected,
                    )
                )
            }
        }
        if (updates.isNotEmpty()) photoDao.updateVerdicts(updates)
    }

    private fun normalize(v: FloatArray): FloatArray {
        var n = 0f
        for (x in v) n += x * x
        n = sqrt(n)
        if (n <= 1e-8f) return v
        return FloatArray(v.size) { v[it] / n }
    }

    companion object {
        /** 反馈记忆库上限：最多使用最近 256 条，避免极端情况下全库重算过慢 */
        const val MAX_EXAMPLES = 256
    }
}
