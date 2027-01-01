package com.photosweep.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FeedbackDao {
    @Query("SELECT * FROM feedback ORDER BY createdAt DESC")
    suspend fun all(): List<FeedbackEntity>

    @Query("SELECT * FROM feedback ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<FeedbackEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(feedback: FeedbackEntity)

    @Query("DELETE FROM feedback WHERE photoId = :photoId")
    suspend fun delete(photoId: Long)

    @Query("DELETE FROM feedback")
    suspend fun clear()
}
