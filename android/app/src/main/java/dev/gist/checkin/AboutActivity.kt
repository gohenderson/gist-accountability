package dev.gist.checkin

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/** What Gist is, its version, privacy, the source code, and a way to donate. */
class AboutActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = column()
        col.add(header("About Gist", "Version ${versionName()}").apply {
            tag = "about-header"
            isClickable = true
            setOnClickListener { tapped() }
        })

        val what = card()
        what.add(label("Alarms that won't stop until you check in.", 18f, bold = true))
        what.add(label(
            "Each check-in goes off when it matters (at a time, at a place, or partway into a run) and " +
                "holds you to it: math, a scan or yes/no questions before it lets you go. It keeps a " +
                "simple log, so you see the gist of how your habits are going.", 15f), dp(6))
        col.add(what, dp(20))

        val privacy = card()
        privacy.add(sectionTitle("Privacy"))
        privacy.add(label(
            "Gist has no servers and no accounts. Your check-ins and answers stay on this phone, and only " +
                "leave it when you export a backup or a CSV, share a folder yourself, or make an automatic connection. " +
                "Automatic connections run Syncthing inside Gist: it sends your shared folders only to the devices you " +
                "connect, encrypted, and sends no usage or crash reports. The buttons below open your browser.", 15f), dp(6))
        col.add(privacy, dp(12))

        val support = card()
        support.add(sectionTitle("Support Gist"))
        support.add(label("Gist is free and open source. If it helps you, consider a donation.", 15f), dp(6))
        support.add(primaryButton("♥ Donate") { open(Links.DONATE) }.apply { tag = "donate" }, dp(12))
        col.add(support, dp(12))

        val code = card()
        code.add(sectionTitle("Source code"))
        code.add(label("Read every line, build it yourself, or report a problem.", 15f), dp(6))
        code.add(outlineButton("Source code on GitHub") { open(Links.REPO) }.apply { tag = "source" }, dp(12))
        code.add(outlineButton("Report a problem") { open(Links.ISSUES) }, dp(8))
        col.add(code, dp(12))

        // The GPL asks interactive programs to show its notice and that there's no warranty.
        val license = card()
        license.add(sectionTitle("License"))
        license.add(label(
            "Gist is free software: you can redistribute it and/or modify it under the terms of the " +
                "GNU General Public License, version 3 or (at your option) any later version. It comes " +
                "with ABSOLUTELY NO WARRANTY.", 15f).apply { tag = "license-notice" }, dp(6))
        license.add(outlineButton("Read the license") { open(Links.LICENSE) }.apply { tag = "license" }, dp(12))
        if (SyncthingEngine.shared(this).available) {
            license.add(muted("Automatic connections use Syncthing (syncthing.net), © the Syncthing contributors, under the " +
                "Mozilla Public License 2.0, unchanged. Its source and license:", 13f).apply { tag = "syncthing-notice" }, dp(14))
            license.add(outlineButton("Syncthing on GitHub") { open(Links.SYNCTHING) }.apply { tag = "syncthing-source" }, dp(8))
        }
        col.add(license, dp(12))

        setContentView(screen(col))
    }

    private var taps = 0
    private var shown: Toast? = null

    /** Seven taps on the header turn developer mode on (Diagnostics in the menu). */
    private fun tapped() {
        if (DeveloperMode.isOn(this)) return say("Developer mode is already on: Diagnostics is in the menu.")
        taps++
        val left = DeveloperMode.TAPS - taps
        when {
            left <= 0 -> {
                DeveloperMode.setOn(this, true)
                taps = 0
                say("Developer mode is on: Diagnostics is in the menu.")
            }
            left <= 3 -> say("$left more ${if (left == 1) "tap" else "taps"} for developer mode")
        }
    }

    private fun say(text: String) {
        shown?.cancel()
        shown = Toast.makeText(this, text, Toast.LENGTH_SHORT).also { it.show() }
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "dev"
    } catch (e: Exception) {
        "dev"
    }

    private fun open(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No browser found. The page is $url", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, AboutActivity::class.java)
    }
}
