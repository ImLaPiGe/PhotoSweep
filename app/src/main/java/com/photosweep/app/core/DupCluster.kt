package com.photosweep.app.core

import java.util.Random

/**
 * 近重复照片聚类：随机超平面 LSH（多表）+ 并查集。
 * 全量 N 张两两比较是 O(N²)，2 万张在手机上不可接受；LSH 把候选对压到 O(N)。
 * 纯 JVM，可单元测试。
 */
object DupCluster {
    data class Item(val id: Long, val dateTaken: Long, val vec: FloatArray)

    data class Group(
        val leaderId: Long,
        val memberIds: List<Long>,
        /** memberId -> 与 leader 的余弦相似度 */
        val simToLeader: Map<Long, Float>,
    )

    fun cluster(
        items: List<Item>,
        threshold: Float,
        tables: Int = 4,
        bits: Int = 10,
        seed: Long = 20261231L,
    ): List<Group> {
        if (items.size < 2) return emptyList()
        val n = items.size
        val dim = items[0].vec.size
        val rng = Random(seed)
        // 每表 bits 个随机超平面（标准正态）
        val planes = Array(tables) { Array(bits) { FloatArray(dim) { rng.nextGaussian().toFloat() } } }
        val buckets = Array(tables) { HashMap<Int, MutableList<Int>>() }
        for (i in 0 until n) {
            val v = items[i].vec
            for (t in 0 until tables) {
                var sig = 0
                val pl = planes[t]
                for (b in 0 until bits) {
                    if (dot(pl[b], v) > 0f) sig = sig or (1 shl b)
                }
                buckets[t].getOrPut(sig) { ArrayList() }.add(i)
            }
        }
        val union = IntArray(n) { it }
        fun find(x: Int): Int {
            var r = x
            while (union[r] != r) r = union[r]
            var c = x
            while (union[c] != c) {
                val next = union[c]
                union[c] = r
                c = next
            }
            return r
        }
        fun union2(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) union[ra] = rb
        }
        // 候选对校验
        for (t in 0 until tables) {
            for ((_, list) in buckets[t]) {
                if (list.size < 2) continue
                for (i in 0 until list.size) {
                    for (j in i + 1 until list.size) {
                        val a = list[i]
                        val b = list[j]
                        if (find(a) == find(b)) continue
                        if (dot(items[a].vec, items[b].vec) >= threshold) union2(a, b)
                    }
                }
            }
        }
        val groups = HashMap<Int, MutableList<Int>>()
        for (i in 0 until n) groups.getOrPut(find(i)) { ArrayList() }.add(i)
        val out = ArrayList<Group>()
        for ((_, idxList) in groups) {
            if (idxList.size < 2) continue
            // 组内保留拍摄时间最早的一张（同时间取小 id）
            val leaderIdx = idxList.minWithOrNull(compareBy<Int>({ items[it].dateTaken }, { items[it].id }))!!
            val leader = items[leaderIdx]
            val sims = LinkedHashMap<Long, Float>()
            for (i in idxList) {
                if (i == leaderIdx) continue
                sims[items[i].id] = dot(items[i].vec, leader.vec)
            }
            out.add(Group(leader.id, idxList.filter { it != leaderIdx }.map { items[it].id }, sims))
        }
        return out.sortedBy { it.leaderId }
    }
}
