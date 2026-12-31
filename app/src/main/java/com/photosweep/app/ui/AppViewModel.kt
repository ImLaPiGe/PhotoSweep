package com.photosweep.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.photosweep.app.App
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
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = (app as App).db.photoDao()

    val pipeline = PipelineStateHolder.state
    val stats: StateFlow<StatsRow?> = dao.observeStats()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), null)
    val tier1: StateFlow<List<PhotoEntity>> = dao.observeTier(1)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), emptyList())
    val tier2: StateFlow<List<PhotoEntity>> = dao.observeTier(2)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), emptyList())
    val tier3: StateFlow<List<PhotoEntity>> = dao.observeTier(3)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), emptyList())

    private val _selected = MutableStateFlow<Set<Long>>(emptySet())
    val selected: StateFlow<Set<Long>> = _selected
    private var defaultsApplied = false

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

    /** 删除前把本次清单落到 app 私有目录，作为原索引凭据（原文件本身不动路径） */
    suspend fun writeManifest(ids: Set<Long>): File = withContext(Dispatchers.IO) {
        val rows = ids.toList().chunked(500).flatMap { dao.byIds(it) }
        val arr = JSONArray()
        for (p in rows) {
            val dupMember = p.dupLeader > 0 && p.dupLeader != p.id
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
        fun factory(app: Application) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(app) as T
        }
    }
}
