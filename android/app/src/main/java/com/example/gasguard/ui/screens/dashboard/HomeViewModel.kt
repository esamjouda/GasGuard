package com.example.gasguard.ui.screens.dashboard

import android.app.NotificationManager
import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.gasguard.data.local.datastore.AppPreferences
import com.example.gasguard.data.remote.MyFirebaseMessagingService
import com.example.gasguard.data.repository.GasRepository
import com.example.gasguard.domain.model.ConnectionState
import com.example.gasguard.domain.model.CookingSession
import com.example.gasguard.domain.model.GasState
import com.example.gasguard.domain.usecase.CalculateDaysLeftUseCase
import com.example.gasguard.domain.usecase.GenerateAiAdviceUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import javax.inject.Inject

/**
 * HomeViewModel - FIXED VERSION v2
 *
 * CRITICAL FIXES:
 * 1. BUG FIX: isAcknowledged now resets on ANY state change (BLE or Cloud)
 * 2. BUG FIX: Track previous state to detect transitions properly
 * 3. BUG FIX: Simplified cloudAcknowledged observer to avoid race conditions
 * 4. BUG FIX: Button visibility now works correctly in BLE-only mode
 * 5. BUG FIX: Gas cleared (LEAK -> non-LEAK) resets acknowledgment state
 */

/**
 * Chart view modes
 */
enum class ChartViewMode {
    DAILY,          // Each column = one day (scrollable)
    WEEKLY,         // Each column = one week (scrollable)
    MONTHLY,        // Each column = one month (scrollable)
    AGGREGATED      // Mon-Sun aggregate view (no scroll)
}

/**
 * Data point for charts
 */
data class ChartDataPoint(
    val label: String,              // Display label (e.g., "Mon 23", "Week 1", "Jan")
    val value: Float,               // Total consumption
    val sessionCount: Int,          // Number of sessions
    val startTime: Long,            // Start of period
    val endTime: Long,              // End of period
    val sessions: List<CookingSession> = emptyList() // Individual sessions for drill-down
)

