import Foundation

/**
 Automatic connections, as on Android (EasyConnect.kt): your devices, and the people you share
 with, connected with nothing to set up but a QR code. Gist runs Syncthing itself and has it
 share My devices between your devices, and a connection's folder (People/Jess) between you and
 that person. The same steps, names and files as Android's, so an iPhone and an Android phone
 connect to each other.

 - **Show the code**: Gist shares the folder in its Syncthing (with nobody yet) and a small setup
   folder with its preview in it ([Handshake.offer]). The QR code ([EasyCode]) holds the invite,
   this device's Syncthing ID, the folder's id, and for a person, your name.
 - **Scan it**: Gist names its Syncthing after the invite ([EasyIds.tag]) and adds the first
   device with the setup folder only ([reach]). The first device lets it in (going by the tag,
   which only the code reveals: [tickOffers]); the scanning side reads the preview and answers
   ([answer]). Yes: the real folder is shared, and the scanning side joins with the invite once
   it arrives. No: the first device withdraws the code, and both drop the setup folder.

 One per profile (its offers, which folders are automatic, how codes ended); the Syncthing it
 drives ([SyncthingAPI]) is the app's one.
 */
public final class EasyConnect {
    let prefs: SyncPrefs
    /// Where setup folders are (Gist's own files: nothing else needs to reach them).
    public let setupRoot: URL

    static let kOffers = "offers", kAuto = "auto", kResults = "results", kPaths = "paths"

    public init(prefs: SyncPrefs, setupRoot: URL) {
        self.prefs = prefs
        self.setupRoot = setupRoot
    }

    // MARK: Bookkeeping

    /// A code shown and still open, until [until] (ms), talking through setup folder [setup].
    /// [kind] "d" your devices, "c" connection [link].
    public struct Offer: Equatable {
        public var tag: String
        public var folder: String
        public var until: Int
        public var setup: String
        public var kind: String
        public var link: String

        var json: JSON {
            .object(JSONObject([("tag", .string(tag)), ("folder", .string(folder)), ("until", .int(until)),
                                ("setup", .string(setup)), ("kind", .string(kind)), ("link", .string(link))]))
        }

        static func from(_ o: JSONObject) -> Offer {
            Offer(tag: o.string("tag"), folder: o.string("folder"), until: o.int("until", 0), setup: o.string("setup"),
                  kind: o.string("kind"), link: o.string("link"))
        }
    }

    func list(_ key: String) -> [JSONObject] {
        guard let s = prefs.string(key), let a = (try? JSONText.parse(s))?.arrayValue else { return [] }
        return a.compactMap { $0.objectValue }
    }

    func setList(_ key: String, _ list: [JSON]) { prefs.set(key, JSONText.string(.array(list))) }

    /// The codes shown and still open (the rest are dropped).
    public func openOffers(now: Int = GistData.nowMs) -> [Offer] {
        let all = list(Self.kOffers).map(Offer.from)
        let open = all.filter { $0.until > now }
        if open.count != all.count { setList(Self.kOffers, open.map(\.json)) }
        return open
    }

    func addOffer(_ o: Offer) {
        setList(Self.kOffers, (openOffers().filter { $0.folder != o.folder } + [o]).map(\.json))
    }

    func dropOffer(_ folder: String) {
        setList(Self.kOffers, openOffers().filter { $0.folder != folder }.map(\.json))
    }

    /// The Syncthing folders automatic connections set up (My devices' and connections'), so the
    /// Connections page can say a connection is automatic.
    public func isAuto(_ folderId: String) -> Bool { autoFolders.contains(folderId) }

    public var autoFolders: Set<String> {
        guard let s = prefs.string(Self.kAuto), let a = (try? JSONText.parse(s))?.arrayValue else { return [] }
        return Set(a.compactMap { $0.stringValue })
    }

    public func markAuto(_ folderId: String, _ on: Bool) {
        var set = autoFolders
        if on { set.insert(folderId) } else { set.remove(folderId) }
        prefs.set(Self.kAuto, JSONText.string(.array(set.sorted().map { .string($0) })))
        if !on { setLocation(folderId, nil) }
    }

    /// Where each automatic folder is, as a Gist location ("docs:Gist/…#People/Jess"): Syncthing
    /// is told its path again at every start, since an iPhone app's container moves.
    public var locations: [String: String] {
        guard let o = prefs.string(Self.kPaths).flatMap({ try? JSONText.parse($0) })?.objectValue else { return [:] }
        var out: [String: String] = [:]
        for k in o.keys { out[k] = o.string(k) }
        return out
    }

    public func setLocation(_ folderId: String, _ location: String?) {
        var l = locations
        l[folderId] = location
        prefs.set(Self.kPaths, JSONText.string(.object(JSONObject(l.keys.sorted().map { ($0, .string(l[$0]!)) }))))
    }

