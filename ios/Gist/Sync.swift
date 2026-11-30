import Foundation
import GistCore
import UIKit

/// Gist's database (gist.db in Application Support), and the app's settings in it.
enum AppDB {
    static let shared: GistDB = {
        if let db = try? GistDB.inAppSupport() { return db }
        // Can't happen short of a full disk; carry on with a database in temporary storage.
        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("gist-\(UUID().uuidString).db")
        return try! GistDB(path: tmp.path)
    }()
    /// The app's own settings (as Android keeps them in "gist").
    static let defaults = DBDefaults(shared)
}

/// Sync state for one part of [profile], in the database (like Android's preferences of the
/// same names).
func syncPrefs(_ ns: String, profile: String = GistDB.defaultProfile) -> DBPrefs {
    DBPrefs(AppDB.shared, ns: ns, profile: profile)
}

/// Folders picked in Files, kept as bookmarks so Gist can reach them again after a restart
/// (one list for every profile: each bookmark has its own id).
/// A location is "bm:<id>" (a picked folder), or a plain path (UI tests), with "#People/Jess"
/// for a folder inside it.
enum FolderAccess {
    struct Unreachable: Error {}
    private static let prefs = syncPrefs("gist-bookmarks")
    private static var open: [String: URL] = [:]

    /// Remembers a folder picked in Files (a security-scoped URL): its location.
    static func remember(_ url: URL) throws -> String {
        let ok = url.startAccessingSecurityScopedResource()
        defer { if ok { url.stopAccessingSecurityScopedResource() } }
        let data = try url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil)
        let id = UUID().uuidString.lowercased()
        prefs.set(id, data.base64EncodedString())
        return "bm:\(id)"
    }

    /// The folder at [location] (kept open while the app runs).
    static func folder(_ location: String) throws -> LinkFolder {
        let parts = location.split(separator: "#", maxSplits: 1).map(String.init)
        let base = try url(parts[0])
        let f = FileFolder(base)
        return parts.count == 2 ? try SubFolder(f, parts[1]) : f
    }

    /// The Gist folder, in Gist's Documents (On My iPhone → Gist in Files). Kept as "docs:Gist":
    /// the app's container moves between installs, so a path to it wouldn't last.
    static let gistBase = "docs:Gist"

    static var documents: URL { FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0] }

    static func url(_ base: String) throws -> URL {
        if base.hasPrefix("/") { return URL(fileURLWithPath: base) }
        if base.hasPrefix("docs:") {
            let rel = String(base.dropFirst(5))
            return rel.split(separator: "/").reduce(documents) { $0.appendingPathComponent(String($1), isDirectory: true) }
        }
        guard base.hasPrefix("bm:") else { throw Unreachable() }
        let id = String(base.dropFirst(3))
        if let u = open[id] { return u }
        guard let text = prefs.string(id), let data = Data(base64Encoded: text) else { throw Unreachable() }
        var stale = false
        let u = try URL(resolvingBookmarkData: data, options: [], relativeTo: nil, bookmarkDataIsStale: &stale)
        _ = u.startAccessingSecurityScopedResource()
        if stale, let fresh = try? u.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil) {
            prefs.set(id, fresh.base64EncodedString())
        }
        open[id] = u
        return u
    }

    /// A folder's name to show ("Gist").
    static func name(_ location: String) -> String {
        (try? url(String(location.split(separator: "#").first ?? "")))?.lastPathComponent ?? "Your folder"
    }

    /// A folder's path on this device ("docs:Gist/P#People/Jess" → …/Documents/Gist/P/People/Jess),
    /// for Syncthing, which reaches folders by path; nil for one picked in Files.
    static func path(_ location: String) -> String? {
        let parts = location.split(separator: "#", maxSplits: 1).map(String.init)
        guard let base = parts.first, base.hasPrefix("docs:") || base.hasPrefix("/"), let u = try? url(base) else { return nil }
        guard parts.count == 2 else { return u.path }
        return parts[1].split(separator: "/").reduce(u) { $0.appendingPathComponent(String($1), isDirectory: true) }.path
    }

    /// Where a folder is, to show: "On My iPhone › Gist › Personal - crti", or its name.
    static func place(_ location: String) -> String {
        let base = String(location.split(separator: "#").first ?? "")
        if base.hasPrefix("docs:") {
            let device = UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : "iPhone"
            return (["On My \(device)"] + base.dropFirst(5).split(separator: "/").map(String.init)).joined(separator: " › ")
        }
        return name(location)
    }
}

/// The settings your devices keep in step, by Android's keys and formats (Store.SYNCED_SETTINGS):
/// the theme, each tab's view and sort, group order, folded groups, and your name for
/// connections. The pause after a tap isn't on the iPhone (iOS stops its own alarm), so it's
/// left to Android devices.
final class AppSettings: SyncedSettings {
    private let d: DBDefaults
    static let keys = ["theme", "view", "view.tasks", "view.backlog", "sort", "sort.tasks", "sort.backlog",
                       "groupOrder", "collapsedGroups", "linkName"]
    /// Called when a setting arrives from another device.
    var onTake: (() -> Void)?

