package dev.gist.checkin

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.EditText

/**
 * This device: its name (as your other devices list it), whether it rings, its Gist folder,
 * automatic connections, and stopping syncing with your devices. In the ☰ menu, and linked
 * from the top of Connections until it's set up.
 */
class ThisDeviceActivity : BaseActivity() {
    /** What Gist's Syncthing last said (automatic connections on). */
    private var easyStatus: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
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

    private var nameField: EditText? = null

    private fun saveName() {
        nameField?.let { Devices(this).name = it.text.toString() }
    }

    private fun render() {
        saveName()
        val devices = Devices(this)
        val store = Store(this)
        val col = column()
        col.add(header("This device"))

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
        col.add(name, dp(20))

        val ring = card()
        ring.add(styledSwitch("Ring on this device").apply {
            isChecked = store.ringHere
            tag = "ring-here"
            setOnCheckedChangeListener { _, on ->
                store.ringHere = on
                render()
            }
        })
        if (!store.ringHere) {
            ring.add(muted("Check-ins don't ring here: they remind quietly and wait on the start page, where you can still check in or dismiss them.", 13f), dp(2))
        }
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
        setContentView(screen(col))
    }

    companion object {
        fun intent(context: Context) = Intent(context, ThisDeviceActivity::class.java)
    }
}
