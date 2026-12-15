package com.example.gasguard.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.gasguard.domain.model.GasState
import com.example.gasguard.ui.theme.GasAmber
import com.example.gasguard.ui.theme.GasBlue
import com.example.gasguard.ui.theme.GasGreen
import com.example.gasguard.ui.theme.GasRed

@Composable
fun StatusCard(
    currentState: GasState,
    modifier: Modifier = Modifier
) {
    // Determine Color & Icon based on State ID
    val (backgroundColor, iconVector) = when (currentState) {
        GasState.IDLE -> GasGreen to Icons.Default.CheckCircle
        GasState.COOKING -> GasAmber to Icons.Default.Warning
        GasState.REFILL -> GasBlue to Icons.Default.CheckCircle
        // FIXED: Merged Slow/Fast leak into single LEAK state
        GasState.LEAK -> GasRed to Icons.Default.Warning
        else -> Color.Gray to Icons.Default.CheckCircle
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = backgroundColor)
    ) {
        Row(
            modifier = Modifier
                .padding(20.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "SYSTEM STATUS",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.8f)
                )
                Text(
                    text = currentState.displayName,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }

            Icon(
                imageVector = iconVector,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(48.dp)
            )
        }
    }
}