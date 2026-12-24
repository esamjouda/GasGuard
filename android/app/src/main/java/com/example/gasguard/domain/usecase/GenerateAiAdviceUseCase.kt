package com.example.gasguard.domain.usecase

import android.util.Log
import com.example.gasguard.domain.model.CookingSession
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/**
 * GenerateAiAdviceUseCase - Firebase AI Logic Version
 *
 * KEY FEATURES:
 * 1. Uses Firebase AI Logic SDK (official Google recommendation)
 * 2. No API key needed in code (Firebase handles it securely)
 * 3. Better quota management and regional availability
 * 4. Falls back to rule-based advice if API fails
 */
class GenerateAiAdviceUseCase @Inject constructor() {

    private val TAG = "GenerateAiAdvice"

    // Firebase AI Logic model - initialized lazily
    private val generativeModel by lazy {
        Firebase.ai(backend = GenerativeBackend.googleAI())
            .generativeModel("gemini-3.8-flash")
    }

    /**
     * Generate AI advice using Firebase AI Logic
     */
    suspend operator fun invoke(
        currentWeight: Float,
        gasPercentage: Float,
        daysLeft: Int,
        recentSessions: List<CookingSession>,
        tareWeight: Float
    ): String {
        Log.d(TAG, "Generating AI advice: weight=$currentWeight, percentage=$gasPercentage%, days=$daysLeft, sessions=${recentSessions.size}")

        return try {
            // Try to get real AI advice from Firebase AI Logic
            val aiAdvice = callFirebaseAI(currentWeight, gasPercentage, daysLeft, recentSessions, tareWeight)
            if (aiAdvice.isNotBlank()) {
                Log.d(TAG, "✅ Got AI advice from Firebase AI Logic")
                aiAdvice
            } else {
                Log.w(TAG, "Empty AI response, using fallback")
                buildFallbackAdvice(currentWeight, gasPercentage, daysLeft, recentSessions)
            }
        } catch (e: Exception) {
            Log.e(TAG, "❌ Firebase AI Logic failed, using fallback", e)
            buildFallbackAdvice(currentWeight, gasPercentage, daysLeft, recentSessions)
        }
    }

    /**
     * Call Firebase AI Logic with crafted prompt
     */
    private suspend fun callFirebaseAI(
        currentWeight: Float,
        gasPercentage: Float,
        daysLeft: Int,
        recentSessions: List<CookingSession>,
        tareWeight: Float
    ): String {
        val prompt = buildPrompt(currentWeight, gasPercentage, daysLeft, recentSessions, tareWeight)
        Log.d(TAG, "Calling Firebase AI Logic with prompt length: ${prompt.length}")

        // Use Firebase AI Logic SDK - much simpler than REST API!
        val response = generativeModel.generateContent(prompt)
        val text = response.text

        if (!text.isNullOrBlank()) {
            Log.d(TAG, "Firebase AI response received: ${text.take(100)}...")
            return text.trim()
        } else {
            Log.w(TAG, "Firebase AI returned empty content")
            return ""
        }
    }

