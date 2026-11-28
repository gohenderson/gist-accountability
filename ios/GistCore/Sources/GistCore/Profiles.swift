import Foundation

/// Profiles: entirely separate setups on one phone (say Personal and Work), each with its own
/// check-ins and tasks, answers, settings, Gist folder, connections and devices. You see one
/// at a time; every profile's alarms stay set, and ring whichever profile you're on.
/// The same rows as Android's `Profiles.kt` (the `profile` table, `currentProfile` state).
public struct Profile: Equatable, Hashable, Identifiable, Sendable {
    public let id: String
    public let name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
    }

    /// The letter shown without a picture: the name's first letter (or digit), capitalised.
    public var initial: String { Profiles.initial(name) }
    /// Its letter circle's color: an index into [Profiles.palette].
    public var colorIndex: Int { Profiles.colorIndex(id) }
    /// For accessibility identifiers and folder names ("default" for the first profile).
    public var key: String { id.isEmpty ? "default" : id }
}

public enum Profiles {
    public static let defaultId = GistDB.defaultProfile
    public static let defaultName = GistDB.defaultProfileName
    static let currentKey = "currentProfile"

    /// Every profile, the first one first.
    public static func all(_ db: GistDB) -> [Profile] {
        let list = db.query("SELECT id, name FROM profile ORDER BY position, rowid").map {
            Profile(id: $0.str("id"), name: $0.str("name"))
        }
        return list.contains { $0.id == defaultId } ? list : [Profile(id: defaultId, name: defaultName)] + list
    }

    public static func name(_ db: GistDB, _ id: String) -> String {
        all(db).first { $0.id == id }?.name ?? defaultName
    }

    /// The profile you're looking at.
    public static func current(_ db: GistDB) -> String {
        guard let id = db.state(currentKey), all(db).contains(where: { $0.id == id }) else { return defaultId }
        return id
    }

    public static func setCurrent(_ db: GistDB, _ id: String) {
        guard all(db).contains(where: { $0.id == id }) else { return }
        db.setState(currentKey, id)
    }

    /// A new, empty profile called [name] (empty: not the first-run examples).
    @discardableResult
    public static func add(_ db: GistDB, _ name: String) throws -> Profile {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let p = Profile(id: Ids.new() + Ids.new(), name: trimmed.isEmpty ? "Profile" : trimmed)
        try db.tx {
            let position = db.query("SELECT COALESCE(MAX(position), 0) + 1 AS p FROM profile").first?.int("p") ?? 1
            try db.exec("INSERT INTO profile (id, name, position) VALUES (?, ?, ?)", [.text(p.id), .text(p.name), .int(position)])
            try GistStore(db: db, profile: p.id).save(GistData(checkins: []))
        }
        return p
    }

    /// Renames [id] (a blank name changes nothing).
    public static func rename(_ db: GistDB, _ id: String, _ name: String) throws {
        let n = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !n.isEmpty else { return }
        try db.tx {
            let exists = !db.query("SELECT 1 FROM profile WHERE id = ?", [.text(id)]).isEmpty
            if exists {
                try db.exec("UPDATE profile SET name = ? WHERE id = ?", [.text(n), .text(id)])
            } else if id == defaultId {
                try db.exec("INSERT INTO profile (id, name, position) VALUES (?, ?, 0)", [.text(id), .text(n)])
            }
        }
    }

    /// Can [id] be deleted? Not the first profile, nor the one you're on.
    public static func canRemove(_ db: GistDB, _ id: String) -> Bool {
        id != defaultId && id != current(db) && all(db).contains { $0.id == id }
    }

    /// Deletes everything profile [id] kept in the database (see [canRemove]). The app takes
    /// its alarms, place watches and files away.
    @discardableResult
    public static func remove(_ db: GistDB, _ id: String) throws -> Bool {
        guard canRemove(db, id) else { return false }
        try db.tx {
            for t in GistDB.profileTables { try db.exec("DELETE FROM \(t) WHERE profile_id = ?", [.text(id)]) }
            try db.exec("DELETE FROM profile WHERE id = ?", [.text(id)])
            try db.exec("DELETE FROM app_state WHERE key = ?", [.text("started:\(id)")])
        }
        return true
    }

    // MARK: - Pictures and letters

    /// The letter shown without a picture: the name's first letter (or digit), capitalised.
    public static func initial(_ name: String) -> String {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "?" }
        let c = trimmed.first { $0.isLetter || $0.isNumber } ?? trimmed.first!
        return String(c).uppercased()
    }

    /// Letter circles' colors, as on Android (ProfilePicture.PALETTE), as RGB hex.
    public static let palette: [UInt32] = [0x1E7D5B, 0x3D6FB6, 0x8A4FB0, 0xC0573A, 0xB07A12, 0x2F8A99, 0xB04A7A]

    /// A steady color per profile: Java's String.hashCode, floor-mod the palette (so a
    /// profile has the same color on both platforms).
    public static func colorIndex(_ id: String) -> Int {
        let s = id.isEmpty ? "default" : id
        var h: Int32 = 0
        for u in s.utf16 { h = h &* 31 &+ Int32(u) }
        let n = Int32(palette.count)
        return Int(((h % n) + n) % n)
    }
}
