package com.photosweep.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** 用 PC 端导出的真实图片向量，核对 Kotlin 打分与 Python 端一致（含 fp16 存储往返） */
class PrototypeModelTest {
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
                n = kotlin.math.sqrt(n)
                for (k in v.indices) v[k] /= n
                return v
            }
        }
        error("vector not found: $name")
    }

    @Test
    fun prototypeAssetIsWellFormed() {
        assertEquals(768, proto.embeddingDim)
        assertEquals(listOf("screenshot", "chat", "doc", "meme", "blurry", "blank"), proto.classes)
        assertTrue(proto.thresholds.dupCosine > 0.9f)
        assertEquals(768, vec("chat_screenshot").size)
    }

    @Test
    fun semanticScoresMatchPython() {
        // 强特征：聊天截图 / 文档翻拍 → 确定性（tier 1）
        val chat = proto.score(vec("chat_screenshot"))
        assertEquals("chat", chat.label); assertEquals(1, chat.tier)
        val doc = proto.score(vec("document"))
        assertEquals("doc", doc.label); assertEquals(1, doc.tier)
        // 明显但稍弱：表情包 / 纯黑 / 纯过曝 → 高置信（tier 2）
        val meme = proto.score(vec("meme"))
        assertEquals("meme", meme.label); assertEquals(2, meme.tier)
        val over = proto.score(vec("overexposed"))
        assertEquals("blank", over.label); assertEquals(2, over.tier)
        val black = proto.score(vec("blank_black"))
        assertEquals("blank", black.label); assertEquals(2, black.tier)
        // 正常照片与未达阈值的模糊图 → 不标记（tier 0）
        for (name in listOf("photo_1.jpg", "photo_3.jpg", "photo_4.jpg", "photo_5.jpg", "blurry", "near_dup", "rotated_copy")) {
            val v = proto.score(vec(name))
            assertEquals("$name 不应被标记", 0, v.tier)
        }
    }

    @Test
    fun duplicateVectorsAreCloseEnoughToCluster() {
        val base = vec("photo_1.jpg")
        val near = vec("near_dup")
        val rotated = vec("rotated_copy")
        assertTrue(dot(base, near) > 0.99f)
        assertTrue(dot(base, rotated) > 0.94f)
    }

    @Test
    fun dupClusterFindsOnlyTheBurstGroup() {
        val names = listOf(
            "photo_1.jpg", "near_dup", "rotated_copy", "photo_2.jpg", "photo_3.jpg",
            "chat_screenshot", "document", "meme", "blank_black", "overexposed",
        )
        val items = names.mapIndexed { idx, n -> DupCluster.Item(idx + 1L, 1000L * (idx + 1), vec(n)) }
        val groups = DupCluster.cluster(items, proto.thresholds.dupCosine)
        assertEquals(1, groups.size)
        val g = groups[0]
        assertEquals(1L, g.leaderId) // photo_1 时间最早 → 组长
        assertEquals(setOf(2L, 3L), g.memberIds.toSet())
        assertTrue(g.simToLeader.values.all { it >= 0.94f })
    }
}