    func addResult(_ folder: String, _ answer: String, now: Int = GistData.nowMs) {
        let kept = list(Self.kResults).filter { now - $0.int("at", 0) < 10 * 60_000 }
        setList(Self.kResults, kept.map { .object($0) } + [.object(JSONObject([("folder", .string(folder)),
                                                                                ("answer", .string(answer)), ("at", .int(now))]))])
    }

    /// How the code shown for [folder] ended, once: "yes" (they connected), "no" (they said it
    /// wasn't what they meant: the code is withdrawn), or nil (not yet).
    public func takeResult(_ folder: String) -> String? {
        let all = list(Self.kResults)
        guard let i = all.firstIndex(where: { $0.string("folder") == folder }) else { return nil }
        var rest = all
        let hit = rest.remove(at: i)
        setList(Self.kResults, rest.map { .object($0) })
        return hit.string("answer")
    }

    public func setupDir(_ id: String) -> URL { setupRoot.appendingPathComponent(id, isDirectory: true) }

    /// The label Syncthing shows for My devices of profile [profileName].
    public static func devicesLabel(_ profileName: String) -> String { "Gist · My devices (\(profileName))" }

    // MARK: Syncthing side

    /// Lets in the device that scanned the code going by [tag], and shares [folderId] with it:
    ///  - a device this one doesn't know yet asks to connect under the tag (its Syncthing's name);
    ///  - a device it already knows (connected for another profile, or another connection)
    ///    doesn't ask to connect again: it offers [folderId] itself, the setup folder, whose id
    ///    comes from the code too, so only a device that scanned it can offer it.
    /// Anyone else is left waiting. The ids accepted. (As on Android.)
    @discardableResult
    public static func acceptPending(_ api: SyncthingAPI, tag: String, folderId: String) async throws -> [String] {
        guard let folder = try await api.folder(folderId) else { return [] }
        let newIds = try await api.pendingDevices().filter { $0.value == tag }.keys.sorted()
        for id in newIds { try await api.addDevice(id, name: tag) }
        let sharing = Set((folder.array("devices") ?? []).compactMap { $0.objectValue?.string("deviceID") })
        let known = Set(try await api.devices().keys)
        let offering = (try await api.pendingFolders()[folderId] ?? []).sorted()
            .filter { known.contains($0) && !newIds.contains($0) && !sharing.contains($0) }
        let ids = newIds + offering
        if !ids.isEmpty { try await api.shareFolder(folderId, label: "", path: "", devices: ids) }
        return ids
    }

    /// The scanning side: names this Syncthing [tag], adds the device that showed the code
    /// ([peerId]) and folder [folderId] at [path], shared with it.
    public static func joinFolder(_ api: SyncthingAPI, peerId: String, folderId: String, label: String, path: String,
                                  tag: String, addresses: [String] = ["dynamic"]) async throws {
        try? FileManager.default.createDirectory(atPath: path, withIntermediateDirectories: true)
        try await api.setName(tag)
        try await api.addDevice(peerId, name: "Gist", addresses: addresses)
        try await api.shareFolder(folderId, label: label, path: path, devices: [peerId])
    }

    /// Makes setup folder [id] with [preview] in it, shared with nobody yet.
    func makeSetup(_ api: SyncthingAPI, _ id: String, _ preview: ConnectPreview) async throws {
        let dir = setupDir(id)
        try? FileManager.default.removeItem(at: dir)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try Data(preview.encode().utf8).write(to: dir.appendingPathComponent(Handshake.offer))
        try await api.shareFolder(id, label: "Gist · setting up", path: dir.path)
    }

    func dropSetup(_ api: SyncthingAPI?, _ id: String) async {
        if let api { try? await api.removeFolder(id) }
        try? FileManager.default.removeItem(at: setupDir(id))
    }

    /// Forgets device [id] if it shares no folder now.
    static func dropDeviceIfUnused(_ api: SyncthingAPI, _ id: String) async {
        guard let all = try? await api.folderDevices(), !all.values.contains(where: { $0.contains(id) }) else { return }
        try? await api.removeDevice(id)
    }

    // MARK: Showing a code

    /// The code for another of your devices to scan: shares My devices (at [path], kept as
    /// [location]) and the setup folder with [preview], and remembers the invite's tag.
    public func offerDevices(_ api: SyncthingAPI, invite: LinkInvite, until: Int, group: String, path: String, location: String,
                             label: String, preview: ConnectPreview) async throws -> EasyCode {
        let folder = EasyIds.folderId(group)
        try? FileManager.default.createDirectory(atPath: path, withIntermediateDirectories: true)
        try await api.shareFolder(folder, label: label, path: path)
        let tag = EasyIds.tag(invite.token)
        let setup = EasyIds.setupId(tag)
        try await makeSetup(api, setup, preview)
        addOffer(Offer(tag: tag, folder: folder, until: until, setup: setup, kind: "d", link: ""))
        markAuto(folder, true)
        setLocation(folder, location)
        return EasyCode(invite: invite, deviceId: try await api.deviceId(), folderId: folder)
    }

