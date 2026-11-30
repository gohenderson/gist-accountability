import Foundation
import GistCore
import Observation
import SwiftUI

/// A check-in to run full screen: one that's waiting (rang), a test ring, or "Do it now".
struct RunRequest: Identifiable, Equatable {
    let pending: Pending
    let early: Bool
    var id: String { pending.id + (early ? "|early" : "") }
}

/// Everything one profile shows and changes, kept in Gist's database (gist.db: [GistStore] for
/// check-ins, results and what's waiting; [DBDefaults] for view settings), as on Android.
/// [ProfileSession] keeps one per profile: the pages show the current one's, and every
/// profile's alarms ring.
@MainActor
@Observable
final class AppModel {
    /// The one the pages show (the current profile's).
    static var shared: AppModel { ProfileSession.shared.model }

    let profile: String

    private(set) var data: GistData
    /// Rings that went off and aren't done yet, oldest first.
    private(set) var waiting: [Pending] = []
    private(set) var practice: [PracticeRing] = []
    /// Recent place crossings: where you were, for places' rings.
    private(set) var places = PlaceLog()
    /// What's showing full screen.
    var running: RunRequest?
    /// A task that was just done (its steps, Do it now, or dismissing a soft one): its "Task
    /// done" sheet offers a follow-up, every time.
    var justDone: Checkin?
    /// A check-in that just rang from a one-off time ("Ring in…"): its sheet offers to ring
    /// again in a while.
    var ringAgain: Checkin?
    /// A check-in's page to open on the start page's stack (a new follow-up).
    var openEdit: String?
    /// Comments to open on the start page's stack (a comment's notification was tapped).
    var openComments: String?
    /// Bumped when comments change (here or by a sync): views showing them read them again.
    private(set) var commentsRevision = 0
    var alarmsAllowed = false
    var alarmsAsked = false
    /// A short message to show (e.g. after an import).
    var notice: String?
    /// A screen to open at launch (debug builds, for screenshots): "edit:<id>", "history:<id>",
    /// "settings" or "run:<id>".
    var debugRoute: String?

    /// The start page's tab.
    private(set) var tab: StartTab
    /// Each tab's view: grouped by category, and its sort (the Check-ins tab keeps the
    /// original keys).
    private(set) var groupedTabs: Set<StartTab>
    private(set) var sorts: [StartTab: String]
    /// The one card open on the start page (the rest are folded to a line); none to start.
    private(set) var expandedCheckin: String?
    /// Folded groups, by key (tab-prefixed for Tasks and Backlog: see groupKey).
    private(set) var foldedGroups: Set<String>
    private(set) var groupOrder: [String]

    private let defaults: DBDefaults
    private let store: GistStore
    let calendar = Calendar.current

    /// Syncing: your Gist folder, connections with other people, and your devices.
    let sync: SyncParts
    /// Bumped after each sync that changed something (views showing what's shared re-read it).
    private(set) var syncRevision = 0
    /// Ring on this device: off, check-ins don't ring here (another of your devices rings);
    /// what's waiting still shows, and answering it here counts everywhere.
    private(set) var ringHere: Bool

    static let themeSystem = 0
    static let themeLight = 1
    static let themeDark = 2
    /// Appearance: themeSystem, themeLight or themeDark (the same numbers as Android's, and
    /// kept in step on your devices).
    private(set) var theme: Int

    var colorScheme: ColorScheme? {
        switch theme {
        case Self.themeLight: return .light
        case Self.themeDark: return .dark
        default: return nil
        }
    }

    func setTheme(_ t: Int) {
        guard t != theme else { return }
        theme = t
        defaults.set(t, forKey: "theme")
        sync.settings.changed("theme", tracking: data.tracking)
        syncSoon()
    }

    func setRingHere(_ on: Bool) {
        ringHere = on
        defaults.set(on, forKey: "ringHere")
        rescheduleSoon()
    }
    private var syncing = false
    private var syncTask: Task<Void, Never>?

    init(profile: String = GistDB.defaultProfile) {
        self.profile = profile
        let defaults = DBDefaults(AppDB.shared, profile: profile)
        self.defaults = defaults
        store = GistStore(db: AppDB.shared, profile: profile)
        sync = SyncParts(profile: profile, defaults: defaults)
        data = store.load()
        tab = defaults.string(forKey: "startTab").flatMap { StartTab(rawValue: $0) } ?? .first
        groupedTabs = Set(StartTab.allCases.filter {
            defaults.string(forKey: AppModel.tabKey("view", $0)) == Grouping.byCategoryView
        })
        sorts = Dictionary(uniqueKeysWithValues: StartTab.allCases.map { t in
            (t, defaults.string(forKey: AppModel.tabKey("sort", t)).flatMap { Grouping.sorts.contains($0) ? $0 : nil }
                ?? Grouping.sortCustom)
        })
        expandedCheckin = defaults.string(forKey: "expandedCheckin")
        foldedGroups = Set(defaults.stringArray(forKey: "foldedGroups") ?? [])
        groupOrder = defaults.stringArray(forKey: "groupOrder") ?? []
        waiting = store.pending()
        practice = defaults.decode([PracticeRing].self, forKey: "practice") ?? []
        places = defaults.decode(PlaceLog.self, forKey: "places") ?? PlaceLog()
        alarmsAllowed = AlarmService.authorized
        alarmsAsked = !AlarmService.notDetermined
        ringHere = defaults.bool(forKey: "ringHere") ?? true
        theme = defaults.int(forKey: "theme") ?? AppModel.themeSystem
        data.tracking = sync.devices.folder != nil
        sync.settings.onTake = { [weak self] in self?.reloadViewSettings() }
        sync.comments.onNew = { [weak self] news in
            guard let self else { return }
            self.commentsRevision += 1
            let titles = Dictionary(news.map { ($0.thread, self.commentTitle($0.thread)) }, uniquingKeysWith: { a, _ in a })
            let profileName = Profiles.all(AppDB.shared).count > 1 ? Profiles.name(AppDB.shared, self.profile) : nil
            Task { await CommentNotifier.show(news, titles: titles, profile: self.profile, profileName: profileName) }
        }
    }

