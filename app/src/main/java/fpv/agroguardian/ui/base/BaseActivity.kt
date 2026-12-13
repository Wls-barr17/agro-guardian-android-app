package fpv.agroguardian.ui.base

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import fpv.agroguardian.AgroGuardianApp
import fpv.agroguardian.AppContainer
import fpv.agroguardian.ui.SplashActivity

/**
 * Common setup for every screen: edge-to-edge drawing, the screenshot block (FLAG_SECURE) and
 * access to the [AppContainer]. If the encrypted database is not open (for example the process was
 * restored after the Keystore key was lost), the screen hands over to the splash screen, which
 * explains the problem.
 */
abstract class BaseActivity : AppCompatActivity() {

    protected val app: AgroGuardianApp get() = application as AgroGuardianApp

    /** Null only when the database could not be opened; the activity is already finishing then. */
    protected var containerOrNull: AppContainer? = null
        private set

    protected val container: AppContainer get() = requireNotNull(containerOrNull)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        containerOrNull = runCatching { app.container }.getOrNull()
        if (containerOrNull == null && this !is SplashActivity) {
            startActivity(Intent(this, SplashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            finish()
            return
        }
        applyScreenshotPolicy()
    }

    override fun onResume() {
        super.onResume()
        applyScreenshotPolicy()
    }

    private fun applyScreenshotPolicy() {
        val block = containerOrNull?.let { runCatching { it.settings.blockScreenshots }.getOrDefault(true) } ?: true
        if (block) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
