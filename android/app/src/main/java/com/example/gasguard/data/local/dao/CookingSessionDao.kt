package com.example.gasguard.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.gasguard.domain.model.CookingSession
import kotlinx.coroutines.flow.Flow

/**
 * CookingSessionDao - Enhanced Version
 *
 * Provides queries for:
 * - All sessions (for syncing)
 * - Recent sessions (for chart)
 * - Aggregated data by day/week/month
 * - Statistics for AI insights
 */
@Dao
interface CookingSessionDao {

    // ==========================================
    // BASIC QUERIES
    // ==========================================

    /**
     * Get all sessions, newest first
     */
    @Query("SELECT * FROM cooking_sessions ORDER BY startTime DESC")
    fun getAllSessions(): Flow<List<CookingSession>>

    /**
     * Get all sessions as a suspend function (for one-time fetch)
     */
    @Query("SELECT * FROM cooking_sessions ORDER BY startTime DESC")
    suspend fun getAllSessionsOnce(): List<CookingSession>

    /**
     * Get last N sessions for the Chart
     */
    @Query("SELECT * FROM cooking_sessions ORDER BY startTime DESC LIMIT :limit")
    fun getRecentSessions(limit: Int = 7): Flow<List<CookingSession>>

    /**
     * Get sessions within a time range
     */
    @Query("SELECT * FROM cooking_sessions WHERE startTime >= :startTime AND startTime <= :endTime ORDER BY startTime DESC")
    suspend fun getSessionsInRange(startTime: Long, endTime: Long): List<CookingSession>

    /**
     * Get sessions from the last N days
     */
    @Query("SELECT * FROM cooking_sessions WHERE startTime >= :sinceTime ORDER BY startTime DESC")
    suspend fun getSessionsSince(sinceTime: Long): List<CookingSession>

    /**
     * Get session count
     */
    @Query("SELECT COUNT(*) FROM cooking_sessions")
    suspend fun getSessionCount(): Int

    /**
     * Get a specific session by ID
     */
    @Query("SELECT * FROM cooking_sessions WHERE sessionId = :sessionId")
    suspend fun getSessionById(sessionId: String): CookingSession?

    // ==========================================
    // AGGREGATION QUERIES
    // ==========================================

    /**
     * Get total consumption in a time range
     */
    @Query("SELECT SUM(weightConsumed) FROM cooking_sessions WHERE startTime >= :startTime AND startTime <= :endTime")
    suspend fun getTotalConsumptionInRange(startTime: Long, endTime: Long): Float?

    /**
     * Get average consumption per session
     */
    @Query("SELECT AVG(weightConsumed) FROM cooking_sessions")
    suspend fun getAverageConsumption(): Float?

    /**
     * Get average session duration in seconds
     */
    @Query("SELECT AVG(durationSeconds) FROM cooking_sessions")
    suspend fun getAverageDuration(): Float?

    /**
     * Get total consumption all time
     */
    @Query("SELECT SUM(weightConsumed) FROM cooking_sessions")
    suspend fun getTotalConsumption(): Float?

    /**
     * Get the earliest session timestamp
     */
    @Query("SELECT MIN(startTime) FROM cooking_sessions")
    suspend fun getEarliestSessionTime(): Long?

    /**
     * Get the latest session timestamp
     */
    @Query("SELECT MAX(startTime) FROM cooking_sessions")
    suspend fun getLatestSessionTime(): Long?

    // ==========================================
    // INSERT/UPDATE/DELETE
    // ==========================================

    /**
     * Insert or update a single session
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(session: CookingSession)

    /**
     * Insert or Update multiple sessions (Sync from Cloud)
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(sessions: List<CookingSession>)

    /**
     * Delete all sessions
     */
    @Query("DELETE FROM cooking_sessions")
    suspend fun clearAll()

    /**
     * Delete sessions older than a timestamp
     */
    @Query("DELETE FROM cooking_sessions WHERE startTime < :beforeTime")
    suspend fun deleteOlderThan(beforeTime: Long)
}