package com.example.gasguard.domain.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "cooking_sessions")
data class CookingSession(
    @PrimaryKey
    val sessionId: String = "", // We use the Firebase key or Timestamp string
    val startTime: Long = 0,
    val endTime: Long = 0,
    val durationSeconds: Long = 0,
    val weightConsumed: Float = 0f
)