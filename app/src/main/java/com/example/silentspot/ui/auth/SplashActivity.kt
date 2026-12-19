package com.example.silentspot.ui.auth

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import com.example.silentspot.data.repository.AuthRepository
import com.example.silentspot.databinding.ActivitySplashBinding
import com.example.silentspot.ui.dashboard.DashboardActivity
import com.example.silentspot.utils.AppConstants

class SplashActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySplashBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)

        playSplashLogoAnimation()
        routeToDashboardOrLogin()
    }

    private fun playSplashLogoAnimation() {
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

    private fun routeToDashboardOrLogin() {
        binding.root.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed

            val destinationActivity = runCatching {
                if (AuthRepository.hasActiveUserSession(this)) {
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
        }, AppConstants.SPLASH_DELAY_MS)
    }

    private companion object {
        const val TAG = "SplashActivity"
    }
}
