package com.photosweep.app.core

/**
 * IEEE-754 float16 编解码（Android 平台无原生 float16 转换）。
 * 用于把 768 维 float 向量以 1536 字节入库，2 万张照片约 30MB。
 */
object Half {
    fun fromFloat(f: Float): Short {
        val x = java.lang.Float.floatToRawIntBits(f)
        val sign = (x ushr 16) and 0x8000
        var exp = (x ushr 23) and 0xFF
        var mant = x and 0x7FFFFF
        return when {
            exp == 0xFF -> (sign or 0x7C00 or (if (mant != 0) 0x200 else 0)).toShort() // inf / nan
            exp == 0 -> sign.toShort() // float 次正规数与 0 统一为 0
            else -> {
                exp = exp - 127 + 15
                when {
                    exp >= 0x1F -> (sign or 0x7C00).toShort() // 溢出为 inf
                    exp <= 0 -> {
                        if (exp < -10) sign.toShort()
                        else {
                            mant = mant or 0x800000
                            val shift = 14 - exp
                            (sign or (mant ushr shift)).toShort()
                        }
                    }
                    else -> (sign or (exp shl 10) or (mant ushr 13)).toShort()
                }
            }
        }
    }

    fun toFloat(h: Short): Float {
        val bits = h.toInt() and 0xFFFF
        val sign = (bits and 0x8000) shl 16
        val exp = (bits ushr 10) and 0x1F
        val mant = bits and 0x3FF
        val out = when {
            exp == 0 -> {
                if (mant == 0) sign
                else {
                    var e = -14
                    var m = mant
                    while ((m and 0x400) == 0) {
                        m = m shl 1
                        e--
                    }
                    m = m and 0x3FF
                    sign or ((e + 127) shl 23) or (m shl 13)
                }
            }
            exp == 0x1F -> sign or 0x7F800000 or (mant shl 13)
            else -> sign or ((exp - 15 + 127) shl 23) or (mant shl 13)
        }
        return java.lang.Float.intBitsToFloat(out)
    }

    fun encode(vec: FloatArray): ByteArray {
        val shorts = ShortArray(vec.size) { fromFloat(vec[it]) }
        val bb = java.nio.ByteBuffer.allocate(vec.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.asShortBuffer().put(shorts)
        return bb.array()
    }

    fun decode(bytes: ByteArray): FloatArray {
        val bb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val shorts = ShortArray(bytes.size / 2)
        bb.asShortBuffer().get(shorts)
        return FloatArray(shorts.size) { toFloat(shorts[it]) }
    }
}
