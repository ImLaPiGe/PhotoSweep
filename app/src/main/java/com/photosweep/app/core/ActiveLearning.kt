package com.photosweep.app.core

import kotlin.math.abs
import kotlin.math.min

/**
 * 主动学习：优先挑选“最拿不准”的照片请用户确认。
 * 不确定性 = margin 到最近决策边界（中置信阈值 / 自动勾选阈值）的距离，
 * 距离越小越值得问。按相似度去重，避免同一组连拍/截图连续刷屏。
 * 纯 JVM，可单测。
 */
object ActiveLearning {
    data class Item(val id: Long, val margin: Float, val vec: FloatArray?)

    fun uncertainty(margin: Float, thresholds: Thresholds): Float =
        min(abs(margin - thresholds.marginMid), abs(margin - thresholds.marginHigh))

    fun pick(
        items: List<Item>,
        thresholds: Thresholds,
        excludeIds: Set<Long>,
        limit: Int,
        maxSim: Float = 0.92f,
    ): List<Long> {
        if (limit <= 0) return emptyList()
        val sorted = items.asSequence()
            .filter { it.id !in excludeIds }
            .sortedWith(compareBy<Item> { uncertainty(it.margin, thresholds) }.thenBy { it.id })
        val picked = ArrayList<Item>()
        for (item in sorted) {
            if (picked.size >= limit) break
            val v = item.vec
            if (v != null && picked.any { p -> p.vec != null && dot(p.vec, v) >= maxSim }) continue
            picked.add(item)
        }
        return picked.map { it.id }
    }
}
