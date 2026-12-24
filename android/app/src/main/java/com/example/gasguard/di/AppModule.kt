package com.example.gasguard.di

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Log
import androidx.room.Room
import com.example.gasguard.data.local.AppDatabase
import com.example.gasguard.data.local.dao.CookingSessionDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * AppModule - Updated for Firebase AI Logic
 *
 * CHANGES:
 * - Removed Retrofit/GeminiApi provider (no longer needed)
 * - Firebase AI Logic is initialized directly in GenerateAiAdviceUseCase
 * - No API key needed in code (Firebase handles it securely)
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    private const val TAG = "AppModule"

    // --- 1. Database Injection ---
    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            "gasguard_db"
        ).fallbackToDestructiveMigration()
            .build()
    }

    @Provides
    fun provideCookingSessionDao(db: AppDatabase): CookingSessionDao {
        return db.cookingSessionDao()
    }

    // --- 2. Bluetooth Injection ---
    // CRITICAL FIX: Return null safely when Bluetooth is unavailable
    @Provides
    @Singleton
    fun provideBluetoothAdapter(@ApplicationContext context: Context): BluetoothAdapter? {
        return try {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = manager?.adapter
            if (adapter == null) {
                Log.w(TAG, "BluetoothAdapter is null - Bluetooth may be unavailable")
            }
            adapter
        } catch (e: Exception) {
            Log.e(TAG, "Error getting BluetoothAdapter", e)
            null
        }
    }

    // NOTE: Firebase AI Logic (Gemini) is initialized directly in GenerateAiAdviceUseCase
    // using Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel("gemini-3.8-flash")
    // No need for Retrofit or manual API key handling!
}