data class HomeUiState(
    val aiAdvice: String? = null,
    val isAiLoading: Boolean = false,
    val deviceId: String? = null,
    val errorMessage: String? = null,

    // Chart state
    val chartViewMode: ChartViewMode = ChartViewMode.DAILY,
    val chartData: List<ChartDataPoint> = emptyList(),
    val isChartLoading: Boolean = false,
    val averageConsumption: Float = 0f,

    // Selected session for detail view
    val selectedDataPoint: ChartDataPoint? = null,

    // Sync state
    val isSyncing: Boolean = false,
    val lastSyncTime: Long? = null,
    val syncError: String? = null,

    // Reconnection state
    val isReconnecting: Boolean = false,
    val reconnectAttempt: Int = 0,

    // Acknowledgment state
    val isAcknowledging: Boolean = false,
    val isAcknowledged: Boolean = false
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: GasRepository,
    private val calculateDaysLeft: CalculateDaysLeftUseCase,
    private val generateAiAdvice: GenerateAiAdviceUseCase
) : ViewModel() {

    companion object {
        private const val TAG = "HomeViewModel"
    }

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    val connectionState: StateFlow<ConnectionState> = repository.connectionState

    val currentWeight: StateFlow<Float> = repository.weightFlow
    val currentGasPpm: StateFlow<Int> = repository.gasFlow

    // Start with IDLE (Safe) state
    private val _gasState = MutableStateFlow(GasState.IDLE)
    val gasState: StateFlow<GasState> = _gasState.asStateFlow()

    // FIX: Track previous BLE state to detect transitions
    private var previousBleState: GasState = GasState.IDLE

    private val _gasPercentage = MutableStateFlow(0f)
    val gasPercentage: StateFlow<Float> = _gasPercentage.asStateFlow()

    private val _daysLeft = MutableStateFlow(0)
    val daysLeft: StateFlow<Int> = _daysLeft.asStateFlow()

    val history: StateFlow<List<CookingSession>> = repository.cookingHistory
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Dynamic cylinder values
    private val _currentTareWeight = MutableStateFlow(AppPreferences.DEFAULT_TARE_WEIGHT)
    val currentTareWeight: StateFlow<Float> = _currentTareWeight.asStateFlow()

    private val _currentNetCapacity = MutableStateFlow(AppPreferences.DEFAULT_NET_CAPACITY)
    val currentNetCapacity: StateFlow<Float> = _currentNetCapacity.asStateFlow()

    init {
        Log.d(TAG, "HomeViewModel init")
        observeFlows()
        loadInitialData()
    }

    // ==========================================
    // FIX: Centralized state transition handler
    // ==========================================

    /**
     * Handle gas state transitions uniformly.
     * This ensures isAcknowledged is properly reset regardless of source (BLE or Cloud).
     *
     * @param newState The new gas state
     * @param source For logging - "BLE" or "CLOUD"
     */
    private fun handleStateTransition(newState: GasState, source: String) {
        val oldState = _gasState.value

        // No change - do nothing
        if (oldState == newState) {
            return
        }

        Log.d(TAG, "[$source] State transition: $oldState -> $newState")

        // Update the gas state
        _gasState.value = newState

        // Handle transitions
        when {
            // Transition TO LEAK = new leak detected
            newState == GasState.LEAK && oldState != GasState.LEAK -> {
                Log.d(TAG, "🚨 NEW LEAK DETECTED (from $source) - resetting acknowledgment")
                _uiState.update { it.copy(isAcknowledged = false, isAcknowledging = false) }
            }

            // Transition FROM LEAK to non-LEAK = gas cleared
            oldState == GasState.LEAK && newState != GasState.LEAK -> {
                Log.d(TAG, "✅ GAS CLEARED (from $source) - resetting acknowledgment")
                _uiState.update { it.copy(isAcknowledged = false, isAcknowledging = false) }
            }
        }
    }

    private fun observeFlows() {
        // Load dynamic cylinder values
        viewModelScope.launch {
            repository.tareWeight.collectLatest { tare ->
                Log.d(TAG, "Tare weight updated: $tare")
                _currentTareWeight.value = tare
            }
        }

        viewModelScope.launch {
            repository.netCapacity.collectLatest { net ->
                Log.d(TAG, "Net capacity updated: $net")
                _currentNetCapacity.value = net
            }
        }

        // Observe sync state
        viewModelScope.launch {
            repository.isSyncing.collectLatest { syncing ->
                _uiState.update { it.copy(isSyncing = syncing) }
            }
        }

        viewModelScope.launch {
            repository.lastSyncTime.collectLatest { time ->
                _uiState.update { it.copy(lastSyncTime = time) }
            }
        }

        viewModelScope.launch {
            repository.syncError.collectLatest { error ->
                _uiState.update { it.copy(syncError = error) }
            }
        }

        // Observe reconnection state
        viewModelScope.launch {
            repository.isReconnecting.collectLatest { reconnecting ->
                _uiState.update { it.copy(isReconnecting = reconnecting) }
            }
        }

        viewModelScope.launch {
            repository.reconnectAttempt.collectLatest { attempt ->
                _uiState.update { it.copy(reconnectAttempt = attempt) }
            }
        }

        // Connection state handling
        viewModelScope.launch {
            repository.connectionState.collectLatest { connState ->
                Log.d(TAG, "Connection state: $connState")
                if (connState == ConnectionState.CONNECTED) {
                    val cloudStatus = repository.cloudStatus.value
                    if (cloudStatus != null) {
                        Log.d(TAG, "Setting initial state from cloud: $cloudStatus")
                        val newState = when (cloudStatus) {
                            "LEAK" -> GasState.LEAK
                            "SAFE" -> GasState.IDLE
                            else -> GasState.IDLE
                        }
                        handleStateTransition(newState, "CLOUD-INIT")
                    } else {
                        if (_gasState.value == GasState.UNKNOWN) {
                            handleStateTransition(GasState.IDLE, "DEFAULT")
                        }
                    }
                    repository.syncHistory()

                    // Clear any error messages on successful connection
                    _uiState.update { it.copy(errorMessage = null) }
                }
            }
        }

        // ==========================================
        // FIX: BLE status observer with proper state transition handling
        // ==========================================
        viewModelScope.launch {
            repository.statusFlow.collectLatest { bleStatus ->
                Log.d(TAG, "BLE status received: $bleStatus")
                if (bleStatus > 0) {
                    val newState = GasState.fromId(bleStatus)

                    // FIX: Only skip BLE update if BOTH current state AND cloud status are LEAK
                    // This prevents BLE from overriding a cloud-confirmed LEAK
                    val cloudStatus = repository.cloudStatus.value
                    val skipBleUpdate = (_gasState.value == GasState.LEAK && cloudStatus == "LEAK" && newState != GasState.LEAK)

                    if (skipBleUpdate) {
                        Log.d(TAG, "Skipping BLE update - cloud LEAK takes priority")
                    } else {
                        // FIX: Use centralized state transition handler
                        handleStateTransition(newState, "BLE")
                        previousBleState = newState
                    }
                }
            }
        }

        // ==========================================
        // FIX: Cloud status observer with proper state transition handling
        // ==========================================
        viewModelScope.launch {
            repository.cloudStatus.collectLatest { cloudStatus ->
                Log.d(TAG, "Cloud status: $cloudStatus")
                when (cloudStatus) {
                    "LEAK" -> {
                        // FIX: Use centralized handler - this will reset isAcknowledged
                        handleStateTransition(GasState.LEAK, "CLOUD")
                    }
                    "SAFE" -> {
                        // FIX: Use centralized handler - this will reset isAcknowledged
                        if (_gasState.value == GasState.LEAK || _gasState.value == GasState.UNKNOWN) {
                            handleStateTransition(GasState.IDLE, "CLOUD")
                        }
                    }
                    null -> {
                        // Cloud status is null (no WiFi or not yet received)
                        // Don't change anything - let BLE control the state
                        Log.d(TAG, "Cloud status is null - BLE controls state")
                    }
                }
            }
        }

        // ==========================================
        // FIX: Simplified cloudAcknowledged observer
        // Only sets isAcknowledged = true when cloud confirms
        // The reset to false is handled by state transitions above
        // ==========================================
        viewModelScope.launch {
            repository.cloudAcknowledged.collectLatest { acknowledged ->
                Log.d(TAG, "Cloud acknowledged: $acknowledged")

                // FIX: Only set to true when cloud confirms acknowledgment
                // The reset to false is handled by handleStateTransition()
                if (acknowledged == true) {
                    _uiState.update { it.copy(isAcknowledged = true, isAcknowledging = false) }
                    Log.d(TAG, "✅ Cloud confirmed acknowledgment - hiding button")
                }
                // NOTE: We no longer set isAcknowledged = false here
                // That's handled by handleStateTransition() to avoid race conditions
            }
        }

        // Gas percentage calculation
        viewModelScope.launch {
            combine(
                repository.weightFlow,
                _currentTareWeight,
                _currentNetCapacity
            ) { weight, tareWeight, netCapacity ->
                calculateGasPercentage(weight, tareWeight, netCapacity)
            }.collectLatest { percentage ->
                _gasPercentage.value = percentage
            }
        }

        // Days left calculation
        viewModelScope.launch {
            combine(
                repository.weightFlow,
                repository.cookingHistory,
                _currentTareWeight
            ) { weight, sessions, tareWeight ->
                calculateDaysLeftSimple(weight, sessions, tareWeight)
            }.collectLatest { days ->
                _daysLeft.value = days
            }
        }

        // Device ID
        viewModelScope.launch {
            repository.deviceId
                .filterNotNull()
                .distinctUntilChanged()
                .collectLatest { id ->
                    _uiState.update { it.copy(deviceId = id) }
                }
        }

        // Chart data - update when history changes or view mode changes
        viewModelScope.launch {
            combine(
                repository.cookingHistory,
                _uiState.map { it.chartViewMode }.distinctUntilChanged()
            ) { sessions, viewMode ->
                Pair(sessions, viewMode)
            }.collectLatest { (sessions, viewMode) ->
                updateChartData(sessions, viewMode)
            }
        }
    }

    private fun calculateGasPercentage(weight: Float, tareWeight: Float, netCapacity: Float): Float {
        val netGas = (weight - tareWeight).coerceAtLeast(0f)
        val percentage = if (netCapacity > 0) {
            ((netGas / netCapacity) * 100).coerceIn(0f, 100f)
        } else {
            0f
        }
        return percentage
    }

    private fun calculateDaysLeftSimple(currentWeight: Float, history: List<CookingSession>, tareWeight: Float): Int {
        val netGas = (currentWeight - tareWeight).coerceAtLeast(0f)

        if (netGas <= 0.1f) return 0
        if (history.isEmpty()) return 0

        val recentSessions = history.take(14)
        if (recentSessions.isEmpty()) return 0

        val totalConsumed = recentSessions.sumOf { it.weightConsumed.toDouble() }.toFloat()
        val oldestSession = recentSessions.maxByOrNull { it.startTime } ?: return 0
        val newestSession = recentSessions.minByOrNull { it.startTime } ?: return 0

        val daysDiff = ((oldestSession.startTime - newestSession.startTime) / (1000 * 60 * 60 * 24)).coerceAtLeast(1L)
        val dailyConsumption = totalConsumed / daysDiff.toFloat()

        if (dailyConsumption <= 0.001f) return 0

        val daysLeft = (netGas / dailyConsumption).toInt()
        return daysLeft.coerceIn(0, 365)
    }

    private fun loadInitialData() {
        viewModelScope.launch {
            try {
                delay(1000)
                repository.syncHistory()
                Log.d(TAG, "Initial history sync complete")
            } catch (e: Exception) {
                Log.e(TAG, "Error loading initial data", e)
            }
        }
    }

    // ==========================================
    // CHART DATA PROCESSING
    // ==========================================

    private fun updateChartData(sessions: List<CookingSession>, viewMode: ChartViewMode) {
        _uiState.update { it.copy(isChartLoading = true) }

        viewModelScope.launch {
            try {
                val chartData = when (viewMode) {
                    ChartViewMode.DAILY -> buildDailyChartData(sessions)
                    ChartViewMode.WEEKLY -> buildWeeklyChartData(sessions)
                    ChartViewMode.MONTHLY -> buildMonthlyChartData(sessions)
                    ChartViewMode.AGGREGATED -> buildAggregatedChartData(sessions)
                }

                val avgConsumption = if (sessions.isNotEmpty()) {
                    sessions.map { it.weightConsumed }.average().toFloat()
                } else {
                    0f
                }

                _uiState.update { it.copy(
                    chartData = chartData,
                    averageConsumption = avgConsumption,
                    isChartLoading = false
                )}

                Log.d(TAG, "Chart data updated: ${chartData.size} points for $viewMode")
            } catch (e: Exception) {
                Log.e(TAG, "Error building chart data", e)
                _uiState.update { it.copy(isChartLoading = false) }
            }
        }
    }

    /**
     * Daily view: Each column = one day
     */
    private fun buildDailyChartData(sessions: List<CookingSession>): List<ChartDataPoint> {
        if (sessions.isEmpty()) return emptyList()

        val zoneId = ZoneId.systemDefault()
        val today = LocalDate.now()

        // Group sessions by day
        val sessionsByDay = sessions.groupBy { session ->
            Instant.ofEpochMilli(session.startTime)
                .atZone(zoneId)
                .toLocalDate()
        }

        // Find the earliest date
        val earliestDate = sessionsByDay.keys.minOrNull() ?: today
        val daysBetween = ChronoUnit.DAYS.between(earliestDate, today).toInt()

        // Build data points for each day from earliest to today
        val dataPoints = mutableListOf<ChartDataPoint>()
        for (i in daysBetween downTo 0) {
            val date = today.minusDays(i.toLong())
            val daySessions = sessionsByDay[date] ?: emptyList()
            val totalConsumption = daySessions.sumOf { it.weightConsumed.toDouble() }.toFloat()

            val dayLabel = "${date.dayOfWeek.name.take(3)} ${date.dayOfMonth}"

            dataPoints.add(ChartDataPoint(
                label = dayLabel,
                value = totalConsumption,
                sessionCount = daySessions.size,
                startTime = date.atStartOfDay(zoneId).toInstant().toEpochMilli(),
                endTime = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli(),
                sessions = daySessions
            ))
        }

        return dataPoints.reversed() // Most recent first (for scrolling from right)
    }

    /**
     * Weekly view: Each column = one week
     */
    private fun buildWeeklyChartData(sessions: List<CookingSession>): List<ChartDataPoint> {
        if (sessions.isEmpty()) return emptyList()

        val zoneId = ZoneId.systemDefault()
        val today = LocalDate.now()
        val startOfThisWeek = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

        // Group sessions by week
        val sessionsByWeek = sessions.groupBy { session ->
            val sessionDate = Instant.ofEpochMilli(session.startTime)
                .atZone(zoneId)
                .toLocalDate()
            sessionDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        }

        // Find earliest week
        val earliestWeek = sessionsByWeek.keys.minOrNull() ?: startOfThisWeek
        val weeksBetween = ChronoUnit.WEEKS.between(earliestWeek, startOfThisWeek).toInt()

        val dataPoints = mutableListOf<ChartDataPoint>()
        for (i in weeksBetween downTo 0) {
            val weekStart = startOfThisWeek.minusWeeks(i.toLong())
            val weekEnd = weekStart.plusDays(6)
            val weekSessions = sessionsByWeek[weekStart] ?: emptyList()
            val totalConsumption = weekSessions.sumOf { it.weightConsumed.toDouble() }.toFloat()

            val label = "${weekStart.dayOfMonth}/${weekStart.monthValue}"

            dataPoints.add(ChartDataPoint(
                label = label,
                value = totalConsumption,
                sessionCount = weekSessions.size,
                startTime = weekStart.atStartOfDay(zoneId).toInstant().toEpochMilli(),
                endTime = weekEnd.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli(),
                sessions = weekSessions
            ))
        }

        return dataPoints.reversed()
    }

    /**
     * Monthly view: Each column = one month
     */
    private fun buildMonthlyChartData(sessions: List<CookingSession>): List<ChartDataPoint> {
        if (sessions.isEmpty()) return emptyList()

        val zoneId = ZoneId.systemDefault()
        val today = LocalDate.now()
        val startOfThisMonth = today.withDayOfMonth(1)

        // Group sessions by month
        val sessionsByMonth = sessions.groupBy { session ->
            val sessionDate = Instant.ofEpochMilli(session.startTime)
                .atZone(zoneId)
                .toLocalDate()
            sessionDate.withDayOfMonth(1)
        }

        // Find earliest month
        val earliestMonth = sessionsByMonth.keys.minOrNull() ?: startOfThisMonth
        val monthsBetween = ChronoUnit.MONTHS.between(earliestMonth, startOfThisMonth).toInt()

        val dataPoints = mutableListOf<ChartDataPoint>()
        for (i in monthsBetween downTo 0) {
            val monthStart = startOfThisMonth.minusMonths(i.toLong())
            val monthEnd = monthStart.plusMonths(1).minusDays(1)
            val monthSessions = sessionsByMonth[monthStart] ?: emptyList()
            val totalConsumption = monthSessions.sumOf { it.weightConsumed.toDouble() }.toFloat()

            val label = monthStart.month.name.take(3)

            dataPoints.add(ChartDataPoint(
                label = label,
                value = totalConsumption,
                sessionCount = monthSessions.size,
                startTime = monthStart.atStartOfDay(zoneId).toInstant().toEpochMilli(),
                endTime = monthEnd.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli(),
                sessions = monthSessions
            ))
        }

        return dataPoints.reversed()
    }

    /**
     * Aggregated view: Mon-Sun totals (no scroll)
     */
    private fun buildAggregatedChartData(sessions: List<CookingSession>): List<ChartDataPoint> {
        val zoneId = ZoneId.systemDefault()

        // Group sessions by day of week
        val sessionsByDayOfWeek = sessions.groupBy { session ->
            Instant.ofEpochMilli(session.startTime)
                .atZone(zoneId)
                .dayOfWeek
        }

        // Build data for Mon-Sun
        val daysOfWeek = listOf(
            DayOfWeek.MONDAY,
            DayOfWeek.TUESDAY,
            DayOfWeek.WEDNESDAY,
            DayOfWeek.THURSDAY,
            DayOfWeek.FRIDAY,
            DayOfWeek.SATURDAY,
            DayOfWeek.SUNDAY
        )

        return daysOfWeek.map { dayOfWeek ->
            val daySessions = sessionsByDayOfWeek[dayOfWeek] ?: emptyList()
            val totalConsumption = daySessions.sumOf { it.weightConsumed.toDouble() }.toFloat()

            ChartDataPoint(
                label = dayOfWeek.name.take(3),
                value = totalConsumption,
                sessionCount = daySessions.size,
                startTime = 0,
                endTime = 0,
                sessions = daySessions
            )
        }
    }

    // ==========================================
    // CHART ACTIONS
    // ==========================================

    fun setChartViewMode(mode: ChartViewMode) {
        _uiState.update { it.copy(chartViewMode = mode) }
    }

    fun selectDataPoint(dataPoint: ChartDataPoint?) {
        _uiState.update { it.copy(selectedDataPoint = dataPoint) }
    }

    fun dismissSelectedDataPoint() {
        _uiState.update { it.copy(selectedDataPoint = null) }
    }

    // ==========================================
    // ACTIONS
    // ==========================================

    /**
     * Acknowledge the gas leak alarm.
     * This sends ACK to both BLE (stops buzzer) and Cloud (prevents email).
     * Also cancels the notification and updates local UI state.
     */
    fun acknowledgeLeak() {
        viewModelScope.launch {
            Log.d(TAG, "Acknowledging leak...")

            // Show loading state
            _uiState.update { it.copy(isAcknowledging = true) }

            try {
                // Send ACK via BLE (immediate local response - stops buzzer)
                repository.acknowledgeAlarmBle()

                // Send ACK to Cloud (prevents email from being sent)
                val cloudSuccess = repository.acknowledgeAlertCloud()
                Log.d(TAG, "Cloud acknowledgement: $cloudSuccess")

                // Cancel the notification from the tray
                cancelLeakNotification()

                // Update local state immediately (cloud observer will also confirm it)
                _uiState.update { it.copy(isAcknowledged = true, isAcknowledging = false) }

                Log.d(TAG, "✅ Leak acknowledged successfully")
            } catch (e: Exception) {
                Log.e(TAG, "Error acknowledging leak", e)
                _uiState.update {
                    it.copy(
                        isAcknowledging = false,
                        errorMessage = "Failed to acknowledge. Please try again."
                    )
                }
            }
        }
    }

    /**
     * Cancel the leak notification from the notification tray
     */
    private fun cancelLeakNotification() {
        try {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.cancel(MyFirebaseMessagingService.NOTIFICATION_ID_LEAK)
            Log.d(TAG, "Leak notification cancelled")
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling notification", e)
        }
    }

    /**
     * Reconnect to BLE device using saved address.
     */
    fun reconnect() {
        viewModelScope.launch {
            Log.d(TAG, "Reconnect requested by user")

            // Check if we have a saved device
            if (!repository.hasSavedDevice()) {
                Log.w(TAG, "No saved device - user needs to re-scan in Settings")
                _uiState.update {
                    it.copy(errorMessage = "No saved device. Please scan in Settings.")
                }
                return@launch
            }

            // Clear any previous error
            _uiState.update { it.copy(errorMessage = null) }

            // Attempt reconnection
            val success = repository.reconnect()

            if (success) {
                Log.d(TAG, "Reconnection initiated successfully")
                // The UI will update automatically via the connectionState flow
            } else {
                Log.w(TAG, "Reconnection failed to initiate")
                _uiState.update {
                    it.copy(errorMessage = "Reconnection failed. Please try again or re-scan in Settings.")
                }
            }
        }
    }

    fun testBuzzer() {
        repository.sendCommand("TEST_BUZZER")
    }

    fun testLed() {
        repository.sendCommand("TEST_LED")
    }

    /**
     * Manual refresh - syncs from Firebase
     */
    fun refreshHistory() {
        viewModelScope.launch {
            Log.d(TAG, "Manual history refresh")
            _uiState.update { it.copy(syncError = null) }
            repository.forceRefreshHistory()
        }
    }

    /**
     * AI advice generation
     */
    fun refreshAiAdvice() {
        viewModelScope.launch {
            _uiState.update { it.copy(isAiLoading = true) }

            try {
                val sessions = history.value
                val weight = currentWeight.value
                val percentage = gasPercentage.value
                val days = daysLeft.value

                val advice = generateAiAdvice(
                    currentWeight = weight,
                    gasPercentage = percentage,
                    daysLeft = days,
                    recentSessions = sessions.take(30), // Send more data to AI
                    tareWeight = _currentTareWeight.value
                )

                _uiState.update { it.copy(aiAdvice = advice, isAiLoading = false) }
            } catch (e: Exception) {
                Log.e(TAG, "Error generating AI advice", e)
                _uiState.update {
                    it.copy(
                        aiAdvice = "Unable to generate advice. Please try again.",
                        isAiLoading = false
                    )
                }
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null, syncError = null) }
    }
}
