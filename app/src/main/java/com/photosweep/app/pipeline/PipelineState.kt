package com.photosweep.app.pipeline

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

enum class Phase { IDLE, RUNNING, PAUSED, STOPPED, ANALYZING, DONE, ERROR }

data class PipelineState(
    val phase: Phase = Phase.IDLE,
    val total: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    val runProcessed: Int = 0,
    val speedPerSec: Double = 0.0,
    val etaSeconds: Long = -1,
    val message: String = "",
) {
    val progress: Float get() = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
}

object PipelineStateHolder {
    val state = MutableStateFlow(PipelineState())
    fun update(transform: (PipelineState) -> PipelineState) = state.update(transform)
    fun set(s: PipelineState) { state.value = s }
}
