package com.photosweep.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HalfTest {
    @Test
    fun roundTripNormalValues() {
        val samples = floatArrayOf(0.5f, -0.5f, 1f, -2.25f, 0.00123f, 3.14159f, -0.7071f, 0.000244f)
        for (x in samples) {
            val y = Half.toFloat(Half.fromFloat(x))
            assertTrue("x=$x y=$y", abs(y - x) <= abs(x) * 0.002f + 1e-7f)
        }
    }

    @Test
    fun tinyValuesFlushToZeroAndInfinity() {
        assertEquals(0f, Half.toFloat(Half.fromFloat(1e-9f)), 0f)
        assertTrue(Half.toFloat(Half.fromFloat(1e9f)).isInfinite())
        assertEquals(0f, Half.toFloat(0.toShort()), 0f)
    }

    @Test
    fun byteEncodingRoundTrip() {
        val vec = floatArrayOf(0.1f, -0.2f, 0.3f, 0.4f)
        val back = Half.decode(Half.encode(vec))
        assertEquals(vec.size, back.size)
        for (i in vec.indices) assertTrue(abs(back[i] - vec[i]) < 1e-3f)
    }
}
