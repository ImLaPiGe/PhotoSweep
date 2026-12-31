package com.photosweep.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** 最终档位：重复组成员强制为 1（确定性），其余用语义档位 */
private const val EFF_TIER = "(CASE WHEN dupLeader > 0 AND dupLeader != id THEN 1 ELSE tier END)"

@Dao
interface PhotoDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(rows: List<PhotoEntity>)

    @Query("SELECT id FROM photos")
    suspend fun allIds(): List<Long>

    @Query("DELETE FROM photos WHERE id IN (:ids)")
    suspend fun deleteIds(ids: List<Long>)

    @Query("SELECT COUNT(*) FROM photos")
    suspend fun countAll(): Int

    @Query("SELECT COUNT(*) FROM photos WHERE status = 2")
    suspend fun countEmbedded(): Int

    @Query("SELECT * FROM photos WHERE status = 0 ORDER BY id LIMIT :limit")
    suspend fun pending(limit: Int): List<PhotoEntity>

    @Query(
        "UPDATE photos SET status = :status, vec = :vec, label = :label, score = :score, " +
            "margin = :margin, tier = :tier, reason = :reason WHERE id = :id"
    )
    suspend fun saveEmbedding(
        id: Long, status: Int, vec: ByteArray?, label: String?, score: Float,
        margin: Float, tier: Int, reason: String?,
    )

    @Query("UPDATE photos SET status = 1, reason = :err WHERE id = :id")
    suspend fun markFailed(id: Long, err: String)

    @Query("UPDATE photos SET status = 0, reason = NULL WHERE status = 1")
    suspend fun retryFailed()

    @Query("UPDATE photos SET status = 0, vec = NULL, label = NULL, score = 0, margin = 0, tier = 0, reason = NULL, dupGroup = 0, dupLeader = 0, dupSim = 0, dupReason = NULL")
    suspend fun resetAll()

    @Query("SELECT id, name, dateTaken, vec FROM photos WHERE status = 2 AND trashed = 0")
    suspend fun embeddedForCluster(): List<EmbedRow>

    @Query("SELECT name FROM photos WHERE id = :id")
    suspend fun nameOf(id: Long): String?

    @Query("UPDATE photos SET dupGroup = 0, dupLeader = 0, dupSim = 0, dupReason = NULL")
    suspend fun clearDuplicates()

    @Query("UPDATE photos SET dupGroup = :leader, dupLeader = :leader, dupSim = :sim, dupReason = NULL WHERE id = :leader")
    suspend fun markDupLeader(leader: Long, sim: Float)

    @Query("UPDATE photos SET dupGroup = :leader, dupLeader = :leader, dupSim = :sim, dupReason = :reason WHERE id = :id")
    suspend fun markDupMember(id: Long, leader: Long, sim: Float, reason: String)

    @Query("UPDATE photos SET trashed = :trashed WHERE id IN (:ids)")
    suspend fun setTrashed(ids: List<Long>, trashed: Boolean)

    // ---------- 观测 ----------

    @Query(
        "SELECT COUNT(*) AS total, " +
            "COALESCE(SUM(CASE WHEN status = 2 THEN 1 ELSE 0 END), 0) AS embedded, " +
            "COALESCE(SUM(CASE WHEN status = 1 THEN 1 ELSE 0 END), 0) AS failed, " +
            "COALESCE(SUM(CASE WHEN status = 2 AND trashed = 0 AND $EFF_TIER = 1 THEN 1 ELSE 0 END), 0) AS t1, " +
            "COALESCE(SUM(CASE WHEN status = 2 AND trashed = 0 AND $EFF_TIER = 2 THEN 1 ELSE 0 END), 0) AS t2, " +
            "COALESCE(SUM(CASE WHEN status = 2 AND trashed = 0 AND $EFF_TIER = 3 THEN 1 ELSE 0 END), 0) AS t3 " +
            "FROM photos"
    )
    fun observeStats(): Flow<StatsRow?>

    @Query(
        "SELECT * FROM photos WHERE status = 2 AND trashed = 0 AND $EFF_TIER = :tier " +
            "ORDER BY (CASE WHEN dupLeader > 0 AND dupLeader != id THEN 0 ELSE 1 END), score DESC, id"
    )
    fun observeTier(tier: Int): Flow<List<PhotoEntity>>

    @Query("SELECT * FROM photos WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<PhotoEntity>
}