    /// Each tab's view and sort, group order and folded groups, as saved (one may have come
    /// from another of your devices).
    private func reloadViewSettings() {
        theme = defaults.int(forKey: "theme") ?? Self.themeSystem
        groupedTabs = Set(StartTab.allCases.filter { defaults.string(forKey: Self.tabKey("view", $0)) == Grouping.byCategoryView })
        sorts = Dictionary(uniqueKeysWithValues: StartTab.allCases.map { t in
            (t, defaults.string(forKey: Self.tabKey("sort", t)).flatMap { Grouping.sorts.contains($0) ? $0 : nil } ?? Grouping.sortCustom)
        })
        foldedGroups = Set(defaults.stringArray(forKey: "foldedGroups") ?? [])
        groupOrder = defaults.stringArray(forKey: "groupOrder") ?? []
    }

    // MARK: - Syncing

    /// Syncs soon (after a change: a few changes in a row go together).
    func syncSoon(after seconds: Double = 2) {
        guard sync.devices.folder != nil || !sync.connections.here.isEmpty else { return }
        syncTask?.cancel()
        syncTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            guard !Task.isCancelled else { return }
            self?.syncNow()
        }
    }

    /// Reads and publishes your connections and devices now; takes in what changed.
    func syncNow() {
        guard !syncing else { return }
        syncing = true
        defer { syncing = false }
        var d = data
        let before = d
        let shared = sync.connections.sync(&d)
        let group = sync.devices.groupId
        var result = DevicesSyncResult()
        if sync.devices.folder != nil, let r = try? sync.devices.sync(&d) { result = r }
        if d != before {
            data = d
            save()
            rescheduleSoon()
        }
        // Answered on another device: stop waiting (and ringing) for it here.
        if !result.closed.isEmpty {
            let closed = Set(result.closed.map { "\($0.checkinId)|\($0.day)|\($0.time)" })
            func isClosed(_ p: Pending) -> Bool { !p.practice && closed.contains("\(p.checkinId)|\(p.day)|\(p.time)") }
            waiting.removeAll(where: isClosed)
            if let r = running, isClosed(r.pending) { running = nil }
            save()
            Task { await ProfileSession.shared.clearQuiet() }
        }
        // My devices started over on another device: this one left; its automatic folder goes too.
        if result.left, let group { unshareLater(EasyIds.folderId(group)) }
        if shared || result.changed || d != before { syncRevision += 1 }
    }

    /// Stops sharing an automatic folder once this device's last changes have gone out.
    private func unshareLater(_ folder: String) {
        guard sync.easy.isAuto(folder) else { return }
        let easy = sync.easy
        Task { await easy.unshareAfterSending(AutoConnections.shared.api, folder) }
    }

    /// Starts keeping your devices in step in [folder] (this device makes the key).
    func setUpDevices(_ folder: String) throws {
        try sync.devices.setUp(folder: folder, data: &data)
        save()
        syncNow()
    }

    /// Joins your devices in [folder] with [invite].
    func joinDevices(_ folder: String, _ invite: LinkInvite) throws {
        try sync.devices.join(folder: folder, invite: invite, data: &data)
        save()
        syncNow()
    }

    func leaveDevices() {
        let folder = sync.devices.groupId.map { EasyIds.folderId($0) }
        sync.devices.leave(data: &data)
        save()
        syncRevision += 1
        // After this device's files have left the folder, so the others see it go.
        if let folder { unshareLater(folder) }
    }

    /// Starts My devices over in [folder] (it was set up before, without this device): see
    /// [Devices.startOver].
    func startDevicesOver(_ folder: String) throws {
        try sync.devices.startOver(folder: folder, data: &data)
        save()
        syncNow()
    }

    /// An automatic code scanned here, said yes to: joins as soon as its folder has arrived (My
    /// devices, or the person's folder in People). True once joined.
    @discardableResult
    func finishAutoJoin() -> Bool {
        let gf = sync.gistFolder
        guard let w = gf.waiting, gf.waitingConfirmed else { return false }
        guard let inv = LinkInvite.parse(String(w.dropFirst(2))) else { gf.waiting = nil; return true }
        var joined = false
        if inv.kind == "d" {
            if sync.devices.folder != nil {
                joined = true
            } else if let loc = gf.devices(), let f = try? FolderAccess.folder(loc), Devices.groupOf(f) != nil,
                      (try? joinDevices(loc, inv)) != nil {
                joined = true
                notice = "Joined your devices. They're kept in step from now on."
            }
        } else if let loc = sync.connections.findInvited(Array(gf.people().values), inv),
                  let l = try? joinConnection(loc, inv) {
            joined = true
            notice = "Connected with \(l.peerName.isEmpty ? "them" : l.peerName)."
        }
        if joined {
            gf.waiting = nil
            syncRevision += 1
        }
        return joined
    }

    /// Codes shown here that someone turned down ("Not this one", in their folder): withdrawn.
    /// Who each was for (a person's folder name, or "your device"). Every sync does this too.
    @discardableResult
    func withdrawDeclined() -> [String] {
        var out = sync.connections.withdrawDeclined(&data)
        if sync.devices.withdrawDeclined() { out.append("your device") }
        if !out.isEmpty {
            save()
            syncRevision += 1
        }
        return out
    }

    /// Withdraws [l]'s code: the connection waiting for them goes, and nobody can join with it.
    func cancelPerson(_ l: Connection) {
        sync.connections.cancel(l, data: &data)
        save()
        syncRevision += 1
    }

    /// Joins the connection in [folder] with [invite] (after you said yes to its preview).
    @discardableResult
    func joinConnection(_ folder: String, _ invite: LinkInvite) throws -> Connection {
        let l = try sync.connections.join(folder: folder, invite: invite)
        syncNow()
        syncRevision += 1
        return l
    }

    /// What this side says about itself when showing a code ([kind] "d": your devices, with a
    /// few check-ins and tasks; "c": a person, just names). As on Android.
    func connectPreview(_ kind: Character) -> ConnectPreview {
        let me = linkName.trimmingCharacters(in: .whitespaces)
        let deviceName = sync.devices.name.trimmingCharacters(in: .whitespaces)
        let device = deviceName.isEmpty ? UIDevice.current.name : deviceName
        guard kind == "d" else { return ConnectPreview(name: me.isEmpty ? nil : me, device: device) }
        let all = data.checkins
        let shown = (all.filter { $0.enabled } + all.filter { !$0.enabled }).prefix(ConnectPreview.sampleSize).map { c -> String in
            let n = c.name.trimmingCharacters(in: .whitespaces)
            return n.count > ConnectPreview.nameMax ? String(n.prefix(ConnectPreview.nameMax - 1)) + "…" : n
        }
        return ConnectPreview(name: me.isEmpty ? nil : me, device: device, sample: Array(shown), count: all.count)
    }

    /// Your name, as your connections see it (the same on your devices).
    var linkName: String {
        get { sync.connections.myName }
        set {
            sync.connections.myName = newValue
            defaults.set(newValue.trimmingCharacters(in: .whitespaces), forKey: "linkName")
            sync.settings.changed("linkName", tracking: data.tracking)
            syncRevision += 1
            syncSoon()
        }
    }

    /// This device's name, as your other devices list it ("" for the phone's own name).
    func setDeviceName(_ name: String) {
        sync.devices.name = name
        syncRevision += 1
        syncSoon()
    }

    /// Forgets connection [id] (on its home) and stops sharing with it.
    func removeConnection(_ id: String) {
        sync.connections.remove(id, data: &data)
        save()
        syncNow()
        let folder = EasyIds.linkFolderId(id)
        if sync.easy.isAuto(folder) {
            let easy = sync.easy
            Task { await easy.unshare(AutoConnections.shared.api, folder) }
        }
    }

    /// Adds [item] that [l] shares to your list.
    @discardableResult
    func addShared(_ l: Connection, _ item: Checkin) -> Checkin? {
        let c = sync.connections.addToMyList(l, item, data: &data)
        save()
        rescheduleSoon()
        return c
    }

    // MARK: - Reading

    var checkins: [Checkin] { data.checkins }

    func checkin(_ id: String) -> Checkin? { data.checkin(id) }

    /// The on-track score of the last 7 days (nil: off, not strict, or nothing logged).
    func score(_ c: Checkin) -> Double? {
        guard c.enabled else { return nil }
        return Score.of(c, data.allResults(c.id), days: Days.lastN(Score.days, calendar: calendar))
    }

    func statsLine(_ c: Checkin) -> String {
        Stats.line(c, data.allResults(c.id), days: Days.lastN(7, calendar: calendar))
    }

    /// The next ring that isn't done or skipped.
    func next(_ c: Checkin) -> Occurrence? {
        guard c.enabled else { return nil }
        return Scheduler.next(c, calendar: calendar) { data.isClosed(day: $0.day, checkinId: c.id, time: $0.timeKey) }
    }

    /// The soonest upcoming ring if it was skipped (so it can be undone).
    func skippedNext(_ c: Checkin) -> Occurrence? {
        guard c.enabled, let first = Scheduler.occurrences(c, calendar: calendar, count: 1).first,
              data.result(day: first.day, checkinId: c.id, time: first.timeKey)?.status == SlotResult.skipped else { return nil }
        return first
    }

    func history(_ c: Checkin) -> History { data.allResults(c.id) }

    // MARK: - Alarms

    /// Brings everything up to date: rings that went off while the app was closed are
    /// logged (as missed until done) and wait to be done; strict ones open full screen.
    func refresh() async {
        syncNow() // answers and changes from your other devices first
        alarmsAllowed = AlarmService.authorized
        alarmsAsked = !AlarmService.notDetermined
        let now = Date()
        // Times that only ring at (or away from) a place, when you weren't: skipped.
        for p in AlarmPlan.placeSkips(data, now: now, places: places, calendar: calendar) {
            data.markSkipped(day: p.day, checkinId: p.checkinId, time: p.time)
        }
        // Logged as rung when they rang, for how long getting started took.
        let rings = AlarmPlan.dueRings(data, now: now, places: places, calendar: calendar)
        for (p, at) in rings {
            data.markRang(day: p.day, checkinId: p.checkinId, time: p.time, at: Int(at.timeIntervalSince1970 * 1000))
        }
        let due = rings.map { $0.0 }
        let practiceDue = AlarmPlan.duePractice(practice, now: now, calendar: calendar)
        practice.removeAll { $0.at <= now }
        var all: [Pending] = []
        for p in waiting + due + practiceDue where stillWaiting(p) && !all.contains(p) { all.append(p) }
        waiting = all
        speakDueVoices()
        save()
        presentNext()
        await reschedule()
        await ProfileSession.shared.clearQuiet()
    }

    func allowAlarms() async {
        _ = await AlarmService.requestAuthorization()
        await refresh()
    }

    private func stillWaiting(_ p: Pending) -> Bool {
        guard let c = data.checkin(p.checkinId) else { return false }
        if p.practice { return true }
        return c.enabled && !data.isClosed(day: p.day, checkinId: p.checkinId, time: p.time)
    }

    /// Strict check-ins and test rings open full screen by themselves; soft and No alarm ones
    /// wait on the start page.
    func presentNext() {
        guard !ProfileSession.shared.anyRunning else { return }
        if let p = waiting.first(where: { p in
            p.practice || (ringHere && (data.checkin(p.checkinId).map { $0.counted && !$0.isQuiet } ?? false))
        }) {
            running = RunRequest(pending: p, early: false)
        }
    }

    /// Sets every profile's alarms again (AlarmKit holds one list for the whole app).
    func reschedule() async {
        await ProfileSession.shared.rescheduleAll()
    }

    /// This profile's part of the alarms: what rings, and No alarm check-ins' reminders.
    func alarmPlan(now: Date) -> (alarms: [PlannedAlarm], quiet: [PlannedAlarm]) {
        let mine = Set(data.checkins.map(\.id))
        var plan = AlarmPlan.plan(data, waiting: waiting, practice: practice,
                                  oneOff: OneOffStore.all().filter { mine.contains($0.checkinId) },
                                  places: places, now: now, calendar: calendar)
        // Ring on this device off: only test rings ring here.
        if !ringHere { plan = plan.filter { $0.practice } }
        return (plan, AlarmPlan.quietRings(data, places: places, now: now, calendar: calendar))
    }

    private func rescheduleSoon() {
        Task {
            await reschedule()
            await ProfileSession.shared.watchAll()
        }
    }

    // MARK: - Places

    /// iOS says you went into or out of a place (maybe with Gist in the background). Logs
    /// it, rings check-ins that arrive / leave there, and resets alarms that depend on
    /// where you are. [settling]: the place was only just added, so it doesn't ring.
    func placeCrossed(_ crossing: PlaceCrossing, settling: Bool) async {
        // Every profile hears every crossing: only its own places count.
        guard Places.watched(data.checkins)[crossing.key] != nil else { return }
        guard places.record(crossing) else { return }
        places.prune(keeping: Set(Places.watched(data.checkins).keys), now: Date())
        if !settling { ringForPlace(crossing) }
        save()
        await reschedule()
    }

    private func ringForPlace(_ crossing: PlaceCrossing) {
        let now = Date()
        for c in data.checkins {
            let day = Days.forAlarm(aboutYesterday: c.aboutYesterday, at: now, calendar: calendar)
            let rang = Places.rang(data, checkinId: c.id, day: day, waiting: waiting)
            guard Places.eventRings(c, key: crossing.key, entering: crossing.inside, now: now,
                                    rangToday: rang, calendar: calendar) != nil else { continue }
            ringNow(c, day: day, at: now)
        }
    }

    /// Rings [c] now for a place or a run: through AlarmKit a moment from now, like any other
    /// alarm; a voice check-in just speaks. (A voice one can speak again within the same
    /// minute: places and runs have their own once-a-day / once-per-run rules.)
    private func ringNow(_ c: Checkin, day: String, at now: Date) {
        let time = AlarmTime(calendar.component(.hour, from: now), calendar.component(.minute, from: now)).description
        if c.isVoice {
            data.markDone(day: day, checkinId: c.id, time: time) // not counted; for "once a day"
            VoicePlayer.shared.play(c)
            return
        }
        guard !data.isClosed(day: day, checkinId: c.id, time: time) else { return }
        data.markRang(day: day, checkinId: c.id, time: time)
        let p = Pending(checkinId: c.id, day: day, time: time)
        if !waiting.contains(p) { waiting.append(p) }
        if c.isQuiet {
            let session = ProfileSession.shared
            let name = session.several ? "\(c.name) · \(Profiles.name(AppDB.shared, profile))" : c.name
            Task { await QuietNotifier.showNow(p, name: name) } // no alarm: a quiet reminder
        } else {
            OneOffStore.add(OneOffRing(checkinId: c.id, day: day, time: time, at: now.addingTimeInterval(3)))
        }
    }

    // MARK: - Runs and voice

    /// A run started ([finishedMinutes] nil) or finished: ring every check-in that wants it.
    func runEvent(finishedMinutes: Int?) {
        let now = Date()
        var rang = false
        for c in data.checkins {
            let day = Days.forAlarm(aboutYesterday: c.aboutYesterday, at: now, calendar: calendar)
            let today = Places.rang(data, checkinId: c.id, day: day, waiting: waiting)
            guard Runs.eventRings(c, finishedMinutes: finishedMinutes, now: now, rangToday: today, calendar: calendar) else { continue }
            ringNow(c, day: day, at: now)
            rang = true
        }
        if rang { afterEventRings() }
    }

    /// The current run has lasted [minutes]: rings "N minutes into a run" check-ins not rung
    /// this run yet ([fired]). Returns the milestones it rang.
    func runProgress(minutes: Int, fired: Set<String>) -> [String] {
        let now = Date()
        var keys: [String] = []
        for c in data.checkins {
            let day = Days.forAlarm(aboutYesterday: c.aboutYesterday, at: now, calendar: calendar)
            let today = Places.rang(data, checkinId: c.id, day: day, waiting: waiting)
            let due = Runs.progressRings(c, minutes: minutes, fired: fired, now: now, rangToday: today, calendar: calendar)
            guard !due.isEmpty else { continue }
            ringNow(c, day: day, at: now)
            keys += due
        }
        if !keys.isEmpty { afterEventRings() }
        return keys
    }

    /// Voice check-ins whose time just came: speak them (called while Gist is awake).
    func speakDueVoices() {
        let due = Voice.due(data, now: Date(), calendar: calendar)
        guard !due.isEmpty else { return }
        for p in due {
            data.markDone(day: p.day, checkinId: p.checkinId, time: p.time)
            if let c = data.checkin(p.checkinId) { VoicePlayer.shared.play(c) }
        }
        save()
    }

    /// Plays a voice check-in now (the check-in page's "Play it now"). Nothing is logged.
    func playVoice(_ c: Checkin) {
        if !VoicePlayer.shared.play(c) {
            notice = "Connect headphones first, or turn off \"Only through headphones\"."
        }
    }

    private func afterEventRings() {
        save()
        Task { await reschedule() }
    }

    /// Location permission changed, or check-ins' places did.
    func placesChanged() async {
        await ProfileSession.shared.watchAll()
        await reschedule()
    }

    /// Do any check-ins that are on use places?
    var usesPlaces: Bool { !Places.watched(data.checkins).isEmpty }

    /// Do any check-ins that are on have run triggers?
    var usesRuns: Bool { Runs.anyUse(data.checkins) }

    /// A test ring in 10 seconds: it runs the steps, logs nothing, and leaves real rings alone.
    func testRing(_ c: Checkin) {
        if c.isVoice {
            playVoice(c)
            return
        }
        practice.append(PracticeRing(checkinId: c.id, at: Date().addingTimeInterval(10)))
        save()
        rescheduleSoon()
        notice = alarmsAllowed
            ? "Ringing in 10 seconds. Lock your phone to see it as an alarm. Nothing is logged."
            : "Allow alarms first (on the start page), then test again."
    }

    // MARK: - Running a check-in

    func start(_ p: Pending) { running = RunRequest(pending: p, early: false) }

    /// "Do it now": run the next ring early; that time's alarm then stays quiet. A task with
    /// no ring coming (in the backlog, off, or its time passed) is done today, under its
    /// nearest time.
    func doNow(_ c: Checkin) {
        if let o = next(c) {
            running = RunRequest(pending: Pending(checkinId: c.id, day: o.day, time: o.timeKey), early: true)
        } else if c.isTask {
            let time = Scheduler.nearestTime(c, calendar: calendar).description
            running = RunRequest(pending: Pending(checkinId: c.id, day: Days.today(calendar: calendar), time: time), early: true)
        }
    }

    /// The pick-tasks step: turns [ids] on (out of the backlog, onto today's list). A test
    /// changes nothing.
    func pickTasks(_ ids: [String], practice: Bool) {
        guard !practice, !ids.isEmpty else { return }
        for id in ids { data.update(id) { if $0.inBacklog { $0.enabled = true } } }
        save()
        rescheduleSoon()
    }

    /// The steps are done: log the answers (nothing for a test), and how long it took, from
    /// [startedAt] (Start check-in, or the steps opening).
    /// [values]: typed answers as typed; every typed question is saved, "" when left empty.
    func finish(_ r: RunRequest, answers: [String: Bool], values: [String: String] = [:], startedAt: Date? = nil) {
        let p = r.pending
        if !p.practice, let c = data.checkin(p.checkinId) {
            let now = Date()
            let took = data.took(day: p.day, checkinId: p.checkinId, time: p.time,
                                 startedAt: Int((startedAt ?? now).timeIntervalSince1970 * 1000),
                                 doneAt: Int(now.timeIntervalSince1970 * 1000))
            if c.questions.isEmpty {
                data.markDone(day: p.day, checkinId: p.checkinId, time: p.time, early: r.early, took: took)
            } else {
                var typed: [String: String] = [:]
                for q in c.questions where q.takesValue {
                    let v = (values[q.id] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                    typed[q.id] = q.type == Question.number ? (Question.cleanNumber(v) ?? "") : v
                }
                data.saveAnswers(day: p.day, checkinId: p.checkinId, time: p.time, answers: answers, early: r.early,
                                 values: typed, took: took)
            }
        }
        close(r)
    }

    /// A soft check-in dismissed without its steps, or a test ended.
    func dismiss(_ r: RunRequest) {
        let p = r.pending
        if !p.practice, !r.early, data.checkin(p.checkinId)?.isSoft == true {
            data.markDismissed(day: p.day, checkinId: p.checkinId, time: p.time)
        }
        close(r)
    }

    private func close(_ r: RunRequest) {
        // Rang from a one-off time: offer to ring again in a while (not for tasks).
        let again: Checkin? = (r.early || r.pending.practice) ? nil : data.checkin(r.pending.checkinId).flatMap {
            !$0.isTask && QuickTime.wasOneOff($0, slot: r.pending.time, calendar: calendar) ? $0 : nil
        }
        waiting.removeAll { $0 == r.pending }
        running = nil
        save()
        rescheduleSoon()
        Task { await ProfileSession.shared.clearQuiet() }
        // A task just done: offer a follow-up (the next alarm waits until that's closed).
        let done = r.pending.practice ? nil : data.checkin(r.pending.checkinId).flatMap { $0.taskDone ? $0 : nil }
        Task {
            try? await Task.sleep(for: .milliseconds(600))
            if let done { justDone = done } else if let again { ringAgain = again } else { presentNext() }
        }
    }

    /// The Ring again sheet closed: carry on to anything else that's waiting.
    func doneWithRingAgain() {
        ringAgain = nil
        Task {
            try? await Task.sleep(for: .milliseconds(400))
            presentNext()
        }
    }

    /// The minutes last picked for "Ring in…" or "Ring again in…", offered first (this phone).
    var quickMinutes: Int {
        defaults.int(forKey: "quickMinutes").flatMap { (1...QuickTime.maxMinutes).contains($0) ? $0 : nil } ?? QuickTime.defaultMinutes
    }

    /// "Ring in…" / "Ring again in…": a one-off time [minutes] from now on [id] (clearing its
    /// one-off times that have passed). The time, or nil if it already rings then.
    @discardableResult
    func ringIn(_ id: String, minutes: Int) -> AlarmTime? {
        guard let c = data.checkin(id) else { return nil }
        let (changed, t) = QuickTime.added(c, minutes: minutes, calendar: calendar)
        data.update(id) { $0 = changed }
        defaults.set(minutes, forKey: "quickMinutes")
        save()
        rescheduleSoon()
        return t
    }

    /// "Rings in 30 min, at 10:30 AM." (or that it already does).
    static func ringInSaid(_ minutes: Int, _ t: AlarmTime?) -> String {
        guard let t else { return "It already rings then." }
        return "Rings in \(QuickTime.text(minutes)), at \(TimeText.of(t))."
    }

    /// The Task done sheet closed: carry on to anything else that's waiting.
    func doneWithTaskDone() {
        justDone = nil
        Task {
            try? await Task.sleep(for: .milliseconds(400))
            presentNext()
        }
    }

    /// Creates a follow-up to [sourceId] (today's list, or the backlog) and opens its page.
    @discardableResult
    func createFollowUp(_ sourceId: String, active: Bool) -> Checkin? {
        guard let c = data.createFollowUp(sourceId, active: active) else { return nil }
        save()
        rescheduleSoon()
        openEdit = c.id
        return c
    }

    func skipNext(_ c: Checkin) {
        guard let o = next(c) else { return }
        data.markSkipped(day: o.day, checkinId: c.id, time: o.timeKey)
        save()
        rescheduleSoon()
    }

    func undoSkip(_ c: Checkin, _ o: Occurrence) {
        data.clearResult(day: o.day, checkinId: c.id, time: o.timeKey)
        save()
        rescheduleSoon()
    }

    // MARK: - Editing

    func save(_ c: Checkin) {
        if data.checkin(c.id) == nil {
            data.checkins.append(c)
        } else {
            data.update(c.id) { $0 = c }
        }
        save()
        rescheduleSoon()
    }

    func setEnabled(_ id: String, _ on: Bool) {
        // Turning a done task back on puts it back on the list.
        data.update(id) { c in
            c.enabled = on
            if on { c.doneAt = nil }
        }
        save()
        rescheduleSoon()
    }

    /// Adds a copy of a library template, or a blank check-in (ringing at noon, no steps yet).
    func addCheckin(from template: Library.Template? = nil) -> Checkin {
        let c = template.map { Library.instantiate($0, existing: data.checkins) } ?? Library.blank(existing: data.checkins)
        save(c)
        return c
    }

    func delete(_ id: String) {
        data.checkins.removeAll { $0.id == id }
        data.deleteHistory(id)
        MediaStore.clearAll(id)
        OneOffStore.remove(checkinId: id)
        waiting.removeAll { $0.checkinId == id }
        practice.removeAll { $0.checkinId == id }
        save()
        rescheduleSoon()
    }

    func move(from: IndexSet, to: Int) {
        data.checkins.move(fromOffsets: from, toOffset: to)
        save()
    }

    /// Moves within the current tab's list; everything else keeps its place.
    func moveInTab(from: IndexSet, to: Int) {
        var shown = tab.items(data.checkins)
        let slots = data.checkins.indices.filter { i in shown.contains { $0.id == data.checkins[i].id } }
        shown.move(fromOffsets: from, toOffset: to)
        var all = data.checkins
        for (slot, c) in zip(slots, shown) { all[slot] = c }
        data.checkins = all
        save()
    }

    // MARK: - View settings

    /// The Check-ins tab keeps the original keys ("view", "sort"); the others add the tab.
    static func tabKey(_ key: String, _ tab: StartTab) -> String { tab == .checkins ? key : "\(key).\(tab.rawValue)" }

    /// Leaving the start page (for another page, or the phone's home screen): it opens again
    /// on the first tab with every card folded.
    func leftHome() {
        setTab(.first)
        expandedCheckin = nil
        defaults.removeObject(forKey: "expandedCheckin")
    }

    /// Each tab opens with its cards folded.
    func setTab(_ t: StartTab) {
        if t != tab { expandedCheckin = nil; defaults.removeObject(forKey: "expandedCheckin") }
        tab = t
        defaults.set(t.rawValue, forKey: "startTab")
    }

    var groupByCategory: Bool { groupedTabs.contains(tab) }
    var sort: String { sorts[tab] ?? Grouping.sortCustom }

    func setGroupByCategory(_ on: Bool) {
        if on { groupedTabs.insert(tab) } else { groupedTabs.remove(tab) }
        defaults.set(on ? Grouping.byCategoryView : Grouping.ungrouped, forKey: Self.tabKey("view", tab))
        sync.settings.changed(Self.tabKey("view", tab), tracking: data.tracking)
        syncSoon()
    }

    func setSort(_ how: String) {
        sorts[tab] = how
        defaults.set(how, forKey: Self.tabKey("sort", tab))
        sync.settings.changed(Self.tabKey("sort", tab), tracking: data.tracking)
        syncSoon()
    }

    /// A group's fold state is kept per tab.
    func groupKey(_ category: String) -> String {
        tab == .checkins ? Grouping.key(category) : "\(tab.rawValue)/\(Grouping.key(category))"
    }

    /// Opens [id]'s card (folding whichever was open), or folds it if it's the open one.
    func toggleFolded(_ id: String) {
        expandedCheckin = expandedCheckin == id ? nil : id
        defaults.set(expandedCheckin, forKey: "expandedCheckin")
    }

    /// A new task (from + on the Tasks or Backlog tab): active, or in the backlog.
    /// What's open to read full screen on the start page (Show all, See: a note).
    var reading: Reading?

    /// A new note (never rings).
    // MARK: - Comments

    /// The comments on [thread], oldest first.
    func comments(on thread: String) -> [Comment] {
        _ = commentsRevision
        _ = syncRevision
        return sync.comments.on(thread)
    }

    /// "💬 Comment", "💬 3" or "💬 3 · 1 new".
    func commentsLabel(_ thread: String) -> (text: String, new: Bool) {
        _ = commentsRevision
        _ = syncRevision
        let n = sync.comments.count(thread), new = sync.comments.unread(thread)
        if n == 0 { return ("💬 Comment", false) }
        return (new > 0 ? "💬 \(n) · \(new) new" : "💬 \(n)", new > 0)
    }

    @discardableResult
    func addComment(_ thread: String, _ text: String) -> Comment? {
        guard let c = sync.comments.add(thread, text) else { return nil }
        commentsChanged()
        return c
    }

    func editComment(_ id: String, _ text: String) {
        if sync.comments.edit(id, text) { commentsChanged() }
    }

    func deleteComment(_ id: String) {
        if sync.comments.delete(id) { commentsChanged() }
    }

    /// You're looking at [thread]'s comments: they're not new any more, and their notification goes.
    func sawComments(_ thread: String) {
        sync.comments.markSeen(thread)
        commentsRevision += 1
        Task { await CommentNotifier.clear(thread, profile: profile) }
    }

    private func commentsChanged() {
        commentsRevision += 1
        syncSoon(after: 0.5) // to your devices and the people it's shared with
    }

    /// What [thread]'s comments are on, by name.
    func commentTitle(_ thread: String) -> String {
        if let c = checkin(thread) { return c.name }
        if let c = data.checkins.first(where: { $0.linkedFrom == thread }) { return c.name }
        let parts = thread.split(separator: "/", maxSplits: 1).map(String.init)
        if parts.count == 2, let l = sync.connections.get(parts[0]),
           let c = sync.connections.shared(l).first(where: { $0.id == parts[1] }) { return c.name }
        return "Comments"
    }

    #if DEBUG
    /// UI tests: a comment from Jess on the Morning check-in, as if your other device brought it.
    func debugPlantComment() {
        let c = Comment(id: "jess1", thread: "morning", text: "Nice and early", authorName: "Jess", mine: false, via: "l1", at: 1_000)
        sync.comments.takeDeviceItems(["k:jess1": JSONText.string(c.json)])
        commentsRevision += 1
    }
    #endif

    func addNote() -> Checkin {
        let n = Checkin.newNote()
        save(n)
        return n
    }

    /// The note [c] points to as it's seen here: one of yours, or, for one from a connection
    /// ([link], or the one it was added from), the note that connection shares (or your copy of
    /// it). Nil when it points to none, or the note's gone.
    func note(for c: Checkin, link: Connection? = nil) -> Checkin? {
        guard let id = c.seeNote else { return nil }
        let from = link ?? c.linkId.flatMap { sync.connections.get($0) }
        if from == nil && c.linkId == nil { return checkin(id).flatMap { $0.isNote ? $0 : nil } }
        guard let from else { return nil }
        if let mine = sync.connections.added(from, data)[id], mine.isNote { return mine }
        return sync.connections.shared(from).first { $0.id == id && $0.isNote }
    }

    func addTask(active: Bool) -> Checkin {
        var t = Library.task()
        t.enabled = active
        save(t)
        return t
    }

    /// A done task back on the list.
    func reopenTask(_ id: String) {
        data.reopenTask(id)
        save()
        rescheduleSoon()
    }

    /// Tasks done, most recent first.
    var doneTasks: [Checkin] { data.doneTasks.sorted { ($0.doneAt ?? 0) > ($1.doneAt ?? 0) } }

    func toggleGroup(_ key: String) {
        if foldedGroups.contains(key) { foldedGroups.remove(key) } else { foldedGroups.insert(key) }
        defaults.set(Array(foldedGroups), forKey: "foldedGroups")
        sync.settings.changed("collapsedGroups", tracking: data.tracking)
        syncSoon()
    }

    /// Expand all / Collapse all: the groups only.
    func setAllFolded(_ folded: Bool, groups: Set<String>) {
        if folded { foldedGroups.formUnion(groups) } else { foldedGroups.subtract(groups) }
        defaults.set(Array(foldedGroups), forKey: "foldedGroups")
        sync.settings.changed("collapsedGroups", tracking: data.tracking)
        syncSoon()
    }

    // MARK: - Backups

    /// The chosen check-ins (everything, with history, by default) as a backup file, in the
    /// same format as the Android app's.
    func backupText(_ choices: [Backup.ExportChoice]? = nil) throws -> String {
        try Backup.export(data, choices: choices, media: MediaStore.media, comments: sync.comments)
    }

    /// The file name for a backup: named after the check-in when there's only one.
    func backupName(_ choices: [Backup.ExportChoice]) -> String {
        var slug = "backup"
        if choices.count == 1, let c = data.checkin(choices[0].checkinId) {
            let s = c.name.lowercased().replacingOccurrences(of: "[^a-z0-9]+", with: "-", options: .regularExpression)
                .trimmingCharacters(in: CharacterSet(charactersIn: "-"))
            if !s.isEmpty { slug = s }
        }
        return "gist-\(slug)-\(Days.today()).yaml"
    }

    /// The check-in of yours that the file's [c] would update or replace, if any.
    func match(_ c: Checkin) -> Checkin? { Backup.match(data.checkins, c) }

    /// "history (3 days) and comments (2)", or nil when there's neither.
    static func historyText(days: Int, comments: Int) -> String? {
        let parts = [days > 0 ? "history (\(days == 1 ? "1 day" : "\(days) days"))" : nil,
                     comments > 0 ? "comments (\(comments))" : nil].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " and ")
    }

    /// Imports a backup's chosen check-ins. Returns how many.
    func importBackup(_ contents: Backup.Contents, choices: [Backup.ImportChoice]) -> Int {
        let written = Backup.importing(contents, choices: choices, into: &data, comments: sync.comments)
        commentsRevision += 1
        for w in written {
            if let m = contents.media[w.sourceId] { MediaStore.store(m, for: w.checkin.id) }
            MediaStore.keepOnly(w.checkin)
        }
        save()
        rescheduleSoon()
        return written.count
    }

    // MARK: - Screenshots (debug builds only)

    #if DEBUG
    /// Demo history for screenshots: the last 10 days of the default check-ins, mostly on track.
    func loadDemo() {
        data = GistData()
        try? AppDB.shared.exec("DELETE FROM comment WHERE profile_id = ?", [.text(profile)])
        AppDB.shared.clearSettings(profile, "comments-seen")
        commentsRevision += 1
        // Default view settings too, so screenshots and UI tests start the same every time.
        for t in StartTab.allCases {
            setTab(t)
            setGroupByCategory(false)
            setSort(Grouping.sortCustom)
        }
        setTab(.checkins)
        setAllFolded(false, groups: foldedGroups)
        expandedCheckin = nil
        defaults.removeObject(forKey: "expandedCheckin")
        groupOrder = []
        defaults.removeObject(forKey: "groupOrder")
        places = PlaceLog()
        data.checkins[0].category = "Food"
        data.checkins[1].category = "Food"
        data.checkins.append(Checkin(id: "wake", name: "Wake up", times: [
            AlarmTime(4, 0, days: Repeat(Repeat.weekly, [2])),
            AlarmTime(4, 45, days: Repeat(Repeat.weekly, [1, 3, 4, 5, 6, 7])),
        ], steps: [StepConfig(id: "wake-m", kind: StepConfig.math, mathCount: 10, mathLevel: 3)], category: "Morning"))
        var stretch = Checkin(id: "stretch", name: "Stand and stretch", times: [AlarmTime(15, 0)],
                              repeat: Repeat(Repeat.weekly, Repeat.weekdays), commitment: Checkin.soft)
        // A drawn sunrise as its background photo, with a caption.
        stretch.background = Background(kind: Background.photo, caption: "Future you says thanks")
        let sunrise = UIGraphicsImageRenderer(size: CGSize(width: 600, height: 1200)).image { ctx in
            let colors = [UIColor(red: 0.13, green: 0.16, blue: 0.35, alpha: 1).cgColor,
                          UIColor(red: 0.93, green: 0.45, blue: 0.33, alpha: 1).cgColor,
                          UIColor(red: 0.99, green: 0.80, blue: 0.45, alpha: 1).cgColor]
            let gradient = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors as CFArray, locations: [0, 0.6, 1])!
            ctx.cgContext.drawLinearGradient(gradient, start: .zero, end: CGPoint(x: 0, y: 1200), options: [])
            UIColor(red: 1, green: 0.93, blue: 0.7, alpha: 1).setFill()
            ctx.cgContext.fillEllipse(in: CGRect(x: 200, y: 760, width: 200, height: 200))
        }
        if let jpeg = sunrise.jpegData(compressionQuality: 0.9) { try? MediaStore.setPhotos("stretch", [jpeg]) }
        data.checkins.append(stretch)
        for (i, day) in Days.lastN(10, calendar: calendar).enumerated() where i > 0 {
            data.saveAnswers(day: day, checkinId: "morning", time: "07:00",
                             answers: ["latefood": i % 4 == 0, "alcohol": false])
            data.saveAnswers(day: day, checkinId: "evening", time: "21:30",
                             answers: ["sweetdrink": i % 3 == 0, "fastfood": false, "sweets": i % 5 == 0, "veg": true, "homecooked": i % 2 == 0])
            data.markDone(day: day, checkinId: "wake", time: "04:45")
        }
        // Whatever has already rung today is done, so screenshots show the start page (not a
        // check-in catching up), whatever time CI runs.
        for p in AlarmPlan.due(data, now: Date(), calendar: calendar) where data.checkin(p.checkinId)?.counted == true {
            data.markDone(day: p.day, checkinId: p.checkinId, time: p.time)
        }
        waiting = []
        practice = []
        save()
    }

    /// For UI tests of tasks: a morning planner that picks 2 tasks, and 3 in the backlog.
    /// UI tests: syncing starts afresh, with a Gist folder in temporary storage and a name.
    func debugSyncTest() {
        for ns in ["gist-folder", "gist-links", "gist-devices"] { syncPrefs(ns, profile: profile).clear() }
        syncPrefs("gist-bookmarks").clear()
        defaults.removeObject(forKey: "linkName")
        DeveloperMode.isOn = false
        NavMenu.shared.developerChanged()
        defaults.removeObject(forKey: "settingsAt")
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("gist-ui-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        sync.gistFolder.root = dir.path
        sync.connections.myName = "Alex"
        data.tracking = false
        syncRevision += 1
    }

    /// UI tests of "Ring again": [id] gets a one-off time now, ringing (not a test). The slot.
    func debugRingOneOffNow(_ id: String) {
        let now = Date()
        let t = AlarmTime(calendar.component(.hour, from: now), calendar.component(.minute, from: now),
                          days: .onDate(Days.string(now, calendar: calendar)))
        data.update(id) { c in
            if !c.times.contains(t) { c.times.append(t); c.times.sort() }
        }
        save()
        running = RunRequest(pending: Pending(checkinId: id, day: Days.forAlarm(aboutYesterday: false, at: now, calendar: calendar),
                                              time: t.description), early: false)
    }

    /// UI tests of automatic connections: the Gist folder in Gist's own storage, empty, and
    /// automatic connections off to start.
    func debugAutoTest() async {
        sync.gistFolder.picked = nil
        if let u = try? FolderAccess.url(FolderAccess.gistBase) { try? FileManager.default.removeItem(at: u) }
        syncPrefs("gist-easy", profile: profile).clear()
        await AutoConnections.shared.setOn(false)
        syncRevision += 1
    }

    /// UI tests of device status: My devices set up here, and a tablet (another copy, by the
    /// protocol) joined and let in, that hasn't read this device's changes yet.
    func debugPlantTablet() {
        guard let loc = sync.gistFolder.devices(), (try? setUpDevices(loc)) != nil,
              let inv = sync.devices.invitation()?.invite else { return }
        let open: (String) throws -> LinkFolder = { try FolderAccess.folder($0) }
        let media = FileManager.default.temporaryDirectory.appendingPathComponent("gist-ui-tablet-\(UUID().uuidString)")
        let tablet = Devices(prefs: MemoryPrefs(), openFolder: open, connections: Connections(prefs: MemoryPrefs(), openFolder: open),
                             mediaRoot: media, defaultName: "Tablet")
        var tabletData = GistData(checkins: [])
        try? tablet.join(folder: loc, invite: inv, data: &tabletData)
        syncNow()
        syncRevision += 1
    }

    /// UI tests of confirming a manual code: Alex invited in People/Alex (as Alex's phone
    /// would, with a preview); the code to type.
    var debugInviteCode: String?

    func debugPlantInvite() {
        guard let root = sync.gistFolder.root else { return }
        let loc = GistFolder.at(root, "\(GistFolder.peopleName)/Alex")
        let alex = Connections(prefs: MemoryPrefs(), openFolder: { try FolderAccess.folder($0) })
        alex.myName = "Alex"
        guard let l = try? alex.invite(folder: loc), let inv = alex.invitation(l)?.invite,
              let f = try? FolderAccess.folder(loc) else { return }
        try? Handshake.putPreview(f, token: inv.token, ConnectPreview(name: "Alex", device: "Alex's phone"))
        debugInviteCode = inv.code
    }

    func loadDemoTasks() {
        // No set time, so it never rings by itself during a test (tests run it as a test ring).
        data.checkins.append(Checkin(id: "plan", name: "Plan the day", times: [],
                                     steps: [StepConfig(id: "plan-p", kind: StepConfig.pickTasks, pickCount: 2)]))
        for (id, name) in [("shed", "Organize shed"), ("milk", "Buy milk"), ("call", "Call John")] {
            var t = Library.task(newId: id)
            t.name = name
            data.checkins.append(t)
        }
        save()
    }
    #endif

    // MARK: - Saving

    private func save() {
        if !syncing { syncSoon() } // your other devices and connections hear about it
        try? AppDB.shared.tx {
            try store.save(data)
            try store.setPending(waiting)
            defaults.encode(practice, forKey: "practice")
            defaults.encode(places, forKey: "places")
        }
    }
}
