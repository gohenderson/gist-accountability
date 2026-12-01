package dev.gist.checkin

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.RadioGroup

/**
 * Settings, in two parts. This profile: its appearance and alarm pause (they go to your other
 * devices), with a link to its page (picture, name, deleting it). This device: its name (as
 * your other devices list it), whether it rings, its Gist folder, automatic connections, and
 * stopping syncing with your devices. Connections links to the This device part until it's
 * named ([EXTRA_SECTION]).
 */
class SettingsActivity : BaseActivity() {
    private lateinit var store: Store

    /** What Gist's Syncthing last said (automatic connections on). */
    private var easyStatus: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        render()
        if (savedInstanceState == null && intent.getStringExtra(EXTRA_SECTION) == SECTION_DEVICE) {
            scroll?.post { scroll?.let { s -> s.findViewWithTag<View>("settings-device")?.let { s.scrollTo(0, it.top) } } }
        }
    }

    override fun onResume() {
        super.onResume()
        render()
        if (EasyConnect.isOn(this)) Thread {
            val s = runCatching { EasyConnect.status(this) }.getOrNull()
            runOnUiThread { if (!isFinishing && s != easyStatus) { easyStatus = s; render() } }
        }.start()
    }

    override fun onPause() {
        super.onPause()
        saveName()
    }

    private var scroll: android.widget.ScrollView? = null
    private var nameField: EditText? = null

    private fun saveName() {
        nameField?.let { Devices(this).name = it.text.toString() }
    }

    /** A part of the page: "This profile", "This device". */
    private fun part(text: String, key: String) = label(text, 18f, bold = true).apply { tag = key }

    private fun render() {
        saveName()
        val y = scroll?.scrollY ?: 0
        val col = column()
        col.add(header("Settings").apply { tag = "settings-header" })

        col.add(part("This profile", "settings-profile-part"), dp(20))
        col.add(profileCard(), dp(8))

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
        col.add(look, dp(12))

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

        col.add(part("This device", "settings-device"), dp(28))
        deviceCards(col)

        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (debuggable && SyncthingEngine.shared(this).available) col.add(syncthingCard(), dp(12))

        scroll = screen(col).also {
            setContentView(it)
            it.restoreScroll(y)
        }
    }

    /** The profile: its picture and name, opening its page (picture, name, deleting it). */
    private fun profileCard() = card().apply {
        tag = "settings-profile"
        val name = Profiles.name(this@SettingsActivity, profileId)
        isClickable = true
        contentDescription = "$name. Open the profile"
        setOnClickListener { startActivity(ProfileActivity.intent(this@SettingsActivity)) }
        val r = row().apply { gravity = Gravity.CENTER_VERTICAL }
        r.addWrapped(AvatarView(this@SettingsActivity, profileId, name, 48))
        r.addWeighted(column().apply {
            add(label(name, 17f, bold = true).apply { tag = "settings-profile-name" })
            add(muted("Picture, name, your name for people, deleting it", 13f), dp(2))
        }, startMargin = dp(14))
        r.addWrapped(label("›", 22f, color = colorOf(R.color.muted)))
        add(r)
    }

    /** This device's name, ringing, and syncing. */
    private fun deviceCards(col: android.widget.LinearLayout) {
        val devices = Devices(this)
        val name = card()
        name.add(sectionTitle("Name"))
        name.add(muted("How your other devices list this one.", 13f), dp(2))
        nameField = EditText(this).apply {
            setText(if (devices.named) devices.name else "")
            hint = devices.name
            tag = "device-name"
            isSingleLine = true
            setOnFocusChangeListener { _, has -> if (!has) saveName() }
        }
        name.add(nameField!!, dp(4))
        col.add(name, dp(8))

        val ring = card()
        ring.add(styledSwitch("Ring on this device").apply {
            isChecked = store.ringHere
            tag = "ring-here"
            setOnCheckedChangeListener { _, on ->
                store.ringHere = on
                render()
            }
        })
        ring.add(muted(if (store.ringHere) "For this profile." else "For this profile. Check-ins don't ring here: they remind quietly and wait " +
            "on the start page, where you can still check in or dismiss them.", 13f), dp(2))
        col.add(ring, dp(12))

        val sync = card()
        sync.add(sectionTitle("Syncing"))
        val root = GistFolder(this).root
        sync.add(muted(root?.let { "Folder: ${it.removePrefix(GistRoot.storage.path + "/")}" }
            ?: "Gist can't reach the ${GistRoot.NAME} folder yet: Connections asks for it.", 13f).apply { tag = "gist-folder" }, dp(6))
        if (EasyConnect.isOn(this)) {
            sync.add(muted(easyStatus ?: "Automatic connections are on.", 13f).apply { tag = "easy-status" }, dp(6))
            sync.add(textButton("Turn off automatic connections") {
                EasyConnect.setOn(this, false)
                easyStatus = null
                render()
            }.apply { tag = "easy-off" }, dp(2))
        } else {
            sync.add(muted("Automatic connections are off.", 13f).apply { tag = "easy-status" }, dp(6))
        }
        if (devices.folder != null) {
            sync.add(textButton("Stop syncing with your devices", colorOf(R.color.bad)) {
                AlertDialog.Builder(this)
                    .setTitle("Stop syncing here?")
                    .setMessage("Everything stays on this device; it stops keeping in step with your others, and they " +
                        "stop listing it.")
                    .setPositiveButton("Stop") { _, _ ->
                        val group = devices.group
                        devices.leave()
                        // After this device's files have left the folder, so the others see it go.
                        group?.let { g -> EasyConnect.unshareAfterSending(applicationContext, EasyConnect.folderId(g)) }
                        render()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }.apply { tag = "devices-leave" }, dp(4))
        }
        col.add(sync, dp(12))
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
                            "Library: ${engine.library.length() / (1024 * 1024)} MB"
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

    companion object {
        /** Where to open: [SECTION_DEVICE] scrolls to This device. */
        const val EXTRA_SECTION = "section"
        const val SECTION_DEVICE = "device"

        fun intent(context: Context, section: String? = null): Intent =
            Intent(context, SettingsActivity::class.java).apply { section?.let { putExtra(EXTRA_SECTION, it) } }
    }
}
