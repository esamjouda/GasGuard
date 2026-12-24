package com.example.gasguard.ui.navigation

sealed class Screen(val route: String) {
    // 1. First time setup (Wizard)
    data object Onboarding : Screen("onboarding_screen")

    // 2. Main Dashboard (Live data)
    data object Dashboard : Screen("dashboard_screen")

    // 3. Settings (Tare, etc)
    data object Settings : Screen("settings_screen")
}