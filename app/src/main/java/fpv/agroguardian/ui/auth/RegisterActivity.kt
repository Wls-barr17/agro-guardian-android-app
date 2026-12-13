package fpv.agroguardian.ui.auth

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.util.Patterns
import androidx.lifecycle.lifecycleScope
import fpv.agroguardian.data.UserRepository.RegisterResult
import fpv.agroguardian.databinding.ActivityRegisterBinding
import fpv.agroguardian.security.PasswordPolicy
import fpv.agroguardian.ui.base.BaseActivity
import fpv.agroguardian.ui.dashboard.DashboardActivity
import fpv.agroguardian.util.applySystemBarPadding
import fpv.agroguardian.util.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Creates a local account.
 *
 * All flights and detections on the phone are shared by its accounts, so open sign-up would let
 * anyone bypass the login. Sign-up is therefore open only while the phone has no account (the first
 * one is the owner); after that, only a logged-in user can add another operator, and the new
 * account does not replace the current session.
 */
class RegisterActivity : BaseActivity() {
    private lateinit var binding: ActivityRegisterBinding
    private var addedByOperator = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        addedByOperator = container.sessions.currentUserId() != null
        if (!addedByOperator && container.users.hasAnyUser()) {
            toast("Ya existe una cuenta en este teléfono. Inicia sesión para añadir operadores.", long = true)
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        binding = ActivityRegisterBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarPadding()

        binding.btnTogglePassword.setOnClickListener {
            PasswordVisibility.toggle(binding.edtPassword, binding.btnTogglePassword)
        }
        binding.btnToggleConfirmPassword.setOnClickListener {
            PasswordVisibility.toggle(binding.edtConfirmPassword, binding.btnToggleConfirmPassword)
        }
        binding.btnGoToLogin.setOnClickListener {
            if (!addedByOperator) startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }
        if (addedByOperator) {
            binding.tvHeading.text = "Añadir operador"
            binding.btnGoToLogin.text = "Cancelar"
        } else {
            // First run: there is no account to log in to yet.
            binding.btnGoToLogin.visibility = View.GONE
        }
        binding.btnCreateAccount.setOnClickListener { register() }
    }

    private fun register() {
        val name = binding.edtFullName.text.toString().trim()
        val username = binding.edtUsername.text.toString().trim()
        val email = binding.edtEmail.text.toString().trim()
        val password = binding.edtPassword.text.toString().toCharArray()
        val confirmation = binding.edtConfirmPassword.text.toString().toCharArray()

        val error = when {
            name.length !in 2..80 -> binding.edtFullName to "Escribe tu nombre (2 a 80 caracteres)"
            !USERNAME.matches(username) -> binding.edtUsername to "3 a 32 caracteres: letras, números, punto, guion o guion bajo"
            !Patterns.EMAIL_ADDRESS.matcher(email).matches() -> binding.edtEmail to "Correo no válido"
            PasswordPolicy.validate(password, username) != null -> binding.edtPassword to PasswordPolicy.validate(password, username)
            !password.contentEquals(confirmation) -> binding.edtConfirmPassword to "Las contraseñas no coinciden"
            else -> null
        }
        confirmation.fill('\u0000')
        if (error != null) {
            password.fill('\u0000')
            error.first.error = error.second
            error.first.requestFocus()
            return
        }

        binding.btnCreateAccount.isEnabled = false
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    runCatching {
                        val outcome = container.users.register(name, username, email, password)
                        if (outcome is RegisterResult.Success && !addedByOperator) container.sessions.start(outcome.userId)
                        outcome
                    }
                } finally {
                    password.fill('\u0000')
                }
            }
            binding.btnCreateAccount.isEnabled = true
            result.onSuccess { outcome ->
                when (outcome) {
                    is RegisterResult.Success -> {
                        toast("Cuenta creada")
                        if (addedByOperator) {
                            finish()
                            return@onSuccess
                        }
                        startActivity(
                            Intent(this@RegisterActivity, DashboardActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                        )
                        finish()
                    }
                    RegisterResult.Duplicate -> toast("El usuario o el correo ya están registrados", long = true)
                }
            }.onFailure { toast("No se pudo guardar la cuenta", long = true) }
        }
    }

    private companion object {
        val USERNAME = Regex("^[A-Za-z0-9._-]{3,32}$")
    }
}
