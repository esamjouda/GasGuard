package com.example.gasguard.ui.screens.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.example.gasguard.domain.model.ConnectionState
import com.example.gasguard.ui.navigation.Screen

@Composable
fun WizardScreen(
    navController: NavController,
    viewModel: WizardViewModel = hiltViewModel()
) {
    val step by viewModel.currentStep.collectAsState()
    val connState by viewModel.connectionState.collectAsState(initial = ConnectionState.DISCONNECTED)
    // FIX: Collect uiState to access validation errors and setup status
    val uiState by viewModel.uiState.collectAsState()

    // Auto-advance if connected during step 1
    LaunchedEffect(connState) {
        if (step == 1 && connState == ConnectionState.CONNECTED) {
            kotlinx.coroutines.delay(1000)
            viewModel.nextStep()
        }
    }

    // Auto-navigate to Dashboard when finished (Step 5)
    LaunchedEffect(step) {
        if (step == 5) {
            navController.navigate(Screen.Dashboard.route) {
                popUpTo(Screen.Onboarding.route) { inclusive = true }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(Icons.Default.Settings, null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.height(16.dp))

            when (step) {
                0 -> WelcomeStep { viewModel.nextStep() }
                1 -> ScanStep(viewModel)
                2 -> TareStep(viewModel) { viewModel.nextStep() }
                3 -> ConfigStep(viewModel) { viewModel.nextStep() }
                4 -> NetworkStep(viewModel, uiState)  // FIXED: Pass uiState
            }
        }
    }
}

// --- SUB-SCREENS ---

@Composable
fun WelcomeStep(onNext: () -> Unit) {
    Text("Welcome to GasGuard", style = MaterialTheme.typography.headlineMedium)
    Spacer(modifier = Modifier.height(8.dp))
    Text(
        text = "Let's set up your gas monitoring system.",
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium
    )
    Spacer(modifier = Modifier.height(32.dp))
    Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) {
        Text("Get Started")
    }
}

@Composable
fun ScanStep(viewModel: WizardViewModel) {
    val isScanning by viewModel.isScanning.collectAsState()
    val connState by viewModel.connectionState.collectAsState()

    Text("Connect to Device", style = MaterialTheme.typography.titleLarge)
    Spacer(modifier = Modifier.height(16.dp))

    when {
        isScanning -> {
            Text("Searching for GasGuard...", textAlign = TextAlign.Center)
            Spacer(modifier = Modifier.height(16.dp))
            CircularProgressIndicator()
        }
        connState == ConnectionState.CONNECTING -> {
            Text("Connecting...", textAlign = TextAlign.Center)
            Spacer(modifier = Modifier.height(16.dp))
            CircularProgressIndicator()
        }
        connState == ConnectionState.CONNECTED -> {
            Text("✓ Connected!", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.primary)
        }
        else -> {
            Text(
                text = "Make sure your GasGuard device is powered on.",
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(24.dp))
            Button(onClick = { viewModel.startScanning() }, modifier = Modifier.fillMaxWidth()) {
                Text("Scan for Devices")
            }
        }
    }
}

