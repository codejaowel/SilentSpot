package com.example.silentspot.ui.auth

import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import com.example.silentspot.R
import com.example.silentspot.data.repository.AuthRepository
import com.example.silentspot.databinding.ActivityLoginBinding
import com.example.silentspot.ui.dashboard.DashboardActivity
import com.example.silentspot.utils.isValidEmail
import com.example.silentspot.utils.navigateTo
import com.example.silentspot.utils.textOf
import com.example.silentspot.utils.visibleIf

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnLogin.setOnClickListener { attemptLogin() }

        binding.etLoginPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attemptLogin()
                true
            } else {
                false
            }
        }

        binding.tvLoginRegisterLink.setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.slide_out_right)
        }
    }

    private fun attemptLogin() = with(binding) {
        val email = etLoginEmail.textOf()
        val password = etLoginPassword.textOf(trim = false)
        val requiredError = getString(R.string.error_field_required)

        tilLoginEmail.error = when {
            email.isEmpty() -> requiredError
            !email.isValidEmail() -> getString(R.string.error_invalid_email)
            else -> null
        }
        tilLoginPassword.error = if (password.isEmpty()) requiredError else null

        if (tilLoginEmail.error != null || tilLoginPassword.error != null) return@with

        setLoading(true)
        AuthRepository.signIn(
            context = this@LoginActivity,
            email = email,
            password = password,
            onSuccess = {
                if (isFinishing || isDestroyed) return@signIn
                navigateTo(DashboardActivity::class.java)
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@signIn
                setLoading(false)
                tilLoginPassword.error = errorMessage
            }
        )
    }

    private fun setLoading(isLoading: Boolean) = with(binding) {
        layoutLoginLoading.visibleIf(isLoading)
        listOf(btnLogin, etLoginEmail, etLoginPassword).forEach { it.isEnabled = !isLoading }
    }
}
