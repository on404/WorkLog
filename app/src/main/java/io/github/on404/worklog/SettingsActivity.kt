package io.github.on404.worklog

import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.snackbar.Snackbar

/** Settings as a normal page: every change is saved at once; Back returns to the app. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var root: View
    private val lock = AppLock(this)
    private val ui = SettingsUi(this, { msg, action, onAction -> snack(msg, action, onAction) }) {
        AppSync.onDataChanged(applicationContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Look.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        root = findViewById(R.id.settingsRoot)
        findViewById<MaterialToolbar>(R.id.settingsToolbar).setNavigationOnClickListener { finish() }
        ui.bind(root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
        val scroll = findViewById<View>(R.id.settingsScroll)
        val bottom = scroll.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            root.updatePadding(left = bars.left, top = bars.top, right = bars.right)
            scroll.updatePadding(bottom = bottom + maxOf(bars.bottom, ime.bottom))
            insets
        }
    }

    override fun onStart() {
        super.onStart()
        lock.onStart()
    }

    override fun onStop() {
        super.onStop()
        lock.onStop()
    }

    override fun onResume() {
        super.onResume()
        lock.onResume()
        ui.onResume()
        if (AutoCheckIn.isEnabled(this)) AutoCheckIn.register(applicationContext)
    }

    private fun snack(msg: String, action: String?, onAction: (() -> Unit)?) {
        val bar = Snackbar.make(root, msg, Snackbar.LENGTH_LONG)
        if (action != null && onAction != null) bar.setAction(action) { onAction() }
        bar.show()
    }
}
