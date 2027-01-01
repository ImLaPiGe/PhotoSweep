package com.photosweep.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.photosweep.app.App
import com.photosweep.app.core.ActiveLearning
import com.photosweep.app.core.Half
import com.photosweep.app.core.Taste
import com.photosweep.app.data.FeedbackEntity
import com.photosweep.app.data.PhotoEntity
import com.photosweep.app.data.StatsRow
import com.photosweep.app.pipeline.PipelineStateHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class ReviewState(
    val active: Boolean = false,
    val items: List<PhotoEntity> = emptyList(),
    val index: Int = 0,
    val lastAction: String? = null,
) {
    val current: PhotoEntity? get() = items.getOrNull(index)
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val appCtx = app as App
    private val db = appCtx.db
    private val dao = db.photoDao()
    private val feedbackDao = db.feedbackDao()
    private val rescorer get() = appCtx.rescorer

    val pipeline = PipelineStateHolder.state
    val stats: StateFlow<StatsRow?> = dao.observeStats()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), null)
    val tier1: StateFlow<List<PhotoEntity>> = dao.observeTier(1)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), emptyList())
    val tier2: StateFlow<List<PhotoEntity>> = dao.observeTier(2)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), emptyList())
    val tier3: StateFlow<List<PhotoEntity>> = dao.observeTier(3)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), emptyList())
    val feedback: StateFlow<List<FeedbackEntity>> = feedbackDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), emptyList())

    private val _selected = MutableStateFlow<Set<Long>>(emptySet())
    val selected: StateFlow<Set<Long>> = _selected
    private var defaultsApplied = false

    private val _learnBusy = MutableStateFlow(false)
    val learnBusy: StateFlow<Boolean> = _learnBusy
    private val opsMutex = Mutex()
    private val activeOps = AtomicInteger(0)

    private fun beginOp() {
        _learnBusy.value = activeOps.incrementAndGet() > 0
    }

    private fun endOp() {
        _learnBusy.value = activeOps.decrementAndGet() > 0
    }

    private val _review = MutableStateFlow(ReviewState())
    val review: StateFlow<ReviewState> = _review
    private val skippedIds = HashSet<Long>()

    init {
        // 升级后补齐 base 判定；若已有本地反馈则用缓存向量立刻重算
        viewModelScope.launch {
            beginOp()
            try {
                opsMutex.withLock {
                    withContext(Dispatchers.IO) {
                        rescorer.syncWithFeedback()
                        pruneSelectionLocked()
                    }
                }
            } catch (_: Throwable) {
            } finally {
                endOp()
            }
        }
    }

    /** 首次拿到候选列表时，仅默认勾选“确定性 + 高置信”，中置信一律不预选 */
    fun applyDefaultSelection() {
        if (defaultsApplied) return
        val a = tier1.value
        val b = tier2.value
        if (a.isEmpty() && b.isEmpty()) return
        defaultsApplied = true
        _selected.value = (a + b).mapTo(HashSet()) { it.id }
    }

    fun toggle(id: Long) = _selected.update { if (id in it) it - id else it + id }
    fun setSelection(ids: Collection<Long>) { _selected.value = ids.toSet() }
    fun clearSelection() { _selected.value = emptySet() }

    // ---------- 端侧反馈学习 ----------

    /** 明确标记：Taste.KEEP 保留 / Taste.DELETE 可删。只存本机，立即重算全库判定 */
    fun setFeedback(photoId: Long, label: Int) {
        if (label != Taste.KEEP && label != Taste.DELETE) return
        viewModelScope.launch { applyFeedback(photoId, label) }
    }

    fun removeFeedback(photoId: Long) {
        viewModelScope.launch { applyFeedback(photoId, null) }
    }

    fun clearFeedback() {
        viewModelScope.launch {
            beginOp()
            try {
                opsMutex.withLock {
                    withContext(Dispatchers.IO) {
                        feedbackDao.clear()
                        rescorer.syncWithFeedback()
                        pruneSelectionLocked()
                    }
                }
            } finally {
                endOp()
            }
        }
    }

    private suspend fun applyFeedback(photoId: Long, label: Int?) {
        beginOp()
        try {
            opsMutex.withLock {
                withContext(Dispatchers.IO) {
                    when (label) {
                        Taste.KEEP, Taste.DELETE -> {
                            val p = dao.byId(photoId)
                            val vec = p?.vec
                            if (p != null && vec != null) {
                                feedbackDao.upsert(
                                    FeedbackEntity(
                                        photoId = photoId, label = label, name = p.name, dateTaken = p.dateTaken,
                                        category = p.label, createdAt = System.currentTimeMillis(), vec = vec.copyOf(),
                                    )
                                )
                                rescorer.syncWithFeedback()
                                pruneSelectionLocked()
                            }
                        }
                        null -> {
                            feedbackDao.delete(photoId)
                            rescorer.syncWithFeedback()
                            pruneSelectionLocked()
                        }
                    }
                }
            }
        } finally {
            endOp()
        }
    }

    private suspend fun pruneSelectionLocked() {
        val allowed = dao.candidateIds().toSet()
        _selected.update { it.intersect(allowed) }
    }

    // ---------- 主动学习：优先复查最拿不准的照片 ----------

    fun startReview() {
        skippedIds.clear()
        launchReview()
    }

    /** 本轮结束后再来一组：保留本轮跳过的 id，避免同一张反复出现 */
    fun nextReview() = launchReview()

    private fun launchReview() {
        viewModelScope.launch {
            beginOp()
            try {
                val items = opsMutex.withLock {
                    withContext(Dispatchers.IO) { buildReviewQueue() }
                }
                _review.value = ReviewState(active = true, items = items, index = 0)
            } finally {
                endOp()
            }
        }
    }

    private suspend fun buildReviewQueue(): List<PhotoEntity> {
        val pool = dao.reviewPool()
        val exclude = feedbackDao.all().mapTo(HashSet()) { it.photoId } + skippedIds
        val items = pool.mapNotNull { r ->
            val vec = r.vec?.let { runCatching { Half.decode(it) }.getOrNull() } ?: return@mapNotNull null
            ActiveLearning.Item(r.id, r.margin, vec)
        }
        val ids = ActiveLearning.pick(items, appCtx.proto.thresholds, exclude, ACTIVE_BATCH)
        if (ids.isEmpty()) return emptyList()
        val map = dao.byIds(ids).associateBy { it.id }
        return ids.mapNotNull { map[it] }
    }

    fun labelCurrent(label: Int) {
        if (label != Taste.KEEP && label != Taste.DELETE) return
        val st = _review.value
        val cur = st.current ?: return
        if (!st.active || _learnBusy.value) return
        viewModelScope.launch {
            beginOp()
            try {
                applyFeedback(cur.id, label)
                val refreshed = withContext(Dispatchers.IO) { refreshRows(st.items) }
                if (_review.value.active) {
                    _review.update { s ->
                        s.copy(
                            items = refreshed,
                            index = (s.index + 1).coerceAtMost(refreshed.size),
                            lastAction = if (label == Taste.KEEP) "已记住：保留 · 相似照片会受保护"
                            else "已记住：可删 · 相似照片会更容易被推荐",
                        )
                    }
                }
            } finally {
                endOp()
            }
        }
    }

    private suspend fun refreshRows(rows: List<PhotoEntity>): List<PhotoEntity> {
        if (rows.isEmpty()) return rows
        val ids = rows.map { it.id }
        val map = dao.byIds(ids).associateBy { it.id }
        return ids.mapNotNull { map[it] }
    }

    fun skipCurrent() {
        val st = _review.value
        val cur = st.current ?: return
        if (_learnBusy.value) return
        skippedIds.add(cur.id)
        _review.update {
            it.copy(index = (it.index + 1).coerceAtMost(it.items.size), lastAction = null)
        }
    }

    fun exitReview() {
        _review.value = ReviewState()
    }

    // ---------- 删除清单与标记回收 ----------

    /** 删除前把本次清单落到 app 私有目录，作为原索引凭据（原文件本身不动路径） */
    suspend fun writeManifest(ids: Set<Long>): File = withContext(Dispatchers.IO) {
        val rows = ids.toList().chunked(500).flatMap { dao.byIds(it) }
        val arr = JSONArray()
        for (p in rows) {
            val dupMember = p.dupLeader > 0 && p.dupLeader != p.id && !p.keepProtected
            arr.put(
                JSONObject()
                    .put("mediaId", p.id)
                    .put("name", p.name)
                    .put("relativePath", p.path)
                    .put("dateTaken", p.dateTaken)
                    .put("effectiveTier", if (dupMember) 1 else p.tier)
                    .put("label", if (dupMember) "duplicate" else p.label)
                    .put("score", p.score.toDouble())
                    .put("margin", p.margin.toDouble())
                    .put("reason", if (dupMember) p.dupReason ?: "" else p.reason ?: "")
                    .put("dupLeader", p.dupLeader)
                    .put("baseTier", p.baseTier)
                    .put("baseMargin", p.baseMargin.toDouble())
            )
        }
        val root = JSONObject()
            .put("exportedAt", System.currentTimeMillis())
            .put("app", "PhotoSweep")
            .put("model", "siglip-base-patch16-224-int8")
            .put("note", "原索引凭据：以下文件将被移入系统回收站，30 天内可在系统回收站恢复")
            .put("count", rows.size)
            .put("items", arr)
        val dir = File(getApplication<Application>().filesDir, "manifests").apply { mkdirs() }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val f = File(dir, "manifest_$ts.json")
        f.writeText(root.toString(2))
        f
    }

    /** 系统回收站确认后调用：只在本地索引里标记，不触碰任何文件 */
    fun markTrashed(ids: Set<Long>) {
        if (ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            ids.toList().chunked(500).forEach { dao.setTrashed(it, true) }
            _selected.update { it - ids }
        }
    }

    companion object {
        private const val ACTIVE_BATCH = 30

        fun factory(app: Application) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(app) as T
        }
    }
}
