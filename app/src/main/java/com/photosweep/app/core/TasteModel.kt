package com.photosweep.app.core

import kotlin.math.abs
import kotlin.math.sqrt

/** 用户反馈标签常量与偏好调整超参（纯 JVM，可单测标定） */
object Taste {
    /** 保留：标记后，相似照片会受到保护、降权 */
    const val KEEP = 1
    /** 可删：标记后，相似照片会被加权、更容易被推荐 */
    const val DELETE = -1
    /** 由用户反馈推上候选、但原本没有语义类别的照片使用的占位 label */
    const val FEEDBACK_CLASS = "feedback"

    /** 图像-图像余弦低于该值视为无关，完全不施加影响 */
    const val SIM_FLOOR = 0.80f
    /** 达到该相似度时影响达到满额 */
    const val SIM_FULL = 0.95f
    /** 保留一例最多把 margin 拉低 0.09（足以保护当前最强的 tier1 候选） */
    const val KEEP_GAIN = 0.09f
    /** 可删一例最多把 margin 抬高 0.05 */
    const val DELETE_GAIN = 0.05f
}

data class TasteExample(
    val photoId: Long,
    val label: Int,
    val category: String?,
    val vec: FloatArray,
)

/** 单张照片相对反馈记忆库的相似度与加权结果 */
data class TasteDelta(
    val simKeep: Float,
    val simDelete: Float,
    val keepBoost: Float,
    val deleteBoost: Float,
) {
    /** 应叠加到原 margin 上的净变化 */
    val net: Float get() = deleteBoost - keepBoost

    companion object {
        val ZERO = TasteDelta(0f, 0f, 0f, 0f)
    }
}

/**
 * 端侧反馈记忆库（kNN / exemplar memory bank）：
 * 保留反馈里与当前照片最相似的“保留样本”会降低删除边际（保护），
 * “可删样本”会抬高删除边际（推荐）。相似度低于 SIM_FLOOR 的旧照片完全不受影响。
 */
class TasteModel(examples: List<TasteExample>) {
    private val keepVecs: List<FloatArray>
    private val deleteVecs: List<FloatArray>

    val keepCount: Int get() = keepVecs.size
    val deleteCount: Int get() = deleteVecs.size
    val isEmpty: Boolean get() = keepVecs.isEmpty() && deleteVecs.isEmpty()

    init {
        val active = examples.filter { it.label == Taste.KEEP || it.label == Taste.DELETE }
        keepVecs = active.filter { it.label == Taste.KEEP }.map { normalize(it.vec) }
        deleteVecs = active.filter { it.label == Taste.DELETE }.map { normalize(it.vec) }
    }

    fun evaluate(embedding: FloatArray): TasteDelta {
        if (isEmpty) return TasteDelta.ZERO
        val simKeep = maxSim(keepVecs, embedding)
        val simDelete = maxSim(deleteVecs, embedding)
        return TasteDelta(
            simKeep = simKeep,
            simDelete = simDelete,
            keepBoost = ramp(simKeep) * Taste.KEEP_GAIN,
            deleteBoost = ramp(simDelete) * Taste.DELETE_GAIN,
        )
    }

    private fun maxSim(vecs: List<FloatArray>, x: FloatArray): Float {
        var m = 0f
        for (v in vecs) {
            val s = dot(v, x)
            if (s > m) m = s
        }
        return m
    }

    private fun ramp(sim: Float): Float =
        ((sim - Taste.SIM_FLOOR) / (Taste.SIM_FULL - Taste.SIM_FLOOR)).coerceIn(0f, 1f)

    private fun normalize(v: FloatArray): FloatArray {
        var n = 0f
        for (x in v) n += x * x
        n = sqrt(n)
        if (n <= 1e-8f) return v
        return FloatArray(v.size) { v[it] / n }
    }
}

/** 在原 PrototypeModel 语义判定上叠加用户偏好；纯 JVM，可单测 */
object VerdictAdjuster {
    data class Adjusted(
        val verdict: Verdict,
        val delta: TasteDelta,
        /** 被“保留”偏好保护（保留影响大于可删影响），重复组成员也必须隐藏 */
        val keepProtected: Boolean = false,
    )

    fun tierFor(margin: Float, thresholds: Thresholds): Int = when {
        margin >= thresholds.marginCertain -> 1
        margin >= thresholds.marginHigh -> 2
        margin >= thresholds.marginMid -> 3
        else -> 0
    }

    fun adjust(
        base: Verdict,
        embedding: FloatArray,
        taste: TasteModel?,
        thresholds: Thresholds,
    ): Adjusted {
        if (taste == null || taste.isEmpty) return Adjusted(base, TasteDelta.ZERO)
        val delta = taste.evaluate(embedding)
        if (abs(delta.net) < 1e-6f) return Adjusted(base, delta)
        val margin = base.margin + delta.net
        val tier = tierFor(margin, thresholds)
        val protected = delta.keepBoost > 0f && delta.keepBoost > delta.deleteBoost
        if (tier == 0) {
            return Adjusted(Verdict(null, base.score, margin, 0), delta, protected)
        }
        val label = base.label ?: Taste.FEEDBACK_CLASS
        return Adjusted(Verdict(label, base.score, margin, tier), delta, protected)
    }

    fun reason(proto: PrototypeModel, base: Verdict, adjusted: Adjusted): String? {
        val v = adjusted.verdict
        if (v.label == null) return null
        if (v.label == Taste.FEEDBACK_CLASS) {
            return "按你的反馈 · 与标记可删的照片相似 ${"%.3f".format(adjusted.delta.simDelete)} · 边际 +${"%.3f".format(v.margin)}"
        }
        val baseReason = proto.reason(v.label, v.score, v.margin)
        val changed = v.tier != base.tier || abs(v.margin - base.margin) > 1e-4f
        return if (changed) "$baseReason · 已参考你的偏好" else baseReason
    }
}
