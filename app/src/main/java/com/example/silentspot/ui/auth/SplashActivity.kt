package com.example.silentspot.ui.auth

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import com.example.silentspot.data.repository.AuthRepository
import com.example.silentspot.databinding.ActivitySplashBinding
import com.example.silentspot.ui.dashboard.DashboardActivity
import com.example.silentspot.utils.Constants

/**
 * Entry-point splash screen displayed briefly when SilentSpot launches.
 *
 * Execution Flow:
 * 1. Animates logo and progress spinner on screen.
 * 2. Waits `Constants.SPLASH_DELAY_MS` (1.5 seconds).
 * 3. Checks `AuthRepository.isLoggedIn()` via `SessionManager`.
 * 4. Navigates directly to `DashboardActivity` if signed in, or `LoginActivity` otherwise.
 */
class SplashActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySplashBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)

        startIntroAnimations()
        scheduleNextScreenNavigation()
    }

    private fun startIntroAnimations() {
        binding.layoutSplashContent.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(600)
            .setStartDelay(150)

        binding.progressSplash.animate()
            .alpha(1f)
            .setDuration(400)
            .setStartDelay(500)
    }

    /**
     * PURPOSE: Routes the user to the appropriate starting screen after the splash delay.
     * INPUT: No parameters.
     * PROCESS: Uses `binding.root.postDelayed` (auto-cancelled if view detaches), checks `AuthRepository.isLoggedIn(this)`, and falls back to `LoginActivity` if reading preferences fails.
     * OUTPUT: Launches either `DashboardActivity` or `LoginActivity` and finishes `SplashActivity`.
     * CALLS: AuthRepository.isLoggedIn(), DashboardActivity, and LoginActivity.
     */
    private fun scheduleNextScreenNavigation() {
        binding.root.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed

            val destinationActivity = runCatching {
                if (AuthRepository.isLoggedIn(this)) {
                    DashboardActivity::class.java
                } else {
                    LoginActivity::class.java
                }
            }.getOrElse { exception ->
                Log.e(TAG, "Failed to read local session state; routing to LoginActivity", exception)
                LoginActivity::class.java
            }

            startActivity(Intent(this, destinationActivity))
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }, Constants.SPLASH_DELAY_MS)
    }

    private companion object {
        const val TAG = "SplashActivity"
    }
}
