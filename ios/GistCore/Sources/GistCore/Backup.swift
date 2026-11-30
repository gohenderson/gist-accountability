import Foundation

/// Backup files (YAML), in the same format as the Android app's, so a backup from one phone
/// imports on the other (shared/backups holds samples both apps' tests import):
///
///   format: gist-backup
///   version: 6                    # 5 or 4 when nothing needs more (see version)
///   exportedAt: '2026-11-08T…'
///   checkins: [ … ]
///   entries:                      # history, only for check-ins exported with it
///     '2026-11-07':
///       <checkinId>:
///         '21:30': {s: answered, a: {soda: false}, early: false}
///   media:
///     <checkinId>: {photos: [<base64>, …], video: <base64>, voice: <base64>}
///   comments:                     # only for check-ins exported with their history
///     <checkinId>: [{id, text, name, mine, via, at, updatedAt}, …]
public enum Backup {
    public static let format = "gist-backup"
    /// 4: questions can take a typed answer (number or text), saved under "v".
    /// 5: one-time tasks ("task", "doneAt", "backlogAt"), "On a specific date" (days kind
    ///    "once" with a "date") and the pick-tasks step ("pickTasks"). Written only when a
    ///    check-in uses one, so other files stay readable by apps that read 4 (one that
    ///    doesn't know "once" would ring every day).
    /// 6: notes ("note", and "seeNote" on a check-in that points to one) and comments. Written
    ///    only when the backup has either, so an app that reads 5 doesn't show a note as a
    ///    check-in.
    public static let version = 6
    static let versionWithTasks = 5
    static let versionWithoutTasks = 4
    /// The oldest this version reads (3 has no typed answers, so nothing to convert).
    public static let minVersion = 3
    static let header = "Gist backup. Import it with Settings → Import backup… (you choose what to bring in).\n" +
        "You can edit check-ins here; times are \"HH:mm\", repeat kinds are daily / weekly / monthly / once (a task)."

    public struct Media: Equatable {
        public var photos: [Data]
        public var video: Data?
        public var voice: Data?

        public init(photos: [Data] = [], video: Data? = nil, voice: Data? = nil) {
            self.photos = photos
            self.video = video
            self.voice = voice
        }

        public var isEmpty: Bool { photos.isEmpty && video == nil && voice == nil }
    }

    /// A parsed backup file.
    public struct Contents: Equatable {
        public let checkins: [Checkin]
        /// day → check-in id → time → result
        public let entries: [String: [String: DayResults]]
        public let media: [String: Media]
        /// Check-in id → its comments (see [Comments.backup]).
        public var comments: [String: [JSONObject]] = [:]

        /// How many days of history the file has.
        public var days: Int { entries.count }

        /// [checkinId]'s history in the file.
        public func history(_ checkinId: String) -> History {
            var out: History = [:]
            for (day, byCheckin) in entries {
                if let slots = byCheckin[checkinId] { out[day] = slots }
            }
            return out
        }

        public func historyDays(_ checkinId: String) -> Int { history(checkinId).count }

        public func commentCount(_ checkinId: String) -> Int { comments[checkinId]?.count ?? 0 }
    }

    /// Export [checkinId], with its history or without.
    public struct ExportChoice: Equatable {
        public let checkinId: String
        public let withHistory: Bool
        public init(_ checkinId: String, withHistory: Bool) {
            self.checkinId = checkinId
            self.withHistory = withHistory
        }
    }

    /// What to do with a check-in from a backup.
    public enum Mode: Equatable {
        /// Not on this phone yet: add it.
        case new
        /// Overwrite your check-in's settings and media; keep its history (and add the file's).
        case update
        /// Swap your check-in for the file's, history included (yours is deleted).
        case replace
        /// Keep yours and add the file's as a separate check-in.
        case copy
    }

    /// Import the file's [checkinId] this way, with its history or without.
    public struct ImportChoice: Equatable {
        public let checkinId: String
        public let mode: Mode
        public let withHistory: Bool
        public init(_ checkinId: String, mode: Mode, withHistory: Bool) {
            self.checkinId = checkinId
            self.mode = mode
            self.withHistory = withHistory
        }
    }

