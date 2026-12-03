package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Automatic connections ("Easy Connect"): your devices, and the people you share with, connected
 * with nothing to set up but a QR code. Gist runs Syncthing itself ([Syncthing]) and has it
 * share My devices between your devices, and a connection's folder (People/Jess) between you
 * and that person. The same steps, names and files as the iPhone's GistCore EasyConnect, so the
 * two connect to each other.
 *
 * - **Show the code** ([offerDevices], [offerPerson]): the folder is shared in Syncthing (with
 *   nobody yet) with a small setup folder holding what you're connecting to
 *   ([Handshake.OFFER]: your name, device and a few check-ins). The QR code ([Code]) holds the
 *   invite, this device's Syncthing ID, the folder's Syncthing id, and for a person, your name.
 * - **Scan it** (the other device): Gist names its Syncthing after the invite ([tag]) and adds
 *   the first device with the setup folder only ([reach]). The first device lets it in, going
 *   by the tag, which only the code reveals ([tickOffers]). Once the scanning side has seen the
 *   preview and said yes ([answer]), the first device shares the real folder (for a person:
 *   People/<their name>), and the scanning side joins with the invite once it arrives. Said
 *   no, the first device withdraws the code at once, and both drop the setup folder.
 * - A person never gets My devices. Gist's own join proof and encryption still apply on top: a
 *   device is let in only once it proves it had the invite.
 *
 * One per profile (its open codes, which folders are automatic, how codes ended), driving the
 * app's one [Syncthing]. Setup folders are under [setupRoot] (Gist's own files). Calls that
 * take a [Syncthing] block: call them off the main thread.
 */
class EasyConnect(db: GistDb, profile: String, val setupRoot: File, private val clock: Clock = Clock.SYSTEM) {
    private val prefs = db.prefs(profile, PREFS)

    /**
     * What the QR code holds: "GISTEC1:<invite code>:<Syncthing device ID>:<folder id>", and for a
     * person ([LinkInvite.kind] 'c') ":<your name>" (base64url), to name their folder for you.
     */
    data class Code(val invite: LinkInvite, val deviceId: String, val folderId: String, val name: String? = null) {
        /** The QR code's text; an empty name is none. */
        val qr: String get() = GoCore.pick(GoCore.CODES, { "easyCodeQr $folderId" }, ::qrKotlin, secret = true) { it.easyCodeQr(this) }

        private fun qrKotlin() = "$PREFIX${invite.code.replace("-", "")}:${deviceId.replace("-", "")}:$folderId" +
            (name?.takeIf { it.isNotEmpty() }?.let { ":" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray()) } ?: "")

