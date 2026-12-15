package com.example.gasguard.domain.usecase

import android.util.Log
import com.example.gasguard.data.local.datastore.AppPreferences
import com.example.gasguard.data.repository.GasRepository
import com.example.gasguard.domain.model.CookingSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

/**
 * CalculateDaysLeftUseCase - Fixed Version with Dynamic Tare Weight
 *
 * KEY FIX: Now reads tare weight from AppPreferences instead of using hardcoded default.
 * This ensures the calculation uses the user's configured cylinder values.
 */
class CalculateDaysLeftUseCase @Inject constructor(
    private val repository: GasRepository,
    private val preferences: AppPreferences
) {
    private val TAG = "CalculateDaysLeft"

    operator fun invoke(): Flow<String> {
        return combine(
            // Weight from BLE
            repository.weightFlow.catch { emit(0f) },
            // Cooking history from Firebase
            repository.cookingHistory.catch { emit(emptyList()) },
            // Dynamic tare weight from preferences
            preferences.tareWeight.catch { emit(AppPreferences.DEFAULT_TARE_WEIGHT) }
        ) { currentWeight, history, tareWeight ->
            try {
                Log.v(TAG, "Calculating with weight=$currentWeight, tare=$tareWeight, sessions=${history.size}")
                calculate(currentWeight, tareWeight, history)
            } catch (e: Exception) {
                Log.e(TAG, "Calculation error", e)
                "--"
            }
        }.catch { e ->
            Log.e(TAG, "Flow error", e)
            emit("--")
        }
    }

    private fun calculate(currentWeight: Float, tare: Float, history: List<CookingSession>): String {
        // 1. Calculate Net Gas
        val netGas = currentWeight - tare
        if (netGas <= 0.1f) return "Empty"

        // 2. Data Check
        if (history.size < 3) return "Learning..."

        // 3. Calculate daily profiles
        val dailyProfiles = calculateDailyProfiles(history)
        val globalAverage = dailyProfiles.values.average().toFloat()
        if (globalAverage <= 0.001f) return "Calculating..."

        // 4. Simulation
        var gasRemaining = netGas
        var daysCounter = 0
        var simulationDate = java.time.LocalDate.now()

        while (gasRemaining > 0 && daysCounter < 365) {
            simulationDate = simulationDate.plusDays(1)
            val dayOfWeek = simulationDate.dayOfWeek
            val predictedUsage = dailyProfiles[dayOfWeek] ?: globalAverage
            gasRemaining -= if (predictedUsage > 0.01f) predictedUsage else 0.01f
            daysCounter++
        }

        return if (daysCounter >= 365) "1+ Year" else "$daysCounter Days Left"
    }

    private fun calculateDailyProfiles(history: List<CookingSession>): Map<DayOfWeek, Float> {
        val dailyTotals = mutableMapOf<java.time.LocalDate, Float>()

        history.forEach { session ->
            try {
                // Handle invalid timestamps gracefully
                if (session.startTime <= 0) return@forEach

                val date = Instant.ofEpochMilli(session.startTime)
                    .atZone(ZoneId.systemDefault())
                    .toLocalDate()

                val currentTotal = dailyTotals.getOrDefault(date, 0f)
                dailyTotals[date] = currentTotal + session.weightConsumed
            } catch (e: Exception) {
                Log.e(TAG, "Error parsing session date", e)
            }
        }

        val weekDayMap = mutableMapOf<DayOfWeek, MutableList<Float>>()

        dailyTotals.forEach { (date, total) ->
            val day = date.dayOfWeek
            if (!weekDayMap.containsKey(day)) {
                weekDayMap[day] = mutableListOf()
            }
            weekDayMap[day]?.add(total)
        }

        return weekDayMap.mapValues { (_, totals) ->
            if (totals.isEmpty()) 0f else totals.average().toFloat()
        }
    }
}