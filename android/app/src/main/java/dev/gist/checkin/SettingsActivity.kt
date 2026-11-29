package dev.gist.checkin

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.RadioGroup

/**
 * Profile settings: this profile's appearance and alarm pause (synced to your devices). This
 * device's own settings are in [ThisDeviceActivity]; profiles themselves in [ProfileActivity].
 */
class SettingsActivity : BaseActivity() {
    private lateinit var store: Store

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        render()
    }

    private fun render() {
        val col = column()
        col.add(header("Profile settings", Profiles.name(this, profileId)).apply { tag = "settings-header" })

        // Appearance
        val look = card()
        look.add(sectionTitle("Appearance"))
        val group = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val options = listOf(
            Store.THEME_SYSTEM to "System",
            Store.THEME_LIGHT to "Light",
            Store.THEME_DARK to "Dark",
        )
        val ids = options.mapIndexed { i, (mode, text) ->
            val rb = choiceTile(text).apply {
                id = View.generateViewId()
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
                isChecked = store.theme == mode
            }
            group.addView(rb, RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = dp(8)
            })
            rb.id to mode
        }.toMap()
        group.setOnCheckedChangeListener { _, checkedId ->
            val mode = ids[checkedId] ?: return@setOnCheckedChangeListener
            if (mode != store.theme) {
                store.theme = mode
                recreate()
            }
        }
        look.add(group, dp(10))
        col.add(look, dp(20))

        // Alarm
        val alarm = card()
        alarm.add(sectionTitle("While you check in"))
        alarm.add(label("After each tap, the alarm stays quiet for:", 15f), dp(6))
        val pauseGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val pauseIds = Store.PAUSE_CHOICES.mapIndexed { i, sec ->
            val rb = choiceTile("$sec s").apply {
                id = View.generateViewId()
                tag = "pause:$sec"
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
                isChecked = store.pauseSeconds == sec
            }
            pauseGroup.addView(rb, RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = dp(8)
            })
            rb.id to sec
        }.toMap()
        pauseGroup.setOnCheckedChangeListener { _, checkedId -> pauseIds[checkedId]?.let { store.pauseSeconds = it } }
        alarm.add(pauseGroup, dp(10))
        alarm.add(muted("If the countdown runs out before you finish, the alarm rings again. Applies to every check-in.", 13f), dp(8))
        col.add(alarm, dp(12))

        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (debuggable && SyncthingEngine.shared(this).available) col.add(syncthingCard(), dp(12))

        setContentView(screen(col))
    }

    /** What the Easy Connect experiment last said (kept across re-renders). */
    private var syncthingStatus: String? = null

    /**
     * Debug builds only: start and stop Gist's Syncthing by hand, and see its version, device
     * ID and size (Easy Connect itself is in Connections).
     */
    private fun syncthingCard() = card().apply {
        tag = "syncthing-experiment"
        val engine = SyncthingEngine.shared(this@SettingsActivity)
        add(sectionTitle("Syncthing (debug)"))
        add(label("Debug builds only: checks Gist's Syncthing starts, answers and stops on this phone. " +
            "Automatic connections are made in Connections.", 15f), dp(6))
        val status = muted(syncthingStatus ?: if (engine.running) "Running" else "Stopped", 13f).apply {
            tag = "syncthing-status"
            setTextIsSelectable(true)
        }
        add(status, dp(6))
        val button = outlineButton(if (engine.running) "Stop Syncthing" else "Start Syncthing") {}.apply { tag = "syncthing-toggle" }
        button.setOnClickListener {
            button.isEnabled = false
            status.text = if (engine.running) "Stopping…" else "Starting…"
            Thread {
                val text = try {
                    if (engine.running) {
                        engine.stop()
                        "Stopped"
                    } else {
                        val t0 = System.currentTimeMillis()
                        engine.start()
                        "Running Syncthing ${engine.version()}, started in ${System.currentTimeMillis() - t0} ms\n" +
                            "Device ID: ${engine.deviceId()}\n" +
                            "Program: ${engine.binary.length() / (1024 * 1024)} MB"
                    }
                } catch (e: Exception) {
                    "Couldn't: ${e.message}"
                }
                runOnUiThread {
                    syncthingStatus = text
                    render()
                }
            }.start()
        }
        add(button, dp(10))
    }

}