    /// The code for a person to scan: shares their connection's folder (at [path], kept as
    /// [location]) and the setup folder with [preview], and remembers the invite's tag.
    public func offerPerson(_ api: SyncthingAPI, invite: LinkInvite, until: Int, linkId: String, path: String, location: String,
                            label: String, preview: ConnectPreview, myName: String) async throws -> EasyCode {
        let folder = EasyIds.linkFolderId(linkId)
        try? FileManager.default.createDirectory(atPath: path, withIntermediateDirectories: true)
        try await api.shareFolder(folder, label: label, path: path)
        let tag = EasyIds.tag(invite.token)
        let setup = EasyIds.setupId(tag)
        try await makeSetup(api, setup, preview)
        addOffer(Offer(tag: tag, folder: folder, until: until, setup: setup, kind: "c", link: linkId))
        markAuto(folder, true)
        setLocation(folder, location)
        let name = myName.trimmingCharacters(in: .whitespaces)
        return EasyCode(invite: invite, deviceId: try await api.deviceId(), folderId: folder, name: name.isEmpty ? nil : name)
    }

    /// Withdraws the code shown for [folderId] at once: nobody can join with it any more.
    public func cancelOffer(_ api: SyncthingAPI?, _ folderId: String) async {
        guard let o = openOffers().first(where: { $0.folder == folderId }) else { return }
        dropOffer(folderId)
        let theirs = (try? await api?.folderDevices())?[o.setup] ?? []
        await dropSetup(api, o.setup)
        if let api { for d in theirs { await Self.dropDeviceIfUnused(api, d) } }
    }

    /// A code shown here was turned down: what the app takes away (for a person, the
    /// connection waiting for them).
    public enum Declined: Equatable {
        case devices
        case person(link: String)
    }

    /// For each code shown here: lets in the device that scanned it (going by its tag) to the
    /// setup folder only, then acts on its answer: yes, the real folder is shared with it; no,
    /// the code is withdrawn (what the app has to take away is returned). Either way the setup
    /// folder goes.
    @discardableResult
    public func tickOffers(_ api: SyncthingAPI) async -> [Declined] {
        var out: [Declined] = []
        for o in openOffers() {
            if let d = try? await tickOffer(api, o) { out.append(d) }
        }
        return out
    }