    /// A check-in that was imported, and which of the file's check-ins it came from (whose
    /// media, if any, the app writes for it).
    public struct Imported: Equatable {
        public let checkin: Checkin
        public let sourceId: String
    }

    // MARK: Export

    /// [data]'s chosen check-ins (everything, with history, by default) as a backup file.
    /// [media] supplies a check-in's photos, video and voice clip.
    public static func export(_ data: GistData, choices: [ExportChoice]? = nil,
                              media: (Checkin) -> Media? = { _ in nil }, comments: Comments? = nil, now: Date = Date()) throws -> String {
        let chosen = Dictionary((choices ?? data.checkins.map { ExportChoice($0.id, withHistory: true) })
            .map { ($0.checkinId, $0) }, uniquingKeysWith: { a, _ in a })
        let checkins = data.checkins.filter { chosen[$0.id] != nil }
        var entries: [String: [String: DayResults]] = [:]
        for c in checkins where chosen[c.id]?.withHistory == true {
            for (day, slots) in data.history(c.id) { entries[day, default: [:]][c.id] = slots }
        }
        var mediaJSON = JSONObject()
        for c in checkins {
            guard let m = media(c), !m.isEmpty else { continue }
            var o = JSONObject()
            if !m.photos.isEmpty { o["photos"] = .array(m.photos.map { p -> JSON in .string(p.base64EncodedString()) }) }
            if let v = m.video { o["video"] = .string(v.base64EncodedString()) }
            if let v = m.voice { o["voice"] = .string(v.base64EncodedString()) }
            mediaJSON[c.id] = .object(o)
        }
        var commentsJSON = JSONObject()
        if let comments {
            for c in checkins where chosen[c.id]?.withHistory == true {
                let list = comments.backup(Comments.thread(of: c))
                if !list.isEmpty { commentsJSON[c.id] = .array(list.map { .object($0) }) }
            }
        }
        let v = !commentsJSON.pairs.isEmpty || checkins.contains { $0.note || $0.seeNote != nil } ? version
            : checkins.contains { needsVersion5($0) } ? versionWithTasks : versionWithoutTasks
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        var root = JSONObject([
            ("format", .string(format)),
            ("version", .int(v)),
            ("exportedAt", .string(iso.string(from: now))),
            ("checkins", .array(checkins.map { c -> JSON in c.json })),
            ("entries", .object(GistData.entriesJSON(entries))),
            ("media", .object(mediaJSON)),
        ])
        if !commentsJSON.pairs.isEmpty { root["comments"] = .object(commentsJSON) }
        return try YAMLCodec.dump(.object(root), header: header)
    }

    static func needsVersion5(_ c: Checkin) -> Bool {
        func once(_ r: Repeat?) -> Bool { r?.kind == Repeat.once }
        return c.task || once(c.repeat) || c.times.contains { once($0.days) } || c.events.contains { once($0.days) } ||
            c.steps.contains { $0.kind == StepConfig.pickTasks }
    }

    // MARK: Parse

