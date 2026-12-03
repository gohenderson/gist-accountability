package dev.gist.checkin

import android.content.Context
import java.io.File

/*
 * Automatic connections on Android: [EasyConnect] (in the core) for a Context's profile, driving
 * Gist's own Syncthing ([SyncthingEngine], kept running by [SyncthingService]), with the
 * profile's Gist folder, devices and connections.
 */

private const val K_ON = "easyConnect"

/** [context]'s profile's automatic connections. */
fun EasyConnect.Companion.of(context: Context): EasyConnect =
    EasyConnect(Db.get(context).core, Profiles.of(context), File(context.applicationContext.filesDir, "handshake"))

/** Whether automatic connections are on (Syncthing runs in the background). */
fun EasyConnect.Companion.isOn(context: Context): Boolean = Db.get(context).state(K_ON) == "1"

fun EasyConnect.Companion.setOn(context: Context, on: Boolean) {
    Db.get(context).setState(K_ON, if (on) "1" else null)
    if (on) SyncthingService.start(context) else SyncthingService.stop(context)
}

/** Whether [folderId] was set up automatically, in [context]'s profile. */
fun EasyConnect.Companion.isAuto(context: Context, folderId: String): Boolean = of(context).isAuto(folderId)

/** How the code shown for [folder] ended, once ([EasyConnect.takeResult]). */
fun EasyConnect.Companion.takeResult(context: Context, folder: String): String? = of(context).takeResult(folder)

/** Where setup folder [id] is: Gist's own files (nothing else needs to reach it). */
fun EasyConnect.Companion.setupDir(context: Context, id: String): File = of(context).setupDir(id)

/** A code [tag] for [folder] stays open until [until], through setup folder [setup] (tests show codes this way). */
fun EasyConnect.Companion.addOffer(context: Context, tag: String, folder: String, until: Long, setup: String, kind: Char, link: String? = null) =
    of(context).addOffer(EasyConnect.Offer(tag, folder, until, setup, kind, link.orEmpty()))

/** The running Syncthing, or null. */
private fun runningEngine(context: Context): SyncthingEngine? = SyncthingEngine.shared(context).takeIf { it.running }

/** Withdraws the code shown for [folderId] at once (in the background). */
fun EasyConnect.Companion.cancelOffer(context: Context, folderId: String) {
    val ec = of(context)
    val setup = ec.withdraw(folderId) ?: return
    Thread { ec.dropSetupAndDevices(runningEngine(context), setup) }.start()
}

private fun startedEngine(context: Context): SyncthingEngine = SyncthingEngine.shared(context).also { it.start() }

/**
 * The code for another of your devices to scan (this one has My devices, ready). Blocks
 * (starts Syncthing).
 */
fun EasyConnect.Companion.offer(context: Context): Pair<EasyConnect.Code, Long> {
    val devices = Devices(context)
    val (invite, until) = devices.invitation() ?: throw IllegalStateException("Set up your devices first")
    val group = devices.group ?: throw IllegalStateException("Set up your devices first")
    val path = GistFolder(context).path(GistFolder.DEVICES) ?: throw IllegalStateException("No Gist folder")
    val engine = startedEngine(context)
    val code = of(context).offerDevices(engine, invite, until, group, path, devicesLabel(Profiles.name(context, Profiles.of(context))),
        ConnectPreview.of(context, 'd'))
    setOn(context, true)
    return code to until
}

/**
 * The code for [person] to scan: makes their folder (People/<person>) and a connection invite,
 * as Invite does, and shares the folder. Blocks (starts Syncthing).
 */
fun EasyConnect.Companion.offerPerson(context: Context, person: String): Pair<EasyConnect.Code, Long> {
    val gf = GistFolder(context)
    val loc = gf.newPerson(person) ?: throw IllegalStateException("No Gist folder")
    val links = Connections(context)
    val link = links.invite(loc)
    val (invite, until) = links.invitation(link) ?: throw IllegalStateException("No invite")
    val engine = startedEngine(context)
    val code = of(context).offerPerson(engine, invite, until, link.id, gf.pathOf(loc), "Gist · ${loc.substringAfterLast('/')}",
        ConnectPreview.of(context, 'c'), links.myName)
    setOn(context, true)
    return code to until
}

/** The scanning side: sets up Syncthing for [code], then waits for the folder ([finishJoins]). Blocks. */
fun EasyConnect.Companion.join(context: Context, code: EasyConnect.Code) {
    val (path, label) = prepareJoin(context, code)
    of(context).join(startedEngine(context), code, path, label)
    setOn(context, true)
}

/**
 * Gist's part of joining with [code]: where the folder goes (My devices, or People/<their name>
 * for a person), and waiting for it. Its path and Syncthing label.
 */