    init(_ defaults: DBDefaults) { d = defaults }

    private var stamps: [String: Int] {
        get { d.decode([String: Int].self, forKey: "settingsAt") ?? [:] }
        set { d.encode(newValue, forKey: "settingsAt") }
    }

    /// The key a setting lives under here.
    private static func local(_ key: String) -> String {
        switch key {
        case "collapsedGroups": return "foldedGroups"
        default: return key
        }
    }

    private func value(_ key: String) -> JSON? {
        switch key {
        case "groupOrder":
            guard let a = d.stringArray(forKey: "groupOrder") else { return nil }
            return .string(a.joined(separator: "\n"))
        case "collapsedGroups":
            guard let a = d.stringArray(forKey: "foldedGroups") else { return nil }
            return .array(a.sorted().map { .string($0) })
        case "theme":
            return d.int(forKey: "theme").map { .int($0) }
        default:
            return d.string(forKey: Self.local(key)).map { .string($0) }
        }
    }

    /// [key] changed here (while syncing): stamp it so your other devices take it.
    func changed(_ key: String, tracking: Bool) {
        guard tracking, Self.keys.contains(key) else { return }
        var s = stamps
        s[key] = GistData.nowMs
        stamps = s
    }

    func synced() -> [String: (json: String, at: Int)] {
        var out: [String: (json: String, at: Int)] = [:]
        for (k, at) in stamps where Self.keys.contains(k) {
            if let v = value(k) { out[k] = (JSONText.string(v), at) }
        }
        return out
    }

    func take(_ key: String, json: String, at: Int) -> Bool {
        guard Self.keys.contains(key), at > (stamps[key] ?? 0), let v = try? JSONText.parse(json) else { return false }
        switch key {
        case "groupOrder":
            guard let s = v.stringValue else { return false }
            d.set(s.isEmpty ? [] : s.components(separatedBy: "\n"), forKey: "groupOrder")
        case "collapsedGroups":
            guard let a = v.arrayValue else { return false }
            d.set(a.compactMap { $0.stringValue }, forKey: "foldedGroups")
        case "theme":
            guard let t = v.intValue, (0...2).contains(t) else { return false }
            d.set(t, forKey: "theme")
        default:
            guard let s = v.stringValue else { return false }
            d.set(s, forKey: Self.local(key))
        }
        var st = stamps
        st[key] = at
        stamps = st
        onTake?()
        return true
    }

    func stampAll(now: Int) {
        var s = stamps
        for k in Self.keys where value(k) != nil { s[k] = now }
        stamps = s
    }
}

/// The parts of syncing, a profile's own: its Gist folder, connections and devices.
final class SyncParts {
    let folders: DBPrefs
    let settings: AppSettings
    let gistFolder: GistFolder
    let connections: Connections
    let devices: Devices
    let picture: AppPicture
    /// Comments, kept in step on your devices and with the people things are shared with.
    let comments: Comments
    /// Automatic connections' bookkeeping for this profile (the Syncthing is the app's one).
    let easy: EasyConnect

    init(profile: String, defaults: DBDefaults) {
        let open: (String) throws -> LinkFolder = { try FolderAccess.folder($0) }
        folders = syncPrefs("gist-folder", profile: profile)
        settings = AppSettings(defaults)
        gistFolder = GistFolder(prefs: folders, openFolder: open, profileId: profile,
                                profileName: { Profiles.name(AppDB.shared, profile) },
                                otherNames: {
                                    Set(Profiles.all(AppDB.shared).filter { $0.id != profile }
                                        .compactMap { syncPrefs("gist-folder", profile: $0.id).string("folderName") })
                                },
                                base: { FolderAccess.gistBase })
        connections = Connections(prefs: syncPrefs("gist-links", profile: profile), openFolder: open)
        easy = EasyConnect(prefs: syncPrefs("gist-easy", profile: profile),
                           setupRoot: FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
                               .appendingPathComponent("handshake", isDirectory: true))
        let media = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("backgrounds", isDirectory: true)
        devices = Devices(prefs: syncPrefs("gist-devices", profile: profile), openFolder: open, connections: connections,
                          mediaRoot: media, defaultName: UIDevice.current.name)
        picture = AppPicture(profile: profile)
        devices.settings = settings
        devices.picture = picture
        connections.picture = picture
        connections.sharedName = { defaults.string(forKey: "linkName") ?? "" }
        comments = Comments(db: AppDB.shared, profile: profile)
        devices.comments = comments
        connections.comments = comments
        comments.myName = { [connections, devices] in
            let n = connections.myName
            return n.isEmpty ? devices.name : n
        }
    }
}
