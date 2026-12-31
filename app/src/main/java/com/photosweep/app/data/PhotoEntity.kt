package com.photosweep.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 一张系统相册图片的全部本地记录（不存原图，只存索引 + 向量 + 判定）。
 * 原索引 = MediaStore 的 _ID + RELATIVE_PATH，本表永不移动/改名原文件。
 */
@Entity(tableName = "photos")
data class PhotoEntity(
    @PrimaryKey val id: Long,
    val name: String,
    val path: String,
    val dateTaken: Long,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    /** 0 待推理 / 1 推理失败 / 2 已推理 */
    val status: Int = STATUS_PENDING,
    /** L2 归一化后的 768 维向量，fp16 小端序（1536 字节） */
    val vec: ByteArray? = null,
    /** 语义类别 id（chat / doc / ...）；重复照片沿用其自身语义类别或 null */
    val label: String? = null,
    val score: Float = 0f,
    val margin: Float = 0f,
    /** 语义判定档位：0 未命中 / 1 确定性 / 2 高置信 / 3 中置信 */
    val tier: Int = 0,
    val reason: String? = null,
    /** 重复组：组长（保留那张）的 mediaId；0 = 不属于重复组 */
    val dupGroup: Long = 0,
    /** 同组内除组长外的成员记录组长 id；组长自身 dupLeader = 自身 id */
    val dupLeader: Long = 0,
    val dupSim: Float = 0f,
    val dupReason: String? = null,
    /** 已移入系统回收站 */
    val trashed: Boolean = false,
) {
    companion object {
        const val STATUS_PENDING = 0
        const val STATUS_FAILED = 1
        const val STATUS_EMBEDDED = 2
    }
}

/** 统计聚合行（Room 映射） */
data class StatsRow(
    val total: Int,
    val embedded: Int,
    val failed: Int,
    val t1: Int,
    val t2: Int,
    val t3: Int,
)

/** 聚类输入行 */
data class EmbedRow(
    val id: Long,
    val name: String,
    val dateTaken: Long,
    val vec: ByteArray?,
)
