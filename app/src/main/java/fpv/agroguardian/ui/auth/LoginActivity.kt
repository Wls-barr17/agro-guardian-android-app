package fpv.agroguardian.ui.auth

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.lifecycle.lifecycleScope
import fpv.agroguardian.data.UserRepository.LoginResult
import fpv.agroguardian.databinding.ActivityLoginBinding
import fpv.agroguardian.ui.base.BaseActivity
import fpv.agroguardian.ui.dashboard.DashboardActivity
import fpv.agroguardian.util.Formats
import fpv.agroguardian.util.applySystemBarPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Local login. Hashing runs off the main thread; lockouts and errors are shown inline. */
class LoginActivity : BaseActivity() {
    private lateinit var binding: ActivityLoginBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarPadding()

        binding.btnTogglePassword.setOnClickListener {
            PasswordVisibility.toggle(binding.edtPassword, binding.btnTogglePassword)
        }
        binding.btnLogin.setOnClickListener { authenticate() }
        binding.edtPassword.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) authenticate()
            false
        }
        // Sign-up from the login screen only exists before the first account is created.
        lifecycleScope.launch {
            val hasUsers = withContext(Dispatchers.IO) { container.users.hasAnyUser() }
            binding.btnGoToRegister.visibility = if (hasUsers) View.GONE else View.VISIBLE
        }
        binding.btnGoToRegister.setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
        }
    }

    private fun authenticate() {
        val login = binding.edtUsername.text.toString().trim()
        val password = binding.edtPassword.text.toString().toCharArray()
        if (login.isEmpty()) binding.edtUsername.error = "Ingresa usuario o correo"
        if (password.isEmpty()) binding.edtPassword.error = "Ingresa la contraseña"
        if (login.isEmpty() || password.isEmpty()) return

        setBusy(true)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    runCatching { container.users.login(login, password) }
                } finally {
                    password.fill('\u0000')
                }
            }
            setBusy(false)
            result.onSuccess { outcome ->
                when (outcome) {
                    is LoginResult.Success -> {
                        withContext(Dispatchers.IO) { container.sessions.start(outcome.userId) }
                        binding.edtPassword.text?.clear()
                        startActivity(Intent(this@LoginActivity, DashboardActivity::class.java))
                        finish()
                    }
                    LoginResult.InvalidCredentials -> showError("Usuario o contraseña incorrectos")
                    is LoginResult.Locked -> showError(
                        "Demasiados intentos fallidos. Cuenta bloqueada hasta las ${Formats.time(outcome.untilMillis)}.",
                    )
                }
            }.onFailure { showError("No fue posible validar la cuenta") }
        }
    }

    private fun showError(message: String) {
        binding.tvLoginError.text = message
        binding.tvLoginError.visibility = View.VISIBLE
    }

    private fun setBusy(busy: Boolean) {
        binding.btnLogin.isEnabled = !busy
        binding.btnLogin.text = if (busy) "Verificando…" else "Iniciar sesión"
        if (busy) binding.tvLoginError.visibility = View.GONE
    }
}
