package com.photosweep.app.ml

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections

/**
 * SigLIP-base-patch16-224（int8 量化）视觉塔，ONNX Runtime 本地推理。
 * 输入 pixel_values [1,3,224,224]，取 pooler_output [1,768] 后做 L2 归一化。
 * 不依赖任何网络、不依赖 Android 专有 ML SDK。
 */
class SiglipEmbedder private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
) : Closeable {

    private val inputName: String = session.inputNames.first()
    private val outputName: String =
        if (session.outputNames.contains("pooler_output")) "pooler_output" else session.outputNames.first()

    fun embed(bitmap: Bitmap): FloatArray {
        val buf = preprocess(bitmap)
        OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())).use { tensor ->
            session.run(Collections.singletonMap(inputName, tensor)).use { result ->
                val opt = result.get(outputName)
                val value = opt.orElse(null) ?: result.get(0)
                val rows = (value as OnnxTensor).value as Array<FloatArray>
                val v = rows[0].copyOf()
                var norm = 0f
                for (x in v) norm += x * x
                norm = kotlin.math.sqrt(norm).coerceAtLeast(1e-12f)
                for (i in v.indices) v[i] /= norm
                return v
            }
        }
    }

    override fun close() {
        session.close()
    }

    /**
     * 建会话后先用常值输入跑通一遍。原因：部分 EP（实测 XNNPACK）建图时会把
     * ConvInteger('/vision_model/embeddings/patch_embedding/Conv_quant') 划进自己的分区，
     * 但运行时没有对应 kernel，直接抛 ORT_NOT_IMPLEMENTED；提前自检才能暴露并保证可用。
     */
    private fun selfTest() {
        val n = 3 * SIZE * SIZE
        val buf = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until n) buf.put(0.1f)
        buf.rewind()
        OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())).use { tensor ->
            session.run(Collections.singletonMap(inputName, tensor)).use { result ->
                val value = result.get(outputName).orElse(null) ?: result.get(0)
                val rows = (value as OnnxTensor).value as Array<FloatArray>
                require(rows[0].size == DIM && rows[0].all { it.isFinite() }) { "模型自检输出异常" }
            }
        }
    }

    companion object {
        const val MODEL_ID = "siglip-base-patch16-224-int8"
        const val PREPROCESS_VER = "v3_convfp32_squash224_halfnorm_prompts3"
        const val SIZE = 224
        private const val ASSET_MODEL = "models/siglip_vision_int8.onnx"
        private const val MODEL_FILE = "siglip_vision_int8.onnx"
        private const val DIM = 768

        @Volatile
        private var cached: SiglipEmbedder? = null

        /** 进程内单例；首次调用会把 assets 里的模型拷贝到 filesDir（~90MB）再建会话 */
        fun load(context: Context): SiglipEmbedder {
            cached?.let { return it }
            synchronized(this) {
                cached?.let { return it }
                val model = ensureModelFile(context.applicationContext)
                val env = OrtEnvironment.getEnvironment()
                val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
                val session = createSession(env, model, threads)
                val embedder = SiglipEmbedder(env, session)
                runCatching { embedder.selfTest() }.onFailure { err ->
                    embedder.close()
                    throw IllegalStateException("模型自检失败（CPU EP 不可用）：${err.message}", err)
                }
                return embedder.also { cached = it }
            }
        }

        private fun ensureModelFile(context: Context): File {
            val dir = File(context.filesDir, "models").apply { mkdirs() }
            val out = File(dir, MODEL_FILE)
            val am = context.assets
            val assetSize = am.openFd(ASSET_MODEL).use { it.length }
            if (out.exists() && out.length() == assetSize) return out
            val tmp = File(dir, "$MODEL_FILE.tmp")
            am.open(ASSET_MODEL).use { input ->
                tmp.outputStream().use { output -> input.copyTo(output, 1 shl 20) }
            }
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) {
                tmp.copyTo(out, overwrite = true)
                tmp.delete()
            }
            return out
        }

        private fun createSession(env: OrtEnvironment, model: File, threads: Int): OrtSession {
            // 只用默认 CPU EP（MLAS）：已实测本模型 int8 的 ConvInteger 节点走 XNNPACK 会报 ORT_NOT_IMPLEMENTED，
            // 而 CPU EP 有完整 ConvInteger/MatMulInteger kernel（与 PC 端验证时的执行后端一致）。
            return OrtSession.SessionOptions().use { opts ->
                opts.setIntraOpNumThreads(threads)
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                env.createSession(model.absolutePath, opts)
            }
        }
    }
}

/** SigLIP 预处理：直接缩放到 224×224（不裁切），(x/255 - 0.5)/0.5，NCHW */
internal fun preprocess(bitmap: Bitmap): java.nio.FloatBuffer {
    val size = SiglipEmbedder.SIZE
    val scaled = if (bitmap.width == size && bitmap.height == size) bitmap
    else Bitmap.createScaledBitmap(bitmap, size, size, true)
    val pixels = IntArray(size * size)
    scaled.getPixels(pixels, 0, size, 0, 0, size, size)
    if (scaled !== bitmap) scaled.recycle()
    val buf = ByteBuffer.allocateDirect(3 * size * size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    for (c in 0..2) {
        val shift = 16 - 8 * c
        for (p in pixels) {
            val v = ((p shr shift) and 0xFF) / 255f
            buf.put((v - 0.5f) / 0.5f)
        }
    }
    buf.rewind()
    return buf
}
