package com.example.gasguard.ui.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.example.gasguard.ui.screens.dashboard.HomeScreen
import com.example.gasguard.ui.screens.onboarding.WizardScreen
import com.example.gasguard.ui.screens.settings.SettingsScreen

@Composable
fun GasNavGraph(
    navController: NavHostController,
    startDestination: String
) {
    NavHost(
        navController = navController,
        startDestination = startDestination
    ) {

        // Route: Onboarding Wizard
        composable(Screen.Onboarding.route) {
            WizardScreen(navController)
        }

        // Route: Main Dashboard
        composable(Screen.Dashboard.route) {
            HomeScreen(navController)
        }

        // Route: Settings
        composable(Screen.Settings.route) {
            SettingsScreen(navController)
        }
    }
}