    /**
     * Build a detailed prompt for Gemini
     */
    private fun buildPrompt(
        currentWeight: Float,
        gasPercentage: Float,
        daysLeft: Int,
        recentSessions: List<CookingSession>,
        tareWeight: Float
    ): String {
        val dateFormatter = DateTimeFormatter.ofPattern("MMM dd, HH:mm")

        val sessionsSummary = if (recentSessions.isNotEmpty()) {
            val sessionsText = recentSessions.take(10).mapIndexed { index, session ->
                val date = Instant.ofEpochMilli(session.startTime)
                    .atZone(ZoneId.systemDefault())
                    .format(dateFormatter)
                val durationMin = session.durationSeconds / 60
                val consumedGrams = (session.weightConsumed * 1000).toInt()
                "  ${index + 1}. $date - ${durationMin}min, ${consumedGrams}g consumed"
            }.joinToString("\n")

            val totalConsumed = recentSessions.sumOf { it.weightConsumed.toDouble() }
            val avgDuration = recentSessions.map { it.durationSeconds }.average() / 60
            val avgConsumption = recentSessions.map { it.weightConsumed * 1000 }.average()

            """
            |Recent cooking sessions (last ${recentSessions.size} sessions):
            |$sessionsText
            |
            |Statistics:
            |- Total consumed: ${String.format("%.2f", totalConsumed)}kg
            |- Average session: ${avgDuration.toInt()} minutes
            |- Average consumption: ${avgConsumption.toInt()}g per session
            """.trimMargin()
        } else {
            "No recent cooking sessions recorded yet."
        }

        val netGas = (currentWeight - tareWeight).coerceAtLeast(0f) // Net gas above the configured empty-cylinder weight

        return """
            |You are a smart kitchen assistant analyzing LPG gas cylinder usage for a home user.
            |
            |Current Status:
            |- Gas remaining: ${gasPercentage.toInt()}% (approximately ${String.format("%.1f", netGas)}kg of gas)
            |- Total cylinder weight: ${String.format("%.2f", currentWeight)}kg
            |- Estimated days left: ${if (daysLeft > 0) "$daysLeft days" else "Unable to estimate (insufficient data)"}
            |
            |$sessionsSummary
            |
            |Please provide personalized advice in 3-4 short sentences about:
            |1. Current gas usage efficiency
            |2. When they should consider ordering a refill
            |3. Any patterns or concerns you notice
            |4. One practical tip to save gas
            |
            |Keep the response friendly, concise, and actionable. Use emojis sparingly for visual appeal.
            |Do not use markdown formatting. Write in plain text only.
        """.trimMargin()
    }

    /**
     * Fallback to rule-based advice if Firebase AI fails
     */
    private fun buildFallbackAdvice(
        weight: Float,
        percentage: Float,
        daysLeft: Int,
        sessions: List<CookingSession>
    ): String {
        val advice = StringBuilder()

        // Gas level advice
        when {
            percentage < 10 -> {
                advice.append("⚠️ Critical: Gas level is very low (${percentage.toInt()}%). ")
                advice.append("Order a refill immediately to avoid running out unexpectedly.\n\n")
            }
            percentage < 25 -> {
                advice.append("⚡ Low: You have ${percentage.toInt()}% gas remaining. ")
                advice.append("Time to schedule a refill soon.\n\n")
            }
            percentage < 50 -> {
                advice.append("✓ Moderate: ${percentage.toInt()}% gas remaining. ")
                advice.append("You're in good shape, but keep an eye on your usage.\n\n")
            }
            else -> {
                advice.append("✓ Good: ${percentage.toInt()}% gas remaining. ")
                advice.append("You have plenty of gas for your cooking needs.\n\n")
            }
        }

        // Time-based advice
        if (daysLeft > 0) {
            when {
                daysLeft < 7 -> {
                    advice.append("📅 Estimated: ~$daysLeft days left. ")
                    advice.append("Arrange for a refill this week.\n\n")
                }
                daysLeft < 14 -> {
                    advice.append("📅 Estimated: ~$daysLeft days left. ")
                    advice.append("You should be fine for the next week.\n\n")
                }
                daysLeft < 30 -> {
                    advice.append("📅 Estimated: ~$daysLeft days left. ")
                    advice.append("About ${(daysLeft / 7)} weeks of normal usage.\n\n")
                }
                else -> {
                    advice.append("📅 Estimated: Over a month of usage remaining.\n\n")
                }
            }
        }

        // Usage pattern advice
        if (sessions.isNotEmpty()) {
            val avgSessionDuration = sessions.map { it.durationSeconds }.average() / 60
            val avgConsumption = sessions.map { it.weightConsumed }.average() * 1000

            advice.append("📊 Your cooking:\n")
            advice.append("• Avg session: ${avgSessionDuration.toInt()} min\n")
            advice.append("• Avg consumption: ${avgConsumption.toInt()}g/session\n")
            advice.append("• Sessions tracked: ${sessions.size}\n\n")

            // Efficiency tips
            when {
                avgConsumption > 200 -> {
                    advice.append("💡 Tip: Your consumption is higher than average. Try using medium heat instead of high to save gas.")
                }
                avgConsumption > 150 -> {
                    advice.append("💡 Tip: Using pot lids while cooking can reduce gas usage significantly.")
                }
                else -> {
                    advice.append("💡 Great! Your gas usage is efficient. Keep up the good cooking habits!")
                }
            }
        } else {
            advice.append("📊 No recent cooking sessions detected. GasGuard is learning your usage patterns.")
        }

        return advice.toString()
    }
}