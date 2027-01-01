package com.photosweep.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.sqrt

class TasteModelTest {
    private val proto: PrototypeModel = PrototypeModel.parse(File("src/main/assets/prototypes.json").readText())
    private val vectors: JSONObject = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("test_vectors.json")!!.readBytes().toString(Charsets.UTF_8)
    )

    private fun vec(name: String): FloatArray {
        val arr = vectors.getJSONArray("vectors")
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.getString("name") == name) {
                val raw = Base64.getDecoder().decode(o.getString("vecFp16"))
                val shorts = ShortArray(raw.size / 2)
                ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
                val v = FloatArray(shorts.size) { Half.toFloat(shorts[it]) }
                var n = 0f
                for (x in v) n += x * x
                n = sqrt(n)
                for (k in v.indices) v[k] /= n
                return v
            }
        }
        error("vector not found: $name")
    }

    private fun example(label: Int, vararg names: String): List<TasteExample> =
        names.mapIndexed { i, n -> TasteExample(photoId = i + 1L, label = label, category = null, vec = vec(n)) }

    @Test
    fun emptyTasteLeavesBaseVerdictUntouched() {
        val e = vec("chat_screenshot")
        val base = proto.score(e)
        val adj = VerdictAdjuster.adjust(base, e, TasteModel(emptyList()), proto.thresholds)
        assertEquals(base, adj.verdict)
        assertEquals(0f, adj.delta.net, 1e-6f)
    }

    @Test
    fun keepFeedbackProtectsExactAndSimilarPhotos() {
        // 用户把一张聊天截图标记为“保留”：同一张应被保护到不再推荐删除
        val chatVec = vec("chat_screenshot")
        val baseChat = proto.score(chatVec)
        assertEquals(1, baseChat.tier)
        val tasteChat = TasteModel(example(Taste.KEEP, "chat_screenshot"))
        val adjChat = VerdictAdjuster.adjust(baseChat, chatVec, tasteChat, proto.thresholds)
        assertEquals(0, adjChat.verdict.tier)
        assertNull(adjChat.verdict.label)
        assertNull(VerdictAdjuster.reason(proto, baseChat, adjChat))

        // 标记全黑误拍为保留：同类的过曝图（余弦约 0.90）也被保护，不再被判 blank
        val overVec = vec("overexposed")
        val baseOver = proto.score(overVec)
        assertEquals("blank", baseOver.label)
        assertEquals(2, baseOver.tier)
        val tasteBlank = TasteModel(example(Taste.KEEP, "blank_black"))
        val adjOver = VerdictAdjuster.adjust(baseOver, overVec, tasteBlank, proto.thresholds)
        assertTrue(adjOver.delta.simKeep > 0.85f)
        assertEquals(0, adjOver.verdict.tier)
        assertNull(adjOver.verdict.label)
        // 重复组成员是否被保护：保留影响占优时必须置位，否则 EFF_TIER 会把重复成员强行留在候选
        assertTrue(adjOver.keepProtected)
    }

    @Test
    fun deleteFeedbackPromotesWeaklyFlaggedPhoto() {
        // 模糊废片原本 tier0（margin 0.0284 低于 0.035）；用户明确标记可删后应进入自动推荐档
        val blurryVec = vec("blurry")
        val base = proto.score(blurryVec)
        assertEquals(0, base.tier)
        val taste = TasteModel(example(Taste.DELETE, "blurry"))
        val adj = VerdictAdjuster.adjust(base, blurryVec, taste, proto.thresholds)
        assertTrue(adj.delta.simDelete > 0.99f)
        assertEquals(2, adj.verdict.tier)
        assertEquals(Taste.FEEDBACK_CLASS, adj.verdict.label)
        val reason = VerdictAdjuster.reason(proto, base, adj)!!
        assertTrue(reason.contains("按你的反馈"))
        assertTrue(reason.contains("相似"))
    }

    @Test
    fun unrelatedFeedbackDoesNotChangeAnything() {
        // 被保留的是全黑图，正常聚餐照 photo_1 与其余弦仅 0.68（低于 SIM_FLOOR 0.80）
        val normalVec = vec("photo_1.jpg")
        val base = proto.score(normalVec)
        val taste = TasteModel(example(Taste.KEEP, "blank_black"))
        val adj = VerdictAdjuster.adjust(base, normalVec, taste, proto.thresholds)
        assertEquals(0f, adj.delta.net, 1e-6f)
        assertEquals(base.tier, adj.verdict.tier)
        assertEquals(base.margin, adj.verdict.margin, 1e-6f)
        assertFalse(adj.delta.keepBoost > 0f)
        assertFalse(adj.keepProtected)
    }

    @Test
    fun activeLearningPicksClosestToDecisionBoundaryAndDeduplicates() {
        val items = listOf(
            ActiveLearning.Item(1, 0.0921f, vec("chat_screenshot")), // 离边界很远
            ActiveLearning.Item(2, 0.0355f, vec("photo_1.jpg")),     // 距 marginMid 0.0005
            ActiveLearning.Item(3, 0.0552f, vec("photo_2.jpg")),     // 距 marginHigh 0.0002
            ActiveLearning.Item(4, 0.0345f, vec("photo_3.jpg")),     // 距 marginMid 0.0005
        )
        val picked = ActiveLearning.pick(items, proto.thresholds, emptySet(), limit = 3)
        assertEquals(listOf(3L, 2L, 4L), picked)

        val excluded = ActiveLearning.pick(items, proto.thresholds, excludeIds = setOf(3L), limit = 2)
        assertEquals(listOf(2L, 4L), excluded)

        // 连拍重复照片不能连着刷屏：与已选照片余弦 ≥0.92 的候选会被跳过
        val dupItems = listOf(
            ActiveLearning.Item(10, 0.0551f, vec("photo_1.jpg")),
            ActiveLearning.Item(11, 0.0552f, vec("near_dup")), // 与 photo_1 几乎相同
            ActiveLearning.Item(12, 0.0565f, vec("photo_2.jpg")),
        )
        assertEquals(listOf(10L, 12L), ActiveLearning.pick(dupItems, proto.thresholds, emptySet(), limit = 2))
    }
}