        companion object {
            const val PREFIX = "GISTEC1:"
            private val FOLDER = Regex("[A-Za-z0-9-]{1,64}")

            /** A scanned code (for your devices or a person; the prefix in any case), or null if it isn't one. */
            fun parse(text: String): Code? =
                GoCore.pick(GoCore.CODES, { "parseEasyCode" }, { parseKotlin(text) }, secret = true) { it.parseEasyCode(text) }

            private fun parseKotlin(text: String): Code? {
                val t = text.trim()
                if (t.take(PREFIX.length).map { if (it in 'a'..'z') it.uppercaseChar() else it }.joinToString("") != PREFIX) return null
                val parts = t.substring(PREFIX.length).split(':')
                if (parts.size !in 3..4) return null
                val invite = LinkInvite.parse(parts[0]) ?: return null
                val id = deviceId(parts[1]) ?: return null
                val folder = parts[2].takeIf { FOLDER.matches(it) } ?: return null
                val name = parts.getOrNull(3)?.let {
                    runCatching { String(java.util.Base64.getUrlDecoder().decode(it)) }.getOrNull()?.trim()?.take(64) ?: return null
                }
                return Code(invite, id, folder, name?.ifEmpty { null })
            }

            /**
             * A Syncthing device ID in its usual form (8 groups of 7), from any spacing or case (only
             * ASCII letters and digits count); null if it isn't one.
             */
            fun deviceId(raw: String): String? =
                GoCore.pick(GoCore.CODES, { "deviceId" }, { deviceIdKotlin(raw) }) { it.deviceId(raw) }

            private fun deviceIdKotlin(raw: String): String? {
                val s = raw.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.uppercase()
                if (s.length != 56 || s.any { it !in 'A'..'Z' && it !in '2'..'7' }) return null
                return s.chunked(7).joinToString("-")
            }
        }
    }

    /**
     * A code shown and still open, until [until] (ms), talking through setup folder [setup].
     * [kind] 'd' your devices, 'c' connection [link].
     */
    data class Offer(val tag: String, val folder: String, val until: Long, val setup: String, val kind: Char, val link: String = "") {
        fun json(): JSONObject = JSONObject().put("tag", tag).put("folder", folder).put("until", until).put("setup", setup)
            .put("kind", kind.toString()).put("link", link)

        companion object {
            fun of(o: JSONObject) = Offer(o.optString("tag"), o.optString("folder"), o.optLong("until"), o.optString("setup"),
                o.optString("kind").firstOrNull() ?: 'd', o.optString("link"))
        }
    }

    // ---------------------------------------------------------------- bookkeeping

    private fun list(key: String): List<JSONObject> {
        val all = runCatching { JSONArray(prefs.getString(key, null) ?: "[]") }.getOrDefault(JSONArray())
        return (0 until all.length()).map { all.getJSONObject(it) }
    }

    private fun setList(key: String, list: List<JSONObject>) {
        prefs.edit().putString(key, JSONArray(list).toString()).commit()
    }

    /** The codes shown and still open (the rest are dropped). */
    fun openOffers(now: Long = clock.now()): List<Offer> {
        val all = list(K_OFFERS)
        val open = all.filter { it.optLong("until") > now }
        if (open.size != all.size) setList(K_OFFERS, open)
        return open.map { Offer.of(it) }
    }

    /** Code [o] is open (replacing one shown before for its folder). */
    fun addOffer(o: Offer) {
        setList(K_OFFERS, openOffers().filter { it.folder != o.folder }.map { it.json() } + o.json())
    }

    fun dropOffer(folder: String) {
        setList(K_OFFERS, openOffers().filter { it.folder != folder }.map { it.json() })
    }

    /** The Syncthing folders set up automatically (My devices' and connections'), so the Connections page can say so. */
    fun isAuto(folderId: String): Boolean = prefs.getStringSet(K_AUTO, emptySet())!!.contains(folderId)

    fun markAuto(folderId: String, on: Boolean) {
        val set = prefs.getStringSet(K_AUTO, emptySet())!!.toMutableSet()
        if (if (on) set.add(folderId) else set.remove(folderId)) prefs.edit().putStringSet(K_AUTO, set).commit()
    }

    /** How the code shown for [folder] ended: "yes" or "no" (kept ten minutes, for the page that showed it). */
    fun addResult(folder: String, answer: String) {
        val now = clock.now()
        val kept = list(K_RESULTS).filter { now - it.optLong("at") < RESULT_MS }
        setList(K_RESULTS, kept + JSONObject().put("folder", folder).put("answer", answer).put("at", now))
    }

    /**
     * How the code shown for [folder] ended, once: "yes" (they connected), "no" (they said it
     * wasn't what they meant: the code is withdrawn), or null (not yet).
     */
    fun takeResult(folder: String): String? {
        val all = list(K_RESULTS)
        val hit = all.firstOrNull { it.optString("folder") == folder } ?: return null
        setList(K_RESULTS, all - hit)
        return hit.optString("answer")
    }

    /** Where setup folder [id] is. */
    fun setupDir(id: String) = File(setupRoot, id)

    // ---------------------------------------------------------------- showing a code

    /** Drops setup folder [id] from [engine] (if it's running) and its files. */
    fun dropSetup(engine: Syncthing?, id: String, dir: File = setupDir(id)) {
        if (engine != null) runCatching { engine.removeFolder(id) }
        dir.deleteRecursively()
    }

    /**
     * The code for another of your devices to scan: shares My devices ([group], at [path]) and
     * a setup folder with [preview] in [engine], and remembers the invite's tag to let it in.
     */
    fun offerDevices(engine: Syncthing, invite: LinkInvite, until: Long, group: String, path: String, label: String,
                     preview: ConnectPreview): Code {
        val folder = folderId(group)
        offerFolder(engine, folder, label, path)
        val tag = tag(invite.token)
        makeSetup(engine, setupDir(setupId(tag)), setupId(tag), preview)
        addOffer(Offer(tag, folder, until, setupId(tag), 'd'))
        markAuto(folder, true)
        return Code(invite, engine.deviceId(), folder)
    }

    /** The code for a person to scan: shares connection [linkId]'s folder ([path]) and a setup folder with [preview]. */
    fun offerPerson(engine: Syncthing, invite: LinkInvite, until: Long, linkId: String, path: String, label: String,
                    preview: ConnectPreview, myName: String?): Code {
        val folder = linkFolderId(linkId)
        offerFolder(engine, folder, label, path)
        val tag = tag(invite.token)
        makeSetup(engine, setupDir(setupId(tag)), setupId(tag), preview)
        addOffer(Offer(tag, folder, until, setupId(tag), 'c', linkId))
        markAuto(folder, true)
        return Code(invite, engine.deviceId(), folder, myName?.trim()?.ifEmpty { null })
    }

    /**
     * Withdraws the code shown for [folderId] at once: nobody can join with it any more. Its
     * setup folder goes, with the devices that only shared that ([engine] null: Syncthing isn't
     * running, so just the files).
     */
    fun cancelOffer(engine: Syncthing?, folderId: String) {
        withdraw(folderId)?.let { dropSetupAndDevices(engine, it) }
    }

    /** The first, quick part of [cancelOffer]: the code for [folderId] is no longer open. Its setup folder's id, if it had one. */
    fun withdraw(folderId: String): String? {
        val setup = openOffers().firstOrNull { it.folder == folderId }?.setup.orEmpty()
        dropOffer(folderId)
        return setup.ifEmpty { null }
    }

    /** The rest of [cancelOffer]: setup folder [setup] goes, with the devices that only shared that. */
    fun dropSetupAndDevices(engine: Syncthing?, setup: String) {
        val theirs = engine?.let { runCatching { it.folderDevices()[setup] }.getOrNull() }.orEmpty()
        dropSetup(engine, setup)
        if (engine != null) theirs.forEach { dropDeviceIfUnused(engine, it) }
    }

    /**
     * The codes shown here: lets in the device that scanned each (going by its tag) to the setup
     * folder only, then acts on its answer: yes, the real folder is shared with it; no, the code
     * is withdrawn (a person's folder unshared). Either way the setup folder goes. The codes
     * turned down, for the app to withdraw the invite (your devices') or remove the connection.
     */
    fun tickOffers(engine: Syncthing, dirOf: (String) -> File = { setupDir(it) }): List<Offer> =
        openOffers().mapNotNull { o -> runCatching { tickOffer(engine, o, dirOf(o.setup)) }.getOrNull() }

    private fun tickOffer(engine: Syncthing, o: Offer, dir: File): Offer? {
        if (o.setup.isEmpty()) {
            acceptPending(engine, o.tag, o.folder)
            return null
        }
        acceptPending(engine, o.tag, o.setup)
        val members = engine.folderDevices()[o.setup].orEmpty().toSet()
        for (f in dir.listFiles().orEmpty().filter { it.name.startsWith("answer-") && it.name.endsWith(".json") }) {
            val a = runCatching { JSONObject(f.readText()) }.getOrNull() ?: continue
            val device = a.optString("device")
            if (device !in members || f.name != Handshake.answerFile(device)) continue
            val yes = a.optString("answer") == "yes"
            if (yes) {
                engine.shareFolder(o.folder, "", "", listOf(device))
            } else if (o.kind == 'c' && o.link.isNotEmpty()) {
                runCatching { engine.removeFolder(o.folder) }
                markAuto(o.folder, false)
            }
            addResult(o.folder, if (yes) "yes" else "no")
            dropOffer(o.folder)
            dropSetup(engine, o.setup, dir)
            if (!yes) dropDeviceIfUnused(engine, device)
            return if (yes) null else o
        }
        return null
    }

    // ---------------------------------------------------------------- scanning a code

    /** The scanning side, first: connects to the device that showed [code] through its setup folder only. */
    fun reach(engine: Syncthing, code: Code, addresses: List<String> = listOf("dynamic")) =
        reach(engine, code, setupDir(setupId(tag(code.invite.token))), addresses)

    /** What the device that showed [code] says it is, once it has arrived (after [reach]). */
    fun preview(code: Code): ConnectPreview? = previewIn(setupDir(setupId(tag(code.invite.token))))

    /** The scanning side's answer to [code] (see the companion's [answer]). */
    fun answer(engine: Syncthing, code: Code, yes: Boolean, waitMs: Long = 30_000, onYes: () -> Unit): Boolean =
        answer(engine, code, setupDir(setupId(tag(code.invite.token))), yes, waitMs, onYes)

    /** Joins with [code]: its folder at [path], shared with the device that showed it. */
    fun join(engine: Syncthing, code: Code, path: String, label: String) {
        joinFolder(engine, code.deviceId, code.folderId, label, path, tag(code.invite.token))
        markAuto(code.folderId, true)
    }

    /** The scanning side gave up before answering (cancelled, or the other device never came). [engine] null: not running. */
    fun abandon(engine: Syncthing?, code: Code) {
        dropSetup(engine, setupId(tag(code.invite.token)))
        if (engine != null) dropDeviceIfUnused(engine, code.deviceId)
    }

    /**
     * Stops sharing [folderId] through Syncthing (a connection removed, this device leaving your
     * devices), and forgets devices it no longer shares anything with. Its files stay. [engine]
     * null: Syncthing isn't on, so it's only no longer automatic.
     */
    fun unshare(engine: Syncthing?, folderId: String) {
        markAuto(folderId, false)
        if (engine == null) return
        runCatching {
            val before = engine.folderDevices()
            val theirs = before[folderId] ?: return
            engine.removeFolder(folderId)
            val still = before.filterKeys { it != folderId }.values.flatten().toSet()
            val me = engine.deviceId()
            theirs.filter { it != me && it !in still }.forEach { engine.removeDevice(it) }
        }
    }

    companion object {
        const val PREFS = "gist-easy"
        private const val K_OFFERS = "offers"
        private const val K_AUTO = "auto"
        private const val K_RESULTS = "results"
        private const val RESULT_MS = 10 * 60_000L

        /** How long a change gets to reach connected devices before its folder is unshared. */
        const val SEND_GRACE_MS = 20_000L

        /** The name a device scanning the invite with [token] gives its Syncthing, so the device that showed it can tell it apart. */
        fun tag(token: ByteArray): String = GoCore.pick(GoCore.CODES, { "easyTag" }, { tagKotlin(token) }) { it.easyTag(token) }

        private fun tagKotlin(token: ByteArray): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(token, "HmacSHA256"))
            return "gist-ec-" + LinkInvites.base32(mac.doFinal("gist-easy-connect".toByteArray())).take(12).lowercase()
        }

        /** The Syncthing folder id for My devices of group [groupId]. */
        fun folderId(groupId: String): String = GoCore.pick(GoCore.CODES, { "devicesFolderId $groupId" },
            { "gist-devices-${idPart(groupId)}" }) { it.devicesFolderId(groupId) }

        /** The Syncthing folder id for connection [linkId]'s folder. */
        fun linkFolderId(linkId: String): String = GoCore.pick(GoCore.CODES, { "linkFolderId $linkId" },
            { "gist-link-${idPart(linkId)}" }) { it.linkFolderId(linkId) }

        /** [id]'s ASCII letters and digits, at most 40. */
        private fun idPart(id: String) = id.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.take(40)

        /** The setup folder's Syncthing id for the code going by [tag]. */
        fun setupId(tag: String): String =
            GoCore.pick(GoCore.CODES, { "setupId $tag" }, { "gist-hs-" + tag.removePrefix("gist-ec-") }) { it.setupId(tag) }

        /** The label Syncthing shows for My devices of profile [profileName]. */
        fun devicesLabel(profileName: String): String = GoCore.pick(GoCore.CODES, { "devicesLabel" },
            { "Gist · My devices ($profileName)" }) { it.devicesLabel(profileName) }

        /** What the status line says, connected to [n] other devices. */
        fun status(n: Int): String =
            if (n == 0) "Automatic connections are on: not connected to another device right now"
            else "Automatic connections are on: connected to $n other device${if (n == 1) "" else "s"}"

        /** Shares folder [folderId] at [path] in [engine] (with nobody yet), for a code to be shown. */
        fun offerFolder(engine: Syncthing, folderId: String, label: String, path: String) {
            File(path).mkdirs()
            engine.shareFolder(folderId, label, path)
        }

        /** Makes setup folder [id] at [dir] with [preview] in it, in [engine], shared with nobody yet. */
        fun makeSetup(engine: Syncthing, dir: File, id: String, preview: ConnectPreview) {
            dir.deleteRecursively()
            dir.mkdirs()
            File(dir, Handshake.OFFER).writeText(preview.encode())
            engine.shareFolder(id, "Gist · setting up", dir.path)
        }

        /**
         * Lets in the device that scanned the code going by [tag], and shares [folderId] with it:
         *
         * - a device this one doesn't know yet asks to connect under the tag (its Syncthing's name);
         * - a device it already knows (connected for another profile, or another connection)
         *   doesn't ask to connect again: it offers [folderId] itself (the setup folder, whose id
         *   comes from the code too, so only a device that scanned it can offer it).
         *
         * Anyone else is left waiting. The ids accepted.
         */
        fun acceptPending(engine: Syncthing, tag: String, folderId: String): List<String> {
            val sharing = engine.folderDevices()[folderId]?.toSet() ?: return emptyList()
            val newIds = engine.pendingDevices().filterValues { it == tag }.keys.toList()
            newIds.forEach { engine.addDevice(it, tag) }
            val known = engine.devices().keys
            val offering = engine.pendingFolders()[folderId].orEmpty().filter { it in known && it !in newIds && it !in sharing }
            val ids = newIds + offering
            if (ids.isNotEmpty()) engine.shareFolder(folderId, "", "", ids)
            return ids
        }

        /** The scanning side: names this Syncthing [tag], adds [peerId] (at [addresses]) and folder [folderId] at [path], shared with it. */
        fun joinFolder(
            engine: Syncthing, peerId: String, folderId: String, label: String, path: String, tag: String,
            addresses: List<String> = listOf("dynamic"),
        ) {
            File(path).mkdirs()
            engine.setName(tag)
            engine.addDevice(peerId, "Gist", addresses)
            engine.shareFolder(folderId, label, path, listOf(peerId))
        }

        /** Connects to the device that showed [code] through its setup folder (at [dir]) only. */
        fun reach(engine: Syncthing, code: Code, dir: File, addresses: List<String> = listOf("dynamic")) {
            val tag = tag(code.invite.token)
            dir.deleteRecursively()
            dir.mkdirs()
            engine.setName(tag)
            engine.addDevice(code.deviceId, "Gist", addresses)
            engine.shareFolder(setupId(tag), "Gist · setting up", dir.path, listOf(code.deviceId))
        }

        /** The preview in setup folder [dir], once it has arrived. */
        fun previewIn(dir: File): ConnectPreview? =
            runCatching { File(dir, Handshake.OFFER).readText() }.getOrNull()?.let { ConnectPreview.decode(it.trim()) }

        /**
         * The scanning side's answer to [code], through setup folder [dir]: yes runs [onYes] (the
         * join); no leaves it. Either way it waits up to [waitMs] for the device that showed it to
         * hear (it withdraws the code on a no), then the setup folder goes. True if it heard.
         */
        fun answer(engine: Syncthing, code: Code, dir: File, yes: Boolean, waitMs: Long, onYes: () -> Unit): Boolean {
            val id = setupId(tag(code.invite.token))
            val me = engine.deviceId()
            File(dir, Handshake.answerFile(me))
                .writeText(JSONObject().put("device", me).put("answer", if (yes) "yes" else "no").toString())
            runCatching { engine.scan(id) }
            if (yes) onYes()
            val until = System.currentTimeMillis() + waitMs
            var heard = false
            Thread.sleep(minOf(1_500L, waitMs))
            while (System.currentTimeMillis() < until) {
                heard = runCatching { code.deviceId in engine.connected() && engine.completion(id, code.deviceId) >= 100.0 }.getOrDefault(false)
                if (heard) break
                Thread.sleep(1_000)
            }
            runCatching { engine.removeFolder(id) }
            dir.deleteRecursively()
            if (!yes) dropDeviceIfUnused(engine, code.deviceId)
            return heard
        }

        /** Forgets device [id] in [engine] if it shares no folder now. */
        fun dropDeviceIfUnused(engine: Syncthing, id: String) {
            runCatching { if (engine.folderDevices().values.none { id in it }) engine.removeDevice(id) }
        }
    }
}