fun EasyConnect.Companion.prepareJoin(context: Context, code: EasyConnect.Code,
                                      open: (String) -> LinkFolder = { LinkFolder.open(context, it) }): Pair<String, String> {
    val gf = GistFolder(context, open)
    val result = if (code.invite.kind == 'd') {
        (gf.path(GistFolder.DEVICES) ?: throw IllegalStateException("No Gist folder")) to devicesLabel(Profiles.name(context, Profiles.of(context)))
    } else {
        val loc = gf.newPerson(code.name ?: "Someone") ?: throw IllegalStateException("No Gist folder")
        gf.pathOf(loc) to "Gist · ${loc.substringAfterLast('/')}"
    }
    gf.waiting = "${code.invite.kind}:${code.invite.code}"
    gf.waitingConfirmed = true // seen and said yes to first ([answer])
    return result
}

/**
 * A code scanned here: join with it as soon as its folder has arrived (My devices, or the
 * person's folder in People). True once joined (or it's no longer waiting).
 */
fun EasyConnect.Companion.finishJoins(context: Context, open: (String) -> LinkFolder = { LinkFolder.open(context, it) }): Boolean {
    val gf = GistFolder(context, open)
    val waiting = gf.waiting ?: return true
    // A manual join is confirmed on the Connections page when its folder arrives.
    if (!gf.waitingConfirmed) return false
    val invite = LinkInvite.parse(waiting.substring(2)) ?: run { gf.waiting = null; return true }
    val joined = runCatching {
        if (invite.kind == 'd') {
            if (Devices(context, open).folder != null) return@runCatching true
            val loc = gf.devices() ?: return@runCatching false
            Devices(context, open).join(loc, invite) == null
        } else {
            val links = Connections(context, open)
            val loc = links.findInvited(gf.people().values, invite) ?: return@runCatching false
            links.join(loc, invite).second == null
        }
    }.getOrDefault(false)
    if (joined) gf.waiting = null
    return joined
}

/**
 * The codes shown in [context]'s profile ([EasyConnect.tickOffers]); one turned down withdraws
 * your devices' invite, or removes the connection waiting for that person.
 */
fun EasyConnect.Companion.tickOffers(context: Context, engine: Syncthing, dirOf: ((String) -> File)? = null) {
    val ec = of(context)
    for (o in ec.tickOffers(engine, dirOf ?: { ec.setupDir(it) })) {
        if (o.kind == 'd') Devices(context).cancelInvitation()
        else if (o.link.isNotEmpty()) Connections(context).remove(o.link)
    }
}

/** The scanning side, first: connects to the device that showed [code] through its setup folder only. Blocks. */
fun EasyConnect.Companion.reach(context: Context, code: EasyConnect.Code) = of(context).reach(startedEngine(context), code)

/** What the device that showed [code] says it is, once it has arrived (after [reach]). */
fun EasyConnect.Companion.preview(context: Context, code: EasyConnect.Code): ConnectPreview? = of(context).preview(code)

/** The scanning side's answer to [code]: yes joins ([join]). Blocks; true if the other device got it. */
fun EasyConnect.Companion.answer(context: Context, code: EasyConnect.Code, yes: Boolean, waitMs: Long = 30_000): Boolean =
    of(context).answer(startedEngine(context), code, yes, waitMs) { join(context, code) }

/** The scanning side gave up before answering. */
fun EasyConnect.Companion.abandon(context: Context, code: EasyConnect.Code) = of(context).abandon(runningEngine(context), code)

/**
 * What the background service does every few seconds, for each profile: accept the devices
 * open codes were shown to, finish a join waiting for its folder, and keep your devices and
 * connections in step.
 */
fun EasyConnect.Companion.tick(context: Context, engine: Syncthing) {
    for (p in Profiles.contexts(context)) {
        tickOffers(p, engine)
        finishJoins(p)
        runCatching { Devices.syncNow(p) }
        runCatching { Connections.syncNow(p) }
    }
}

/**
 * [unshare], once what was just changed in the folder (this device's files, removed) has had
 * time to reach the other devices: Syncthing looks at the folder now, and the folder goes
 * [graceMs] later. In the background.
 */
fun EasyConnect.Companion.unshareAfterSending(context: Context, folderId: String, graceMs: Long = SEND_GRACE_MS) {
    Thread {
        runCatching { if (isOn(context)) SyncthingEngine.shared(context).scan(folderId) }
        runCatching { Thread.sleep(graceMs) }
        unshare(context, folderId)
    }.start()
}

/** Stops sharing [folderId] through Syncthing ([EasyConnect.unshare]). Blocks. */
fun EasyConnect.Companion.unshare(context: Context, folderId: String) {
    val engine = SyncthingEngine.shared(context)
    val on = engine.available && isOn(context) && runCatching { engine.start() }.isSuccess
    of(context).unshare(if (on) engine else null, folderId)
}

/** What the status line says: devices Syncthing is connected to; null when it isn't running. */
fun EasyConnect.Companion.status(context: Context): String? {
    val engine = SyncthingEngine.shared(context)
    if (!engine.running) return null
    return runCatching { status(engine.connected().size) }.getOrNull()
}