@Composable
fun TareStep(viewModel: WizardViewModel, onNext: () -> Unit) {
    val tareInput by viewModel.tareInput.collectAsState()
    val netInput by viewModel.netInput.collectAsState()

    Text("Cylinder Configuration", style = MaterialTheme.typography.titleLarge)
    Text(
        text = "Enter your gas cylinder specifications.",
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium
    )
    Spacer(modifier = Modifier.height(24.dp))

    OutlinedTextField(
        value = tareInput,
        onValueChange = { viewModel.updateCylinderInputs(it, netInput) },
        label = { Text("Empty Cylinder Weight (kg)") },
        placeholder = { Text("14.5") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(modifier = Modifier.height(12.dp))

    OutlinedTextField(
        value = netInput,
        onValueChange = { viewModel.updateCylinderInputs(tareInput, it) },
        label = { Text("Gas Net Weight (kg)") },
        placeholder = { Text("14.2") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(modifier = Modifier.height(24.dp))

    Button(onClick = { viewModel.performTare(); onNext() }, modifier = Modifier.fillMaxWidth()) {
        Text("Calibrate & Continue")
    }
}

@Composable
fun ConfigStep(viewModel: WizardViewModel, onNext: () -> Unit) {
    Text("Almost Done!", style = MaterialTheme.typography.titleLarge)
    Text(
        text = "Your device is ready. Let's configure connectivity.",
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium
    )
    Spacer(modifier = Modifier.height(32.dp))
    Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) {
        Text("Configure Network")
    }
}

@Composable
fun NetworkStep(viewModel: WizardViewModel, uiState: WizardUiState) {
    val ssid by viewModel.wifiSsid.collectAsState()
    val password by viewModel.wifiPassword.collectAsState()
    val email by viewModel.emergencyEmail.collectAsState()

    Text("Connectivity Setup", style = MaterialTheme.typography.titleLarge)
    Text(
        text = "Connect your device to WiFi for remote alerts.",
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium
    )
    Spacer(modifier = Modifier.height(24.dp))

    // FIX: Show validation errors
    if (uiState.validationError != null) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer
            )
        ) {
            Text(
                text = uiState.validationError,
                modifier = Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
    }

    // FIX: Show status card with Device ID info and retry button
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (uiState.deviceId != null)
                MaterialTheme.colorScheme.primaryContainer
            else
                MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Connection Status",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelMedium
                    )
                    Text(
                        if (uiState.isConnected) "✓ Connected" else "○ Disconnected",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.isConnected)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Device ID",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelMedium
                    )
                    Text(
                        uiState.deviceId ?: "Waiting...",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.deviceId != null)
                            MaterialTheme.colorScheme.onPrimaryContainer
                        else
                            MaterialTheme.colorScheme.error
                    )
                }

                // FIX: Retry button for Device ID
                if (uiState.deviceId == null && uiState.isConnected) {
                    IconButton(
                        onClick = { viewModel.retryDeviceId() }
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Retry Device ID",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
    Spacer(modifier = Modifier.height(16.dp))

    // WiFi Name
    OutlinedTextField(
        value = ssid,
        onValueChange = { viewModel.updateNetworkConfig(it, password, email) },
        label = { Text("WiFi Network Name (SSID)") },
        leadingIcon = { Icon(Icons.Default.Notifications, null) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(modifier = Modifier.height(12.dp))

    // WiFi Password
    OutlinedTextField(
        value = password,
        onValueChange = { viewModel.updateNetworkConfig(ssid, it, email) },
        label = { Text("WiFi Password") },
        leadingIcon = { Icon(Icons.Default.Lock, null) },
        visualTransformation = PasswordVisualTransformation(),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(modifier = Modifier.height(12.dp))

    // Emergency Email
    OutlinedTextField(
        value = email,
        onValueChange = { viewModel.updateNetworkConfig(ssid, password, it) },
        label = { Text("Emergency Email") },
        placeholder = { Text("supervisor@example.com") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )

    Spacer(modifier = Modifier.height(32.dp))

    // FIX: Button shows loading state and is disabled when processing
    Button(
        onClick = {
            viewModel.clearError()  // Clear previous errors
            viewModel.finishSetup()
        },
        modifier = Modifier.fillMaxWidth(),
        enabled = uiState.deviceId != null && ssid.isNotBlank()  // Require Device ID and WiFi
    ) {
        if (uiState.isSetupComplete) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = MaterialTheme.colorScheme.onPrimary
            )
            Spacer(modifier = Modifier.size(8.dp))
            Text("Saving...")
        } else {
            Icon(Icons.Default.Check, null)
            Spacer(modifier = Modifier.size(8.dp))
            Text("Finish & Save")
        }
    }

    // FIX: Show helpful actions if device ID is missing
    if (uiState.deviceId == null && uiState.isConnected) {
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(
            onClick = { viewModel.retryDeviceId() },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Refresh, null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Retry Device ID")
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            "If the issue persists, try disconnecting and reconnecting.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
