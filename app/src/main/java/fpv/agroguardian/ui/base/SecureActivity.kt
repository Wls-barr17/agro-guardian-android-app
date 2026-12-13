package fpv.agroguardian.ui.base

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import fpv.agroguardian.R
import fpv.agroguardian.ui.auth.LoginActivity
import fpv.agroguardian.ui.dashboard.DashboardActivity
import fpv.agroguardian.ui.events.EventsActivity
import fpv.agroguardian.ui.reports.ReportsActivity
import fpv.agroguardian.ui.status.StatusActivity
import fpv.agroguardian.ui.video.VideoActivity
import fpv.agroguardian.util.toast

/**
 * A screen that requires a logged-in user. The session is checked when the screen is created and
 * every time it comes back to the foreground, so an expired or revoked session always ends at the
 * login screen.
 */
abstract class SecureActivity : BaseActivity() {

    /** The logged-in user. Valid after `super.onCreate` returns with [isReady] true. */
    protected var userId: Long = -1L
        private set

    /** False when the screen is closing because there is no valid session. */
    protected var isReady = false
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        val current = container.sessions.currentUserId()
        if (current == null) {
            goToLogin()
            return
        }
        userId = current
        isReady = true
    }

    private var afterLocalNetwork: (() -> Unit)? = null
    private val localNetworkPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = afterLocalNetwork
        afterLocalNetwork = null
        if (granted) action?.invoke()
        else toast("Sin el permiso de red local no se puede conectar con el analizador del PC", long = true)
    }

    /**
     * Runs [action] once the app may talk to devices on the local network. Since Android 17 that
     * is a runtime permission; without it, connections to the PC analyzer silently time out.
     */
    protected fun withLocalNetwork(action: () -> Unit) {
        if (hasLocalNetworkPermission()) {
            action()
        } else {
            afterLocalNetwork = action
            localNetworkPermission.launch(LOCAL_NETWORK)
        }
    }

    protected fun hasLocalNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT < 37 || checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    override fun onResume() {
        super.onResume()
        if (isReady && container.sessions.currentUserId() != userId) goToLogin()
    }

    protected fun goToLogin() {
        isReady = false
        startActivity(
            Intent(this, LoginActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        finish()
    }

    private companion object {
        const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }

    /** Wires the shared bottom navigation and tints the current tab green. */
    protected fun bindBottomNavigation(current: Class<*>) {
        val tabs = listOf(
            R.id.navHome to DashboardActivity::class.java,
            R.id.navVideo to VideoActivity::class.java,
            R.id.navAlerts to EventsActivity::class.java,
            R.id.navStatus to StatusActivity::class.java,
            R.id.navReports to ReportsActivity::class.java,
        )
        for ((id, target) in tabs) {
            val item = findViewById<View>(id) ?: continue
            val color = getColor(if (target == current) R.color.accent_green else R.color.text_secondary)
            (item as? ViewGroup)?.let { group ->
                (group.getChildAt(0) as? ImageView)?.setColorFilter(color)
                (group.getChildAt(1) as? TextView)?.setTextColor(color)
            }
            item.isSelected = target == current
            item.setOnClickListener {
                if (target == current) return@setOnClickListener
                startActivity(Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                // Switching tabs should not animate like opening a new screen.
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
    }
}
