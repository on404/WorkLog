package io.github.on404.worklog.wear

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import android.widget.Toast

/** Opened from the app list (status + button) or from the tile's button (checks in / out at once). */
class WatchActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var today: TextView
    private lateinit var button: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_watch)
        status = findViewById(R.id.status)
        today = findViewById(R.id.today)
        button = findViewById(R.id.toggle)
        button.setOnClickListener { toggle(finishAfter = false) }
        if (savedInstanceState == null && intent?.getBooleanExtra(EXTRA_TOGGLE, false) == true) toggle(finishAfter = true)
    }

    override fun onResume() {
        super.onResume()
        Watch.helloIfNeeded(this)
        show()
    }

    private fun toggle(finishAfter: Boolean) {
        button.isEnabled = false
        Watch.toggle(this) { ok ->
            button.isEnabled = true
            Toast.makeText(this, if (ok) R.string.sent else R.string.no_phone, Toast.LENGTH_SHORT).show()
            show()
            if (finishAfter) Handler(Looper.getMainLooper()).postDelayed({ finish() }, 900)
        }
    }

    private fun show() {
        val s = Watch.status(this)
        val now = System.currentTimeMillis()
        status.text = when {
            !s.known -> getString(R.string.open_phone)
            s.atWork -> getString(R.string.at_work_since, Watch.time(this, s.since))
            else -> getString(R.string.not_at_work)
        }
        today.text = if (s.known) getString(R.string.today, Watch.duration(s.today + s.running(now))) else ""
        button.setText(if (s.atWork) R.string.btn_out else R.string.btn_in)
        button.contentDescription = getString(if (s.atWork) R.string.check_out else R.string.check_in)
        button.background.mutate().setTint(getColor(if (s.atWork) R.color.check_out else R.color.check_in))
    }

    companion object {
        const val EXTRA_TOGGLE = "toggle"
    }
}