    /// Reads and checks a backup without changing anything. Throws BackupError with a
    /// message to show.
    public static func parse(_ text: String) throws -> Contents {
        guard let root = try YAMLCodec.load(text).objectValue, root.string("format") == format else {
            throw BackupError("This isn't a Gist backup file.")
        }
        let v = root.int("version", 0)
        if v > version { throw BackupError("This backup is from a newer version of Gist. Update the app first.") }
        if v < minVersion { throw BackupError("This backup is from an older version of Gist that this one can't read.") }
        guard let arr = root.array("checkins") else { throw BackupError("The backup file is damaged: no check-ins.") }
        let checkins = try arr.map { (item: JSON) -> Checkin in
            guard let o = item.objectValue else { throw BackupError("The backup file is damaged: a check-in isn't readable.") }
            return try Checkin.from(o)
        }
        if Set(checkins.map { $0.id }).count != checkins.count {
            throw BackupError("The backup has duplicate check-ins.")
        }
        let entriesObject = root.object("entries") ?? JSONObject()
        for (_, d) in entriesObject.pairs where d.objectValue == nil {
            throw BackupError("The backup file is damaged: a day of history isn't readable.")
        }
        var media: [String: Media] = [:]
        for (id, mv) in (root.object("media") ?? JSONObject()).pairs {
            guard let m = mv.objectValue else { continue }
            let photos = try (m.array("photos") ?? []).map { try unb64($0.stringValue ?? "") }
            let video = m.string("video").isEmpty ? nil : try unb64(m.string("video"))
            let voice = m.string("voice").isEmpty ? nil : try unb64(m.string("voice"))
            media[id] = Media(photos: photos, video: video, voice: voice)
        }
        var comments: [String: [JSONObject]] = [:]
        for (id, list) in (root.object("comments") ?? JSONObject()).pairs {
            guard let items = list.arrayValue else { throw BackupError("The backup file is damaged: comments aren't readable.") }
            comments[id] = try items.map { item -> JSONObject in
                guard let o = item.objectValue else { throw BackupError("The backup file is damaged: a comment isn't readable.") }
                return o
            }
        }
        var contents = Contents(checkins: checkins, entries: GistData.entries(from: entriesObject), media: media)
        contents.comments = comments
        return contents
    }

    /// Your check-in that the file's [c] would update or replace: same id, else same name.
    public static func match(_ local: [Checkin], _ c: Checkin) -> Checkin? {
        local.first { $0.id == c.id } ?? local.first { $0.name.caseInsensitiveCompare(c.name) == .orderedSame }
    }

    // MARK: Import

    /// Applies [choices] to [data]. Returns what it wrote, so the app can store media and
    /// re-arm alarms. Check-ins not chosen, and yours not in the file, are left alone.
    @discardableResult
    public static func importing(_ contents: Contents, choices: [ImportChoice], into data: inout GistData,
                                 comments: Comments? = nil, newId: () -> String = Ids.new) -> [Imported] {
        var written: [Imported] = []
        var ids: [String: String] = [:] // the file's id → the one it got here
        for choice in choices {
            guard let src = contents.checkins.first(where: { $0.id == choice.checkinId }) else { continue }
            let list = data.checkins
            let local = match(list, src)
            let mode: Mode = (local == nil && choice.mode != .copy) ? .new : choice.mode
            let history = contents.history(src.id)
            var target = src
            switch mode {
            case .new, .copy:
                let idFree = !list.contains { $0.id == src.id }
                target.id = (mode == .new && idFree) ? src.id : newId()
                let names = Set(list.map { $0.name.lowercased() })
                if names.contains(src.name.lowercased()) {
                    let candidates = ["\(src.name) (imported)"] + (2...99).map { "\(src.name) (imported \($0))" }
                    target.name = candidates.first { !names.contains($0.lowercased()) } ?? src.name
                }
                data.checkins.append(target)
            case .update, .replace:
                target.id = local!.id
                data.update(target.id) { $0 = target }
            }
            switch mode {
            case .replace: data.putHistory(target.id, choice.withHistory ? history : [:], merge: false)
            case .update: if choice.withHistory { data.putHistory(target.id, history, merge: true) }
            default: if choice.withHistory { data.putHistory(target.id, history, merge: false) }
            }
            if choice.withHistory, let comments, let list = contents.comments[src.id] {
                let thread = Comments.thread(of: target)
                comments.restore(thread, list, keepIds: thread == Comments.thread(of: src))
            }
            written.append(Imported(checkin: target, sourceId: src.id))
            ids[src.id] = target.id
        }
        // A check-in that points to a note imported under another id points to it there.
        return written.map { w in
            guard let note = w.checkin.seeNote, let to = ids[note], to != note else { return w }
            var c = w.checkin
            c.seeNote = to
            data.update(c.id) { $0 = c }
            return Imported(checkin: c, sourceId: w.sourceId)
        }
    }

    static func unb64(_ s: String) throws -> Data {
        guard let d = Data(base64Encoded: s, options: .ignoreUnknownCharacters) else {
            throw BackupError("The backup file is damaged (bad photo or video data).")
        }
        return d
    }
}
