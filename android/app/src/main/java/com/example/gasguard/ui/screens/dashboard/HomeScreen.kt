package com.example.gasguard.ui.screens.dashboard

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.example.gasguard.domain.model.ConnectionState
import com.example.gasguard.domain.model.CookingSession
import com.example.gasguard.domain.model.GasState
import com.example.gasguard.ui.components.GasGauge
import com.example.gasguard.ui.components.StatusCard
import com.example.gasguard.ui.navigation.Screen
import com.example.gasguard.ui.theme.GasAmber
import com.example.gasguard.ui.theme.GasGreen
import com.example.gasguard.ui.theme.GasNeutral
import com.example.gasguard.ui.theme.GasNeutralBg
import com.example.gasguard.ui.theme.GasRed
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    navController: NavController,
    viewModel: HomeViewModel = hiltViewModel()
) {
    // Collect states
    val uiState by viewModel.uiState.collectAsState()
    val connectionState by viewModel.connectionState.collectAsState()
    val gasState by viewModel.gasState.collectAsState()
    val percentage by viewModel.gasPercentage.collectAsState()
    val daysLeft by viewModel.daysLeft.collectAsState()
    val weight by viewModel.currentWeight.collectAsState()
    val gasPpm by viewModel.currentGasPpm.collectAsState()
    val history by viewModel.history.collectAsState()

    // AI state
    val aiAdvice = uiState.aiAdvice
    val isAiLoading = uiState.isAiLoading

    // Chart state
    val chartViewMode = uiState.chartViewMode
    val chartData = uiState.chartData
    val isChartLoading = uiState.isChartLoading
    val avgConsumption = uiState.averageConsumption
    val isSyncing = uiState.isSyncing
    val selectedDataPoint = uiState.selectedDataPoint

    // Reconnection state
    val isReconnecting = uiState.isReconnecting
    val reconnectAttempt = uiState.reconnectAttempt
    val errorMessage = uiState.errorMessage

    // Acknowledgment state (NEW - for fixing button visibility)
    val isAcknowledging = uiState.isAcknowledging
    val isAcknowledged = uiState.isAcknowledged

    // Snackbar host state for error messages
    val snackbarHostState = remember { SnackbarHostState() }

    // Show error messages via Snackbar
    LaunchedEffect(errorMessage) {
        errorMessage?.let {
            snackbarHostState.showSnackbar(
                message = it,
                duration = SnackbarDuration.Short
            )
            viewModel.clearError()
        }
    }

    // Show session details dialog
    if (selectedDataPoint != null) {
        SessionDetailsDialog(
            dataPoint = selectedDataPoint,
            onDismiss = { viewModel.dismissSelectedDataPoint() }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("GasGuard", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                actions = {
                    IconButton(onClick = { navController.navigate(Screen.Settings.route) }) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                    // Connection Status Dot with animation for connecting state
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 16.dp)
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(
                                when (connectionState) {
                                    ConnectionState.CONNECTED -> Color(0xFF00C853)
                                    ConnectionState.CONNECTING -> Color(0xFFFFAB00) // Amber for connecting
                                    ConnectionState.SCANNING -> Color(0xFF2196F3) // Blue for scanning
                                    ConnectionState.DISCONNECTED -> Color.Red
                                }
                            )
                    )
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {

            // 1. DISCONNECT/RECONNECTING ALERT (ENHANCED)
            AnimatedVisibility(visible = connectionState != ConnectionState.CONNECTED) {
                val isInProgress = isReconnecting ||
                        connectionState == ConnectionState.CONNECTING ||
                        connectionState == ConnectionState.SCANNING

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (isInProgress)
                            Color(0xFF2196F3) // Blue for reconnecting/connecting/scanning
                        else
                            GasAmber // Amber for disconnected
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp)
                        .clickable(enabled = !isInProgress) {
                            viewModel.reconnect()
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isInProgress) {
                            // Show progress indicator when reconnecting/connecting/scanning
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Default.Warning, null, tint = Color.White)
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = when (connectionState) {
                                    ConnectionState.SCANNING -> "Scanning..."
                                    ConnectionState.CONNECTING -> "Connecting..."
                                    else -> if (isReconnecting) "Reconnecting... (Attempt $reconnectAttempt/5)" else "Device Disconnected"
                                },
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                            if (!isInProgress) {
                                Text(
                                    text = "Tap to reconnect",
                                    color = Color.White.copy(alpha = 0.8f),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }

            // 2. STATUS CARD
            StatusCard(currentState = gasState)

            // --- EMERGENCY ACKNOWLEDGE BUTTON ---
            // FIX: Only show button if LEAK AND NOT already acknowledged
            AnimatedVisibility(visible = gasState == GasState.LEAK && !isAcknowledged) {
                Button(
                    onClick = { viewModel.acknowledgeLeak() },
                    enabled = !isAcknowledging, // Disable while processing
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = Color.White,
                        disabledContainerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.6f),
                        disabledContentColor = Color.White.copy(alpha = 0.8f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp)
                        .height(56.dp)
                ) {
                    if (isAcknowledging) {
                        // Show loading indicator while processing
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("ACKNOWLEDGING...", fontWeight = FontWeight.Bold)
                    } else {
                        Icon(Icons.Default.Warning, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("STOP ALARM (I'M SAFE)", fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // 3. MAIN GAUGE
            GasGauge(
                percentage = percentage.toInt(),
                daysLeft = if (daysLeft > 0) "$daysLeft Days Left" else "Empty",
                radius = 130.dp,
                strokeWidth = 24.dp
            )
            Spacer(modifier = Modifier.height(32.dp))

            // 4. INFO TILES
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                ModernInfoTile(
                    "Weight",
                    String.format("%.2f kg", weight),
                    Icons.Outlined.Info,
                    Modifier.weight(1f)
                )
                ModernInfoTile(
                    "Air Quality",
                    "$gasPpm PPM",
                    Icons.Default.Notifications,
                    Modifier.weight(1f),
                    isWarning = gasPpm > 300
                )
            }
            Spacer(modifier = Modifier.height(24.dp))

            // 5. TEST PANEL
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.testBuzzer() },
                    modifier = Modifier.weight(1f)
                ) { Text("Test Alarm") }
                OutlinedButton(
                    onClick = { viewModel.testLed() },
                    modifier = Modifier.weight(1f)
                ) { Text("Test LED") }
            }
            Spacer(modifier = Modifier.height(24.dp))

            // 6. USAGE HISTORY CHART (ENHANCED)
            EnhancedUsageChart(
                chartData = chartData,
                viewMode = chartViewMode,
                averageConsumption = avgConsumption,
                isLoading = isChartLoading,
                isSyncing = isSyncing,
                isEmpty = history.isEmpty(),
                onViewModeChange = { viewModel.setChartViewMode(it) },
                onRefresh = { viewModel.refreshHistory() },
                onDataPointClick = { viewModel.selectDataPoint(it) }
            )

            Spacer(modifier = Modifier.height(24.dp))

            // 7. AI ANALYST
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = GasNeutralBg),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "🤖 AI Insights",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        if (!isAiLoading) {
                            TextButton(onClick = { viewModel.refreshAiAdvice() }) {
                                Text("Analyze")
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    if (isAiLoading) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = 8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                "Analyzing your usage patterns...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.Gray
                            )
                        }
                    } else {
                        Text(
                            aiAdvice ?: "Tap 'Analyze' to get personalized insights about your gas usage.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}

// ==========================================
// ENHANCED USAGE CHART
// ==========================================

@Composable
fun EnhancedUsageChart(
    chartData: List<ChartDataPoint>,
    viewMode: ChartViewMode,
    averageConsumption: Float,
    isLoading: Boolean,
    isSyncing: Boolean,
    isEmpty: Boolean,
    onViewModeChange: (ChartViewMode) -> Unit,
    onRefresh: () -> Unit,
    onDataPointClick: (ChartDataPoint) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(2.dp),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header with title and refresh button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Cooking History",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                IconButton(
                    onClick = onRefresh,
                    enabled = !isSyncing
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Refresh",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // View mode tabs
            ChartViewModeTabs(
                selectedMode = viewMode,
                onModeChange = onViewModeChange
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Chart content
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                contentAlignment = Alignment.Center
            ) {
                when {
                    isLoading -> {
                        // Loading skeleton
                        ChartLoadingSkeleton()
                    }
                    isEmpty -> {
                        // Empty state
                        EmptyChartState()
                    }
                    chartData.isEmpty() -> {
                        Text(
                            "No data for this period",
                            color = Color.Gray,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    else -> {
                        // Actual chart
                        if (viewMode == ChartViewMode.AGGREGATED) {
                            // Non-scrollable aggregated view
                            AggregatedChartContent(
                                data = chartData,
                                averageConsumption = averageConsumption,
                                onDataPointClick = onDataPointClick
                            )
                        } else {
                            // Scrollable views (Daily, Weekly, Monthly)
                            ScrollableChartContent(
                                data = chartData,
                                averageConsumption = averageConsumption,
                                onDataPointClick = onDataPointClick
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ChartViewModeTabs(
    selectedMode: ChartViewMode,
    onModeChange: (ChartViewMode) -> Unit
) {
    val modes = listOf(
        ChartViewMode.DAILY to "Daily",
        ChartViewMode.WEEKLY to "Weekly",
        ChartViewMode.MONTHLY to "Monthly",
        ChartViewMode.AGGREGATED to "By Day"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFFF5F5F5)),
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        modes.forEach { (mode, label) ->
            val isSelected = selectedMode == mode
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable { onModeChange(mode) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = if (isSelected) Color.White else Color.Gray
                )
            }
        }
    }
}

@Composable
fun ScrollableChartContent(
    data: List<ChartDataPoint>,
    averageConsumption: Float,
    onDataPointClick: (ChartDataPoint) -> Unit
) {
    val scrollState = rememberScrollState()
    val maxValue = data.maxOfOrNull { it.value }?.coerceAtLeast(0.01f) ?: 1f

    // Calculate total average for coloring
    val totalAvg = if (data.isNotEmpty()) {
        data.map { it.value }.average().toFloat()
    } else 0f

    Row(
        modifier = Modifier
            .fillMaxSize()
            .horizontalScroll(scrollState),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        data.forEach { point ->
            ChartBar(
                dataPoint = point,
                maxValue = maxValue,
                averageValue = totalAvg,
                onClick = { onDataPointClick(point) }
            )
        }
    }
}

@Composable
fun AggregatedChartContent(
    data: List<ChartDataPoint>,
    averageConsumption: Float,
    onDataPointClick: (ChartDataPoint) -> Unit
) {
    val maxValue = data.maxOfOrNull { it.value }?.coerceAtLeast(0.01f) ?: 1f
    val totalAvg = if (data.isNotEmpty()) {
        data.map { it.value }.average().toFloat()
    } else 0f

    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        data.forEach { point ->
            ChartBar(
                dataPoint = point,
                maxValue = maxValue,
                averageValue = totalAvg,
                onClick = { onDataPointClick(point) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
fun ChartBar(
    dataPoint: ChartDataPoint,
    maxValue: Float,
    averageValue: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val barHeightFraction by animateFloatAsState(
        targetValue = if (maxValue > 0) (dataPoint.value / maxValue).coerceIn(0.05f, 1f) else 0.05f,
        label = "barHeight"
    )

    // Color based on comparison to average
    val barColor = when {
        dataPoint.value == 0f -> Color.LightGray
        dataPoint.value < averageValue * 0.8f -> GasGreen // Below average - green
        dataPoint.value > averageValue * 1.2f -> GasRed   // Above average - red
        else -> GasAmber // Average - yellow/amber
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxHeight()
            .widthIn(min = 40.dp, max = 60.dp)
            .clickable(onClick = onClick)
    ) {
        // TOP: Value label (fixed height)
        Box(
            modifier = Modifier.height(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (dataPoint.value > 0) String.format("%.0fg", dataPoint.value * 1000) else "-",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 9.sp,
                color = Color.Gray,
                maxLines = 1
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        // MIDDLE: Bar area (flexible - takes remaining space)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.BottomCenter
        ) {
            // The actual bar inside the bar area
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.7f)
                    .fillMaxHeight(barHeightFraction)
                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(barColor, barColor.copy(alpha = 0.7f))
                        )
                    )
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        // BOTTOM: X-axis label (fixed height)
        Box(
            modifier = Modifier.height(18.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = dataPoint.label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = Color.DarkGray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun ChartLoadingSkeleton() {
    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Bottom
    ) {
        repeat(7) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.6f)
                        .fillMaxHeight((0.3f + (it * 0.1f)).coerceAtMost(0.8f))
                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                        .background(Color(0xFFE0E0E0))
                )
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .width(30.dp)
                        .height(10.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0xFFE0E0E0))
                )
            }
        }
    }
}

@Composable
fun EmptyChartState() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            "📊",
            fontSize = 40.sp
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            "No cooking data yet",
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = Color.Gray
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            "Start cooking to see your history here",
            style = MaterialTheme.typography.bodySmall,
            color = Color.LightGray,
            textAlign = TextAlign.Center
        )
    }
}

// ==========================================
// SESSION DETAILS DIALOG
// ==========================================

@Composable
fun SessionDetailsDialog(
    dataPoint: ChartDataPoint,
    onDismiss: () -> Unit
) {
    val dateFormatter = DateTimeFormatter.ofPattern("MMM dd, yyyy HH:mm")

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(20.dp)
            ) {
                Text(
                    "📅 ${dataPoint.label}",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Summary stats
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    StatItem(
                        label = "Sessions",
                        value = "${dataPoint.sessionCount}"
                    )
                    StatItem(
                        label = "Total Used",
                        value = "${(dataPoint.value * 1000).toInt()}g"
                    )
                }

                if (dataPoint.sessions.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        "Session Details",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    // List sessions
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        dataPoint.sessions.take(5).forEach { session ->
                            SessionItem(session = session, dateFormatter = dateFormatter)
                        }

                        if (dataPoint.sessions.size > 5) {
                            Text(
                                "... and ${dataPoint.sessions.size - 5} more",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("Close")
                }
            }
        }
    }
}

@Composable
fun StatItem(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = Color.Gray
        )
    }
}

@Composable
fun SessionItem(session: CookingSession, dateFormatter: DateTimeFormatter) {
    val startTime = Instant.ofEpochMilli(session.startTime)
        .atZone(ZoneId.systemDefault())
        .format(dateFormatter)
    val durationMin = session.durationSeconds / 60
    val consumedGrams = (session.weightConsumed * 1000).toInt()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFFF5F5F5))
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(
                startTime,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                "${durationMin} min",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )
        }
        Text(
            "${consumedGrams}g",
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

// ==========================================
// INFO TILE
// ==========================================

@Composable
fun ModernInfoTile(
    title: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    isWarning: Boolean = false
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = if (isWarning) Color(0xFFFFEBEE) else Color.White
        ),
        elevation = CardDefaults.cardElevation(2.dp),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (isWarning) Color.Red else Color.Gray,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.Gray
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = if (isWarning) Color.Red else Color.Black
            )
        }
    }
}
