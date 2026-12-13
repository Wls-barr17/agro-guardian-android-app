package fpv.agroguardian.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import fpv.agroguardian.databinding.ActivitySplashBinding
import fpv.agroguardian.ui.auth.LoginActivity
import fpv.agroguardian.ui.auth.RegisterActivity
import fpv.agroguardian.ui.base.BaseActivity
import fpv.agroguardian.ui.dashboard.DashboardActivity
import fpv.agroguardian.util.applySystemBarPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Entry point. Opens the encrypted database and routes to the dashboard (valid session), the login
 * screen, or account creation on a fresh install. If the database cannot be decrypted it explains
 * why and offers a retry or a confirmed reset.
 */
class SplashActivity : BaseActivity() {
    private lateinit var binding: ActivitySplashBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarPadding()
        binding.btnRetry.setOnClickListener { route() }
        binding.btnReset.setOnClickListener { confirmReset() }
        route()
    }

    private fun route() {
        showError(false)
        lifecycleScope.launch {
            val destination = withContext(Dispatchers.IO) {
                runCatching {
                    val container = app.container
                    when {
                        container.sessions.currentUserId() != null -> DashboardActivity::class.java
                        !container.users.hasAnyUser() -> RegisterActivity::class.java
                        else -> LoginActivity::class.java
                    }
                }
            }
            delay(300)
            destination.onSuccess { target ->
                startActivity(Intent(this@SplashActivity, target))
                finish()
            }.onFailure { showError(true) }
        }
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle("¿Restablecer datos locales?")
            .setMessage("Se borrarán todas las cuentas, vuelos, eventos y ajustes de este teléfono. Esta acción no se puede deshacer.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Borrar todo") { _, _ ->
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { app.resetLocalData() } }
                    if (result.isSuccess) route() else showError(true)
                }
            }
            .show()
    }

    private fun showError(visible: Boolean) {
        binding.errorPanel.visibility = if (visible) View.VISIBLE else View.GONE
        binding.progress.visibility = if (visible) View.GONE else View.VISIBLE
    }
}
