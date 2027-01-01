package com.photosweep.app.core

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** 判定阈值（来自 prototypes.json，允许离线重标定后不重新编译） */
data class Thresholds(
    val marginMid: Float,
    val marginHigh: Float,
    val marginCertain: Float,
    val dupCosine: Float,
)

/** 单张照片的语义判定结果。tier: 0 未命中 / 1 确定性 / 2 高置信 / 3 中置信 */
data class Verdict(
    val label: String?,
    val score: Float,
    val margin: Float,
    val tier: Int,
)

/**
 * SigLIP 零样本打分器：对每个可删除类取其“逐提示词向量余弦的最大值”，
 * 与 keep 基底类（正常照片）的最大值做差得到 margin，再按阈值分档。
 * 纯 JVM 实现，无 Android 依赖，可被单元测试直接验证。
 */
class PrototypeModel(
    val embeddingDim: Int,
    val classes: List<String>,
    val labelsZh: Map<String, String>,
    val promptTexts: Map<String, List<String>>,
    private val promptVectors: Map<String, List<FloatArray>>,
    val thresholds: Thresholds,
) {
    fun score(embedding: FloatArray): Verdict {
        require(embedding.size == embeddingDim) { "embedding 维度不匹配: ${embedding.size} != $embeddingDim" }
        var keepMax = -1f
        var bestClass = ""
        var bestScore = -1f
        for ((cls, vecs) in promptVectors) {
            var m = -1f
            for (v in vecs) {
                val s = dot(v, embedding)
                if (s > m) m = s
            }
            if (cls == KEEP) keepMax = m else if (m > bestScore) {
                bestScore = m
                bestClass = cls
            }
        }
        val margin = bestScore - keepMax
        val tier = when {
            margin >= thresholds.marginCertain -> 1
            margin >= thresholds.marginHigh -> 2
            margin >= thresholds.marginMid -> 3
            else -> 0
        }
        return Verdict(if (tier == 0) null else bestClass, bestScore, margin, tier)
    }

    fun zh(label: String): String = labelsZh[label] ?: when (label) {
        Taste.FEEDBACK_CLASS -> "你标记可删的相似照片"
        else -> label
    }

    fun reason(label: String, score: Float, margin: Float): String =
        "${zh(label)} · 相似度 ${"%.3f".format(score)} · 边际 +${"%.3f".format(margin)}"

    companion object {
        const val KEEP = "keep"

        fun decodeVector(b64: String): FloatArray {
            val raw = Base64.getDecoder().decode(b64)
            val fb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val out = FloatArray(fb.remaining())
            fb.get(out)
            return out
        }

        fun parse(json: String): PrototypeModel {
            val root = JSONObject(json)
            val dim = root.getInt("embeddingDim")
            val classes = root.getJSONArray("classes").let { a -> List(a.length()) { a.getString(it) } }
            val labels = mutableMapOf<String, String>()
            root.getJSONObject("labelsZh").let { o -> o.keys().forEach { k -> labels[k] = o.getString(k) } }
            val texts = mutableMapOf<String, List<String>>()
            root.getJSONObject("prompTexts").let { o ->
                o.keys().forEach { k ->
                    val a = o.getJSONArray(k)
                    texts[k] = List(a.length()) { a.getString(it) }
                }
            }
            val vecs = mutableMapOf<String, List<FloatArray>>()
            root.getJSONObject("promptVectors").let { o ->
                o.keys().forEach { k ->
                    val a = o.getJSONArray(k)
                    vecs[k] = List(a.length()) { decodeVector(a.getString(it)) }
                }
            }
            val t = root.getJSONObject("thresholds")
            val th = Thresholds(
                marginMid = t.getDouble("marginMid").toFloat(),
                marginHigh = t.getDouble("marginHigh").toFloat(),
                marginCertain = t.getDouble("marginCertain").toFloat(),
                dupCosine = t.getDouble("dupCosine").toFloat(),
            )
            return PrototypeModel(dim, classes, labels, texts, vecs, th)
        }
    }
}

internal fun dot(a: FloatArray, b: FloatArray): Float {
    var s = 0f
    for (i in a.indices) s += a[i] * b[i]
    return s
}
