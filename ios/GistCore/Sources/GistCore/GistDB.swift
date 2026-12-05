import Foundation
import SQLite3

/// Gist's database: one SQLite file (gist.db) for every profile, the same tables as Android's
/// (Db.kt; both are checked against shared/db/schema.sql). Each table's rows carry their
/// profile's id ("" for the first profile).
///
/// - Check-ins and tasks are rows, with their triggers, steps, questions and who they're shared
///   with in their own tables (deleted with the check-in).
/// - Results are a row per check-in, day and time, with a row per answer. They aren't tied to the
///   check-in: history can arrive from your other devices before the check-in does.
/// - Settings and the bookkeeping for syncing are typed key-value rows ([setting], read through
///   [DBPrefs] and [DBDefaults]); device-wide values are in app_state ([state]).
public final class GistDB {
    public static let fileName = "gist.db"
    public static let version = 4
    /// The first profile's id, and its name.
    public static let defaultProfile = ""
    public static let defaultProfileName = "Personal"

    /// A value to bind or read.
    public enum Value: Equatable {
        case null
        case int(Int)
        case double(Double)
        case text(String)

        public static func of(_ s: String?) -> Value { s.map { .text($0) } ?? .null }
        public static func of(_ i: Int?) -> Value { i.map { .int($0) } ?? .null }
        public static func of(_ b: Bool) -> Value { .int(b ? 1 : 0) }
    }

    /// A row read: its columns by name.
    public struct Row {
        let values: [String: Value]
        public func str(_ c: String) -> String { strOrNil(c) ?? "" }
        public func strOrNil(_ c: String) -> String? {
            switch values[c] {
            case .text(let s): return s
            case .int(let i): return String(i)
            case .double(let d): return String(d)
            default: return nil
            }
        }
        public func int(_ c: String) -> Int { intOrNil(c) ?? 0 }
        public func intOrNil(_ c: String) -> Int? {
            switch values[c] {
            case .int(let i): return i
            case .double(let d): return Int(d)
            case .text(let s): return Int(s)
            default: return nil
            }
        }
        public func double(_ c: String) -> Double {
            switch values[c] {
            case .double(let d): return d
            case .int(let i): return Double(i)
            case .text(let s): return Double(s) ?? 0
            default: return 0
            }
        }
        public func bool(_ c: String) -> Bool { int(c) != 0 }
    }

    public struct Failure: Error, CustomStringConvertible {
        public let description: String
    }

    private var db: OpaquePointer?
    private let lock = NSRecursiveLock()
    private var depth = 0
    public let path: String

    /// Opens (or makes) the database at [path].
    public init(path: String) throws {
        self.path = path
        guard sqlite3_open_v2(path, &db, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX, nil) == SQLITE_OK else {
            let msg = db.map { String(cString: sqlite3_errmsg($0)) } ?? "can't open"
            sqlite3_close(db)
            throw Failure(description: "Couldn't open \(path): \(msg)")
        }
        try exec("PRAGMA foreign_keys = ON")
        _ = query("PRAGMA journal_mode = WAL")
        let v = query("PRAGMA user_version").first?.int("user_version") ?? 0
        if v == 0 {
            try tx {
                for s in Self.schema { try exec(s) }
                try exec("INSERT INTO profile (id, name, position) VALUES (?, ?, 0)",
                         [.text(Self.defaultProfile), .text(Self.defaultProfileName)])
                try exec("PRAGMA user_version = \(Self.version)")
            }
        } else if v < Self.version {
            try tx {
                // Version 2: notes ("is_note") and a check-in's note ("note_id").
                if v < 2 {
                    try exec("ALTER TABLE checkin ADD COLUMN is_note INTEGER NOT NULL DEFAULT 0")
                    try exec("ALTER TABLE checkin ADD COLUMN note_id TEXT")
                }
                // Version 3: comments.
                if v < 3 { for s in Self.comments { try exec(s) } }
                // Version 4: effects the app still has to carry out.
                if v < 4 { for s in Self.effects { try exec(s) } }
                try exec("PRAGMA user_version = \(Self.version)")
            }
        }
    }

    /// The database in Application Support (made the first time).
    public static func inAppSupport() throws -> GistDB {
        let dir = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        return try GistDB(path: dir.appendingPathComponent(fileName).path)
    }

