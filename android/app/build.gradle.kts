import java.util.Properties

// Firebase settings come from local.properties (not committed). See local.properties.example.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
fun localProperty(key: String): String = localProperties.getProperty(key, "")

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("kotlin-kapt")
    id("com.google.dagger.hilt.android")
    id("com.google.gms.google-services")
}

android {
    namespace = "com.example.gasguard"
    compileSdk = 36  // Updated from 35 to 36 for Firebase BoM 34.7.0 compatibility

    defaultConfig {
        applicationId = "com.example.gasguard"
        minSdk = 26
        targetSdk = 35  // Can keep targetSdk at 35
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "FIREBASE_DATABASE_URL", "\"${localProperty("gasguard.firebaseDatabaseUrl")}\"")
        buildConfigField("String", "FIREBASE_AUTH_EMAIL", "\"${localProperty("gasguard.firebaseAuthEmail")}\"")
        buildConfigField("String", "FIREBASE_AUTH_PASSWORD", "\"${localProperty("gasguard.firebaseAuthPassword")}\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    // --- ANDROID & COMPOSE ---
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)

    // --- TESTING ---
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // --- CONNECTIVITY & SENSORS ---
    implementation("com.google.accompanist:accompanist-permissions:0.34.0")

    // --- ARCHITECTURE (HILT) ---
    implementation("com.google.dagger:hilt-android:2.51.1")
    kapt("com.google.dagger:hilt-android-compiler:2.51.1")
    implementation("androidx.hilt:hilt-navigation-compose:1.2.0")

    // --- DATABASE (ROOM) ---
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")

    // --- SETTINGS (DATASTORE) ---
    implementation("androidx.datastore:datastore-preferences:1.0.0")

    // --- NETWORK (RETROFIT) ---
    implementation("com.squareup.retrofit2:retrofit:2.9.0")
    implementation("com.squareup.retrofit2:converter-gson:2.9.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")

    // --- NAVIGATION ---
    implementation("androidx.navigation:navigation-compose:2.7.7")

    // --- FIREBASE ---
    // Using BoM 34.7.0 which includes firebase-ai
    implementation(platform("com.google.firebase:firebase-bom:34.7.0"))

    // Firebase Libraries (Versions controlled by BoM)
    implementation("com.google.firebase:firebase-database")
    implementation("com.google.firebase:firebase-analytics")
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-messaging")
    implementation("com.google.firebase:firebase-common")

    // Firebase AI Logic (for Gemini)
    implementation("com.google.firebase:firebase-ai")

    // --- COROUTINES ---
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.7.3")

    // --- ICONS ---
    implementation("androidx.compose.material:material-icons-extended:1.5.4")
}