package com.photosweep.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 一条端侧用户反馈（只存于本机，不上传）：
 * label = +1 保留（保护相似照片） / -1 可删（推荐相似照片）。
 * 独立保存 fp16 向量，原照片以后被回收/移出相册后，偏好依然有效。
 */
@Entity(tableName = "feedback")
data class FeedbackEntity(
    @PrimaryKey val photoId: Long,
    val label: Int,
    val name: String,
    val dateTaken: Long,
    val category: String?,
    val createdAt: Long,
    val vec: ByteArray,
)
