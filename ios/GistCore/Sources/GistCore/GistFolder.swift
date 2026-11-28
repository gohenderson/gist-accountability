import CryptoKit
import Foundation

/**
 A profile's folder in the Gist folder, as on Android (GistFolder.kt), holding every folder the
 profile syncs through.

     Gist/
       Personal - 7xq2/      one per profile ([folderName])
         My devices/         shared with your own devices
         People/
           Jess/             shared with Jess only, one folder per connection
       Work - k3f9/

 On the iPhone the Gist folder is in Gist's own Documents (On My iPhone → Gist in Files), made
 as needed; a folder picked in Files can stand in for the profile's folder instead (a sync
 app's, say). A folder in it is reached as "<profile folder>#People/Jess".
 */
public final class GistFolder {
    public static let devicesName = "My devices"
    public static let peopleName = "People"

    let prefs: SyncPrefs
    let openFolder: (String) throws -> LinkFolder
    /// The profile it's for, its name, and the folder names other profiles took.
    let profileId: String
    let profileName: () -> String
    let otherNames: () -> Set<String>
    /// Where the Gist folder is (nil: none, so a folder has to be picked).
    let base: () -> String?

    public init(prefs: SyncPrefs, openFolder: @escaping (String) throws -> LinkFolder, profileId: String = "",
                profileName: @escaping () -> String = { GistDB.defaultProfileName },
                otherNames: @escaping () -> Set<String> = { [] }, base: @escaping () -> String? = { nil }) {
        self.prefs = prefs
        self.openFolder = openFolder
        self.profileId = profileId
        self.profileName = profileName
        self.otherNames = otherNames
        self.base = base
    }

    /// This profile's folder: one picked in Files (or a test's), else its folder in the Gist folder.
    public var root: String? {
        get { picked ?? base().map { ($0.hasSuffix("/") ? $0 : $0 + "/") + folderName() } }
        set { picked = newValue }
    }

    /// A folder picked to use instead (nil: the one in the Gist folder).
    public var picked: String? {
        get { prefs.string("root") }
        set { prefs.set("root", newValue) }
    }

    /// This profile's folder name in the Gist folder: its name when first needed, made safe for
    /// a folder name, and a short code from the profile's id ("John - k3f9"), so two profiles
    /// never share a folder. It isn't renamed with the profile.
    public func folderName() -> String {
        if let n = prefs.string("folderName") { return n }
        let safe = Self.safeName(profileName())
        let base = safe.isEmpty ? "Profile" : safe
        let others = Set(otherNames().map { $0.lowercased() })
        let name = [4, 6, 8, 12].map { "\(base) - \(Self.code(profileId, $0))" }.first { !others.contains($0.lowercased()) }
            ?? "\(base) - \(Self.code(profileId, 16))"
        prefs.set("folderName", name)
        return name
    }

    /// The folder name kept, if it was made (others' are checked against it).
    public var keptFolderName: String? { prefs.string("folderName") }

    /// [length] lowercase letters and digits from profile [id] (always the same for it; as on Android).
    public static func code(_ id: String, _ length: Int) -> String {
        let alphabet = Array("abcdefghijkmnpqrstuvwxyz23456789") // no l, o, 0 or 1 to mix up
        let hash = Array(SHA256.hash(data: Data("gist-profile:\(id)".utf8)))
        return String((0..<length).map { alphabet[Int(hash[$0]) % alphabet.count] })
    }

    /// An invite scanned or typed whose folder hasn't arrived yet ("c:" or "d:" + its code).
    public var waiting: String? {
        get { prefs.string("waiting") }
        set {
            prefs.set("waiting", newValue)
            prefs.set("waitingConfirmed", nil)
        }
    }

    /// Whether the join [waiting] was confirmed (a manual one is, once its folder and the other
    /// side's preview in it have arrived and you said yes; never joined before).
    public var waitingConfirmed: Bool {
        get { prefs.string("waitingConfirmed") == "1" }
        set { prefs.set("waitingConfirmed", newValue ? "1" : nil) }
    }

    public static func at(_ root: String, _ sub: String) -> String { "\(root)#\(sub)" }

    public func location(_ sub: String) -> String? { root.map { Self.at($0, sub) } }

    /// Where your devices sync.
    public func devices() -> String? { location(Self.devicesName) }

    /// The folders under People: name → location.
    public func people() -> [String: String] {
        guard let r = root, let f = try? openFolder(r) else { return [:] }
        var out: [String: String] = [:]
        for n in f.names(Self.peopleName) where (try? LinkPath.parts(n))?.count == 1 {
            out[n] = Self.at(r, "\(Self.peopleName)/\(n)")
        }
        return out
    }

    /// A new folder under People for a connection with [person] (Jess, Jess 2…): its location.
    public func newPerson(_ person: String) -> String? {
        guard let r = root else { return nil }
        let base = Self.safeName(person).isEmpty ? "Someone" : Self.safeName(person)
        let taken = Set(((try? openFolder(r))?.names(Self.peopleName) ?? []).map { $0.lowercased() })
        var n = 1
        while taken.contains((n == 1 ? base : "\(base) \(n)").lowercased()) { n += 1 }
        return Self.at(r, "\(Self.peopleName)/\(n == 1 ? base : "\(base) \(n)")")
    }

    /// A person's name as a folder name: letters, digits, spaces, dots, dashes, underscores.
    public static func safeName(_ name: String) -> String {
        let mapped = String(name.map { ch -> Character in
            (ch.isASCII && (ch.isLetter || ch.isNumber)) || " ._-".contains(ch) ? ch : " "
        })
        let collapsed = mapped.split(separator: " ", omittingEmptySubsequences: true).joined(separator: " ")
        let trimmed = collapsed.drop { " ._-".contains($0) }
        return String(String(trimmed).prefix(40)).trimmingCharacters(in: .whitespaces)
    }
}