    deinit { sqlite3_close(db) }

    // MARK: - Statements

    private static let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

    private func prepare(_ sql: String, _ args: [Value]) throws -> OpaquePointer {
        var st: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &st, nil) == SQLITE_OK, let st else {
            throw Failure(description: "\(String(cString: sqlite3_errmsg(db))) in \(sql)")
        }
        for (i, a) in args.enumerated() {
            let n = Int32(i + 1)
            switch a {
            case .null: sqlite3_bind_null(st, n)
            case .int(let v): sqlite3_bind_int64(st, n, sqlite3_int64(v))
            case .double(let v): sqlite3_bind_double(st, n, v)
            case .text(let v): sqlite3_bind_text(st, n, v, -1, Self.transient)
            }
        }
        return st
    }

    /// Runs one statement.
    public func exec(_ sql: String, _ args: [Value] = []) throws {
        lock.lock()
        defer { lock.unlock() }
        let st = try prepare(sql, args)
        defer { sqlite3_finalize(st) }
        let rc = sqlite3_step(st)
        guard rc == SQLITE_DONE || rc == SQLITE_ROW else {
            throw Failure(description: "\(String(cString: sqlite3_errmsg(db))) in \(sql)")
        }
    }

    /// The rows of a query (none if it fails).
    public func query(_ sql: String, _ args: [Value] = []) -> [Row] {
        lock.lock()
        defer { lock.unlock() }
        guard let st = try? prepare(sql, args) else { return [] }
        defer { sqlite3_finalize(st) }
        var out: [Row] = []
        while sqlite3_step(st) == SQLITE_ROW {
            var values: [String: Value] = [:]
            for i in 0..<sqlite3_column_count(st) {
                let name = String(cString: sqlite3_column_name(st, i))
                switch sqlite3_column_type(st, i) {
                case SQLITE_INTEGER: values[name] = .int(Int(sqlite3_column_int64(st, i)))
                case SQLITE_FLOAT: values[name] = .double(sqlite3_column_double(st, i))
                case SQLITE_NULL: values[name] = .null
                default: values[name] = .text(String(cString: sqlite3_column_text(st, i)))
                }
            }
            out.append(Row(values: values))
        }
        return out
    }

    /// Runs [body] in a transaction; nested calls join the outer one. Rolled back if it throws.
    @discardableResult
    public func tx<T>(_ body: () throws -> T) throws -> T {
        lock.lock()
        defer { lock.unlock() }
        if depth > 0 {
            depth += 1
            defer { depth -= 1 }
            return try body()
        }
        try exec("BEGIN IMMEDIATE")
        depth = 1
        do {
            let r = try body()
            depth = 0
            try exec("COMMIT")
            return r
        } catch {
            depth = 0
            try? exec("ROLLBACK")
            throw error
        }
    }

    // MARK: - Device-wide values

    /// A device-wide value (which profile you're on, say).
    public func state(_ key: String) -> String? {
        query("SELECT value FROM app_state WHERE key = ?", [.text(key)]).first?.strOrNil("value")
    }

    public func setState(_ key: String, _ value: String?) {
        if let value {
            try? exec("INSERT OR REPLACE INTO app_state (key, value) VALUES (?, ?)", [.text(key), .text(value)])
        } else {
            try? exec("DELETE FROM app_state WHERE key = ?", [.text(key)])
        }
    }

    // MARK: - Settings rows

    /// Setting [key] of [ns] in [profile]: its type and text, or nil.
    public func setting(_ profile: String, _ ns: String, _ key: String) -> (type: String, value: String?)? {
        query("SELECT type, value FROM setting WHERE profile_id = ? AND ns = ? AND key = ?", [.text(profile), .text(ns), .text(key)])
            .first.map { ($0.str("type"), $0.strOrNil("value")) }
    }

    public func setSetting(_ profile: String, _ ns: String, _ key: String, type: String, _ value: String?) {
        if let value {
            try? exec("INSERT OR REPLACE INTO setting (profile_id, ns, key, type, value) VALUES (?, ?, ?, ?, ?)",
                      [.text(profile), .text(ns), .text(key), .text(type), .text(value)])
        } else {
            try? exec("DELETE FROM setting WHERE profile_id = ? AND ns = ? AND key = ?", [.text(profile), .text(ns), .text(key)])
        }
    }

    /// Forgets every setting of [ns] in [profile].
    public func clearSettings(_ profile: String, _ ns: String) {
        try? exec("DELETE FROM setting WHERE profile_id = ? AND ns = ?", [.text(profile), .text(ns)])
    }

    // MARK: - Schema

    /// The tables, as in shared/db/schema.sql (and Android's Db.SCHEMA).
    public static let schema: [String] = [
        """
        CREATE TABLE profile (
            id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            position INTEGER NOT NULL)
        """,
        """
        CREATE TABLE app_state (
            key TEXT PRIMARY KEY,
            value TEXT)
        """,
        """
        CREATE TABLE setting (
            profile_id TEXT NOT NULL,
            ns TEXT NOT NULL,
            key TEXT NOT NULL,
            type TEXT NOT NULL,
            value TEXT,
            PRIMARY KEY (profile_id, ns, key))
        """,
        """
        CREATE TABLE checkin (
            profile_id TEXT NOT NULL,
            id TEXT NOT NULL,
            position INTEGER NOT NULL,
            kind TEXT NOT NULL CHECK (kind IN ('checkin', 'task')),
            name TEXT NOT NULL,
            description TEXT NOT NULL DEFAULT '',
            category TEXT NOT NULL DEFAULT '',
            enabled INTEGER NOT NULL,
            about_yesterday INTEGER NOT NULL,
            commitment TEXT NOT NULL,
            alert TEXT NOT NULL CHECK (alert IN ('sound', 'vibrate', 'quiet')),
            sound_uri TEXT,
            sound_title TEXT NOT NULL DEFAULT '',
            snooze_minutes INTEGER NOT NULL,
            voice_source TEXT NOT NULL,
            voice_text TEXT NOT NULL DEFAULT '',
            voice_headphones_only INTEGER NOT NULL,
            repeat_kind TEXT NOT NULL,
            repeat_days INTEGER NOT NULL DEFAULT 0,
            repeat_date TEXT,
            background_kind TEXT NOT NULL,
            background_interval_sec INTEGER NOT NULL,
            background_caption TEXT NOT NULL DEFAULT '',
            time_commitment TEXT NOT NULL DEFAULT '',
            follows_up_id TEXT,
            assignee TEXT NOT NULL DEFAULT '',
            done_at INTEGER,
            done_by TEXT,
            backlog_at INTEGER,
            linked_from TEXT,
            linked_assignee TEXT NOT NULL DEFAULT '',
            linked_gone INTEGER NOT NULL DEFAULT 0,
            linked_done_at INTEGER,
            updated_at INTEGER,
            is_note INTEGER NOT NULL DEFAULT 0,
            note_id TEXT,
            PRIMARY KEY (profile_id, id))
        """,
        """
        CREATE TABLE checkin_trigger (
            profile_id TEXT NOT NULL,
            checkin_id TEXT NOT NULL,
            position INTEGER NOT NULL,
            kind TEXT NOT NULL,
            hour INTEGER,
            minute INTEGER,
            repeat_kind TEXT,
            repeat_days INTEGER,
            repeat_date TEXT,
            where_mode TEXT NOT NULL,
            place_name TEXT,
            place_lat REAL,
            place_lon REAL,
            place_radius_m INTEGER,
            window_start_min INTEGER,
            window_end_min INTEGER,
            once_per_day INTEGER NOT NULL,
            min_run_minutes INTEGER NOT NULL,
            PRIMARY KEY (profile_id, checkin_id, position),
            FOREIGN KEY (profile_id, checkin_id) REFERENCES checkin (profile_id, id) ON DELETE CASCADE)
        """,
        """
        CREATE TABLE step (
            profile_id TEXT NOT NULL,
            checkin_id TEXT NOT NULL,
            position INTEGER NOT NULL,
            id TEXT NOT NULL,
            kind TEXT NOT NULL,
            math_count INTEGER NOT NULL,
            math_level INTEGER NOT NULL,
            scan_code TEXT,
            scan_label TEXT NOT NULL DEFAULT '',
            pick_count INTEGER NOT NULL,
            PRIMARY KEY (profile_id, checkin_id, position),
            FOREIGN KEY (profile_id, checkin_id) REFERENCES checkin (profile_id, id) ON DELETE CASCADE)
        """,
        """
        CREATE TABLE question (
            profile_id TEXT NOT NULL,
            checkin_id TEXT NOT NULL,
            step_position INTEGER NOT NULL,
            position INTEGER NOT NULL,
            id TEXT NOT NULL,
            text TEXT NOT NULL,
            type TEXT NOT NULL,
            yes_is_good INTEGER NOT NULL,
            PRIMARY KEY (profile_id, checkin_id, step_position, position),
            FOREIGN KEY (profile_id, checkin_id, step_position) REFERENCES step (profile_id, checkin_id, position) ON DELETE CASCADE)
        """,
        """
        CREATE TABLE checkin_share (
            profile_id TEXT NOT NULL,
            checkin_id TEXT NOT NULL,
            connection_id TEXT NOT NULL,
            PRIMARY KEY (profile_id, checkin_id, connection_id),
            FOREIGN KEY (profile_id, checkin_id) REFERENCES checkin (profile_id, id) ON DELETE CASCADE)
        """,
        """
        CREATE TABLE slot_result (
            profile_id TEXT NOT NULL,
            checkin_id TEXT NOT NULL,
            day TEXT NOT NULL,
            time TEXT NOT NULL,
            status TEXT NOT NULL,
            early INTEGER NOT NULL DEFAULT 0,
            soft INTEGER NOT NULL DEFAULT 0,
            rang_at INTEGER,
            took_start_s INTEGER,
            took_steps_s INTEGER,
            changed_at INTEGER,
            extra TEXT,
            PRIMARY KEY (profile_id, checkin_id, day, time))
        """,
        "CREATE INDEX slot_result_day ON slot_result (profile_id, day)",
        """
        CREATE TABLE answer (
            profile_id TEXT NOT NULL,
            checkin_id TEXT NOT NULL,
            day TEXT NOT NULL,
            time TEXT NOT NULL,
            question_id TEXT NOT NULL,
            yes_no INTEGER,
            value TEXT,
            PRIMARY KEY (profile_id, checkin_id, day, time, question_id),
            FOREIGN KEY (profile_id, checkin_id, day, time) REFERENCES slot_result (profile_id, checkin_id, day, time) ON DELETE CASCADE)
        """,
        """
        CREATE TABLE pending (
            profile_id TEXT NOT NULL,
            seq INTEGER NOT NULL,
            checkin_id TEXT NOT NULL,
            day TEXT NOT NULL,
            time TEXT NOT NULL,
            practice INTEGER NOT NULL,
            PRIMARY KEY (profile_id, checkin_id, day, time, practice))
        """,
        """
        CREATE TABLE deleted_item (
            profile_id TEXT NOT NULL,
            item_id TEXT NOT NULL,
            deleted_at INTEGER NOT NULL,
            PRIMARY KEY (profile_id, item_id))
        """,
    ] + comments + effects

    /// Comments on check-ins, tasks and notes (Comments.swift): not tied to them, like results.
    public static let comments: [String] = [
        """
        CREATE TABLE comment (
            profile_id TEXT NOT NULL,
            id TEXT NOT NULL,
            thread TEXT NOT NULL,
            text TEXT NOT NULL,
            author_name TEXT NOT NULL DEFAULT '',
            mine INTEGER NOT NULL,
            via TEXT NOT NULL DEFAULT '',
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0,
            got_at INTEGER NOT NULL,
            PRIMARY KEY (profile_id, id))
        """,
        "CREATE INDEX comment_thread ON comment (profile_id, thread)",
    ]

    /// Effects a command asked for that the app hasn't carried out yet (shared/core CONTRACT.md,
    /// "Effects"): one row per thing to bring up to date.
    public static let effects: [String] = [
        """
        CREATE TABLE pending_effect (
            profile_id TEXT NOT NULL,
            kind TEXT NOT NULL,
            key TEXT NOT NULL,
            seq INTEGER NOT NULL,
            payload TEXT NOT NULL DEFAULT '',
            created_at INTEGER NOT NULL,
            failures INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (profile_id, kind, key))
        """,
    ]

    /// The tables with a profile_id column (child rows go with their parents).
    public static let profileTables = ["checkin", "slot_result", "pending", "deleted_item", "setting", "comment", "pending_effect"]
}
