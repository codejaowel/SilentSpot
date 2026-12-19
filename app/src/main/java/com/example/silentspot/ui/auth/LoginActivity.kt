package com.example.silentspot.ui.auth

import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import com.example.silentspot.R
import com.example.silentspot.data.repository.AuthRepository
import com.example.silentspot.databinding.ActivityLoginBinding
import com.example.silentspot.ui.dashboard.DashboardActivity
import com.example.silentspot.utils.getInputText
import com.example.silentspot.utils.isValidEmailFormat
import com.example.silentspot.utils.openActivityAndClearBackstack
import com.example.silentspot.utils.setVisibleOrGone

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        AuthRepository.ensureDefaultAdminAccountInFirestore()

        binding.btnLogin.setOnClickListener { validateAndSignInUser() }

        binding.etLoginPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                validateAndSignInUser()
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

    private fun validateAndSignInUser() = with(binding) {
        val email = etLoginEmail.getInputText()
        val password = etLoginPassword.getInputText(trim = false)
        val requiredError = getString(R.string.error_field_required)

        tilLoginEmail.error = when {
            email.isEmpty() -> requiredError
            !email.isValidEmailFormat() -> getString(R.string.error_invalid_email)
            else -> null
        }
        tilLoginPassword.error = if (password.isEmpty()) requiredError else null

        if (tilLoginEmail.error != null || tilLoginPassword.error != null) return@with

        showLoginLoadingState(true)
        AuthRepository.signInUserWithFirestore(
            context = this@LoginActivity,
            email = email,
            password = password,
            onSuccess = {
                if (isFinishing || isDestroyed) return@signInUserWithFirestore
                openActivityAndClearBackstack(DashboardActivity::class.java)
            },
            onError = { errorMessage ->
                if (isFinishing || isDestroyed) return@signInUserWithFirestore
                showLoginLoadingState(false)
                tilLoginPassword.error = errorMessage
            }
        )
    }

    private fun showLoginLoadingState(isLoading: Boolean) = with(binding) {
        layoutLoginLoading.setVisibleOrGone(isLoading)
        listOf(btnLogin, etLoginEmail, etLoginPassword).forEach { it.isEnabled = !isLoading }
    }
}