    func tickOffer(_ api: SyncthingAPI, _ o: Offer) async throws -> Declined? {
        try await Self.acceptPending(api, tag: o.tag, folderId: o.setup)
        let members = Set(try await api.folderDevices()[o.setup] ?? [])
        let dir = setupDir(o.setup)
        let names = ((try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []).sorted()
        for n in names where n.hasPrefix("answer-") && n.hasSuffix(".json") {
            guard let a = JSONText.object(try? Data(contentsOf: dir.appendingPathComponent(n))) else { continue }
            let device = a.string("device")
            guard members.contains(device), n == Handshake.answerFile(device) else { continue }
            var declined: Declined?
            if a.string("answer") == "yes" {
                try await api.shareFolder(o.folder, label: "", path: "", devices: [device])
                addResult(o.folder, "yes")
            } else {
                if o.kind == "d" {
                    declined = .devices
                } else if !o.link.isEmpty {
                    try? await api.removeFolder(o.folder)
                    markAuto(o.folder, false)
                    declined = .person(link: o.link)
                }
                addResult(o.folder, "no")
            }
            dropOffer(o.folder)
            await dropSetup(api, o.setup)
            if a.string("answer") != "yes" { await Self.dropDeviceIfUnused(api, device) }
            return declined
        }
        return nil
    }

    // MARK: Scanning a code

    /// The scanning side, first: connects to the device that showed [code] through its setup
    /// folder only, nothing else. [preview] is then what it says.
    public func reach(_ api: SyncthingAPI, _ code: EasyCode, addresses: [String] = ["dynamic"]) async throws {
        let tag = EasyIds.tag(code.invite.token)
        let id = EasyIds.setupId(tag)
        let dir = setupDir(id)
        try? FileManager.default.removeItem(at: dir)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try await api.setName(tag)
        try await api.addDevice(code.deviceId, name: "Gist", addresses: addresses)
        try await api.shareFolder(id, label: "Gist · setting up", path: dir.path, devices: [code.deviceId])
    }

    /// What the device that showed [code] says it is, once it has arrived (after [reach]).
    public func preview(_ code: EasyCode) -> ConnectPreview? {
        let dir = setupDir(EasyIds.setupId(EasyIds.tag(code.invite.token)))
        guard let d = try? Data(contentsOf: dir.appendingPathComponent(Handshake.offer)) else { return nil }
        return ConnectPreview.decode(String(decoding: d, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines))
    }

    /// The scanning side's answer to [code]: yes joins ([onYes]); no leaves it. Either way the
    /// device that showed it hears (it withdraws the code on a no), then the setup folder goes.
    /// True if the other device got the answer.
    public func answer(_ api: SyncthingAPI, _ code: EasyCode, yes: Bool, waitSeconds: Double = 30,
                       onYes: () async throws -> Void) async throws -> Bool {
        let id = EasyIds.setupId(EasyIds.tag(code.invite.token))
        let me = try await api.deviceId()
        let answer = JSONObject([("device", .string(me)), ("answer", .string(yes ? "yes" : "no"))])
        try JSONText.data(answer).write(to: setupDir(id).appendingPathComponent(Handshake.answerFile(me)))
        try? await api.scan(id)
        if yes { try await onYes() }
        let until = Date().addingTimeInterval(waitSeconds)
        var heard = false
        try? await Task.sleep(nanoseconds: 1_500_000_000)
        while Date() < until {
            let on = (try? await api.connected())?.contains(code.deviceId) == true
            let done = on ? ((try? await api.completion(id, code.deviceId)) ?? 0) : 0
            heard = on && done >= 100
            if heard { break }
            try? await Task.sleep(nanoseconds: 1_000_000_000)
        }
        await dropSetup(api, id)
        if !yes { await Self.dropDeviceIfUnused(api, code.deviceId) }
        return heard
    }

    /// The scanning side said yes: joins the real folder (at [path], kept as [location]).
    public func join(_ api: SyncthingAPI, _ code: EasyCode, path: String, location: String, label: String) async throws {
        try await Self.joinFolder(api, peerId: code.deviceId, folderId: code.folderId, label: label, path: path,
                                  tag: EasyIds.tag(code.invite.token))
        markAuto(code.folderId, true)
        setLocation(code.folderId, location)
    }

    /// The scanning side gave up before answering (cancelled, or the other device never came).
    public func abandon(_ api: SyncthingAPI?, _ code: EasyCode) async {
        await dropSetup(api, EasyIds.setupId(EasyIds.tag(code.invite.token)))
        if let api { await Self.dropDeviceIfUnused(api, code.deviceId) }
    }

    // MARK: Keeping it going

    /// Stops sharing [folderId] (a connection removed, this device leaving your devices), and
    /// forgets devices it no longer shares anything with. Its files stay.
    public func unshare(_ api: SyncthingAPI?, _ folderId: String) async {
        markAuto(folderId, false)
        guard let api, let before = try? await api.folderDevices(), let theirs = before[folderId] else { return }
        try? await api.removeFolder(folderId)
        let still = Set(before.filter { $0.key != folderId }.values.flatMap { $0 })
        let me = try? await api.deviceId()
        for d in theirs where d != me && !still.contains(d) { try? await api.removeDevice(d) }
    }

    /// [unshare], once what was just changed in the folder (this device's files, removed) has
    /// had time to reach the other devices: Syncthing looks at the folder now, and the folder
    /// goes [graceSeconds] later.
    public func unshareAfterSending(_ api: SyncthingAPI?, _ folderId: String, graceSeconds: UInt64 = 20) async {
        if let api { try? await api.scan(folderId) }
        try? await Task.sleep(nanoseconds: graceSeconds * 1_000_000_000)
        await unshare(api, folderId)
    }

    /// After Syncthing starts: its folders' paths again (an iPhone app's container moves between
    /// installs), [resolve] turning a Gist location into a path; setup folders of codes no longer
    /// open go.
    public func fixPaths(_ api: SyncthingAPI, resolve: (String) -> String?) async {
        guard let paths = try? await api.folderPaths() else { return }
        let open = Set(openOffers().map(\.setup))
        for (id, loc) in locations {
            guard let want = resolve(loc), let have = paths[id], have != want else { continue }
            try? FileManager.default.createDirectory(atPath: want, withIntermediateDirectories: true)
            try? await api.setFolderPath(id, want)
        }
        for (id, have) in paths where id.hasPrefix("gist-hs-") {
            let want = setupDir(id).path
            if open.contains(id) {
                if have != want { try? await api.setFolderPath(id, want) }
            }
        }
    }

    /// What the status line says, from how many devices Syncthing is connected to.
    public static func status(connected n: Int) -> String {
        n == 0 ? "Automatic connections are on: not connected to another device right now"
            : "Automatic connections are on: connected to \(n) other device\(n == 1 ? "" : "s")"
    }
}
