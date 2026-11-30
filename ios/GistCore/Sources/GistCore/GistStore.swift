import Foundation

/// A profile's check-ins, results, waiting list and sync bookkeeping in [GistDB], as rows (the
/// same as Android's StoreTables.kt). The app reads it all once ([load]) and saves what changed
/// ([save]).
public final class GistStore {
    public let db: GistDB
    public let profile: String

    /// What was last read or saved, so a save only writes what changed.
    private var saved: GistData?
    private var savedPending: [Pending]?

    public init(db: GistDB, profile: String = GistDB.defaultProfile) {
        self.db = db
        self.profile = profile
    }

    private var p: GistDB.Value { .text(profile) }

    // MARK: - Everything

    /// The profile's data. A new profile (nothing saved yet) gets [fresh].
    public func load(fresh: () -> GistData = { GistData() }) -> GistData {
        guard db.state(started) != nil else {
            let d = fresh()
            try? save(d)
            return d
        }
        var d = GistData(checkins: readCheckins(), results: readResults()) // init: nothing gets stamped
        d.deleted = readDeleted()
        d.orderAt = Int(db.setting(profile, Self.ns, "orderAt")?.value ?? "") ?? 0
        saved = d
        return d
    }

    /// Set once this profile has been saved (so a list you emptied stays empty).
    private var started: String { "started:\(profile)" }

    /// Saves [data]: the check-ins if they changed, results that changed, and the rest.
    public func save(_ data: GistData) throws {
        try db.tx {
            if saved?.checkins != data.checkins {
                try writeCheckins(data.checkins)
                // Deleted: its comments go too.
                let gone = Set((saved?.checkins ?? []).map { $0.id }).subtracting(data.checkins.map { $0.id })
                for id in gone { try db.exec("DELETE FROM comment WHERE profile_id = ? AND thread = ?", [p, .text(id)]) }
            }
            try writeResults(from: saved?.results ?? [:], to: data.results)
            if saved?.deleted != data.deleted { try writeDeleted(data.deleted) }
            if saved?.orderAt != data.orderAt {
                db.setSetting(profile, Self.ns, "orderAt", type: "l", data.orderAt > 0 ? String(data.orderAt) : nil)
            }
            if saved == nil { db.setState(started, "1") }
        }
        saved = data
    }

    /// The settings namespace Android's Store keeps (its preferences file was "gist").
    public static let ns = "gist"

    // MARK: - Check-ins

    private func writeCheckins(_ list: [Checkin]) throws {
        try db.exec("DELETE FROM checkin WHERE profile_id = ?", [p]) // their triggers, steps, questions and shares go too
        for (i, c) in list.enumerated() { try insert(i, c) }
    }

    private func insert(_ position: Int, _ c: Checkin) throws {
        let alert: String, sound: String?
        switch c.soundUri {
        case Checkin.silent: (alert, sound) = ("vibrate", nil)
        case Checkin.quiet: (alert, sound) = ("quiet", nil)
        default: (alert, sound) = ("sound", c.soundUri)
        }
        let r = Self.repeatColumns(c.repeat)
        try db.exec("""
            INSERT INTO checkin (profile_id, id, position, kind, name, description, category, enabled, about_yesterday,
                commitment, alert, sound_uri, sound_title, snooze_minutes, voice_source, voice_text, voice_headphones_only,
                repeat_kind, repeat_days, repeat_date, background_kind, background_interval_sec, background_caption,
                time_commitment, follows_up_id, assignee, done_at, done_by, backlog_at, linked_from, linked_assignee,
                linked_gone, linked_done_at, updated_at, is_note, note_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, [p, .text(c.id), .int(position), .text(c.task ? "task" : "checkin"), .text(c.name), .text(c.description),
                  .text(c.category), .of(c.enabled), .of(c.aboutYesterday), .text(c.commitment), .text(alert), .of(sound),
                  .text(c.soundTitle), .int(c.snoozeMinutes), .text(c.voiceSource), .text(c.voiceText),
                  .of(c.voiceHeadphonesOnly), r.kind, r.days, r.date, .text(c.background.kind),
                  .int(c.background.intervalSec), .text(c.background.caption), .text(c.timeCommitment), .of(c.followsUp),
                  .text(c.assignee), .of(c.doneAt), .of(c.doneBy), .of(c.backlogAt), .of(c.linkedFrom),
                  .text(c.linkedAssignee), .of(c.linkedGone), .of(c.linkedDoneAt), .of(c.updatedAt), .of(c.note), .of(c.seeNote)])
        var t = 0
        let triggerSQL = """
            INSERT INTO checkin_trigger (profile_id, checkin_id, position, kind, hour, minute, repeat_kind, repeat_days,
                repeat_date, where_mode, place_name, place_lat, place_lon, place_radius_m, window_start_min, window_end_min,
                once_per_day, min_run_minutes)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """
        for time in c.times {
            let r = time.days.map(Self.repeatColumns) ?? (.null, .null, .null)
            try db.exec(triggerSQL, [p, .text(c.id), .int(t), .text(Trigger.time), .int(time.hour), .int(time.minute),
                                     r.kind, r.days, r.date, .text(time.where)] + Self.placeColumns(time.place)
                        + [.null, .null, .of(true), .int(0)])
            t += 1
        }
        for e in c.events {
            let r = Self.repeatColumns(e.days)
            try db.exec(triggerSQL, [p, .text(c.id), .int(t), .text(e.kind), .null, .null, r.kind, r.days, r.date,
                                     .text(e.where)] + Self.placeColumns(e.place)
                        + [.of(e.windowStart?.minutesOfDay), .of(e.windowEnd?.minutesOfDay), .of(e.oncePerDay), .int(e.minRunMinutes)])
            t += 1
        }
        for (si, s) in c.steps.enumerated() {
            try db.exec("""
                INSERT INTO step (profile_id, checkin_id, position, id, kind, math_count, math_level, scan_code, scan_label, pick_count)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, [p, .text(c.id), .int(si), .text(s.id), .text(s.kind), .int(s.mathCount), .int(s.mathLevel),
                      .of(s.scanCode), .text(s.scanLabel), .int(s.pickCount)])
            for (qi, q) in s.questions.enumerated() {
                try db.exec("""
                    INSERT INTO question (profile_id, checkin_id, step_position, position, id, text, type, yes_is_good)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, [p, .text(c.id), .int(si), .int(qi), .text(q.id), .text(q.text), .text(q.type), .of(q.yesIsGood)])
            }
        }
        for link in c.sharedWith.sorted() {
            try db.exec("INSERT INTO checkin_share (profile_id, checkin_id, connection_id) VALUES (?, ?, ?)",
                        [p, .text(c.id), .text(link)])
        }
    }

    private static func placeColumns(_ place: Place?) -> [GistDB.Value] {
        guard let place else { return [.null, .null, .null, .null] }
        return [.text(place.name), .double(place.lat), .double(place.lon), .int(place.radiusM)]
    }

    /// A repeat as its kind, its days as bits (bit 0: the last day of the month) and its date.
    static func repeatColumns(_ r: Repeat) -> (kind: GistDB.Value, days: GistDB.Value, date: GistDB.Value) {
        let bits = r.days.reduce(0) { $0 | (1 << ($1 == Repeat.lastDay ? 0 : $1)) }
        return (.text(r.kind), .int(bits), .of(r.date))
    }

    static func repeatOf(_ kind: String?, _ bits: Int?, _ date: String?) -> Repeat? {
        guard let kind else { return nil }
        let b = bits ?? 0
        let days = Set((0...31).filter { b & (1 << $0) != 0 }.map { $0 == 0 ? Repeat.lastDay : $0 })
        return Repeat(kind, days, date: date)
    }

    private static func minutes(_ m: Int?) -> AlarmTime? { m.map { AlarmTime($0 / 60, $0 % 60) } }

    private func readCheckins() -> [Checkin] {
        var shares: [String: Set<String>] = [:]
        for r in db.query("SELECT checkin_id, connection_id FROM checkin_share WHERE profile_id = ?", [p]) {
            shares[r.str("checkin_id"), default: []].insert(r.str("connection_id"))
        }
        var questions: [String: [Question]] = [:]
        for r in db.query("SELECT * FROM question WHERE profile_id = ? ORDER BY checkin_id, step_position, position", [p]) {
            questions["\(r.str("checkin_id"))|\(r.int("step_position"))", default: []]
                .append(Question(id: r.str("id"), text: r.str("text"), yesIsGood: r.bool("yes_is_good"), type: r.str("type")))
        }
        var steps: [String: [StepConfig]] = [:]
        for r in db.query("SELECT * FROM step WHERE profile_id = ? ORDER BY checkin_id, position", [p]) {
            let id = r.str("checkin_id")
            steps[id, default: []].append(StepConfig(
                id: r.str("id"), kind: r.str("kind"), mathCount: r.int("math_count"), mathLevel: r.int("math_level"),
                scanCode: r.strOrNil("scan_code"), scanLabel: r.str("scan_label"),
                questions: questions["\(id)|\(r.int("position"))"] ?? [], pickCount: r.int("pick_count")))
        }
        var times: [String: [AlarmTime]] = [:]
        var events: [String: [Trigger]] = [:]
        for r in db.query("SELECT * FROM checkin_trigger WHERE profile_id = ? ORDER BY checkin_id, position", [p]) {
            let id = r.str("checkin_id")
            let place = r.intOrNil("place_radius_m").map {
                Place(name: r.strOrNil("place_name") ?? "Place", lat: r.double("place_lat"), lon: r.double("place_lon"), radiusM: $0)
            }
            let days = Self.repeatOf(r.strOrNil("repeat_kind"), r.intOrNil("repeat_days"), r.strOrNil("repeat_date"))
            let kind = r.str("kind")
            if kind == Trigger.time {
                times[id, default: []].append(AlarmTime(r.int("hour"), r.int("minute"), days: days, where: r.str("where_mode"), place: place))
            } else {
                events[id, default: []].append(Trigger(
                    kind: kind, place: place, where: r.str("where_mode"),
                    windowStart: Self.minutes(r.intOrNil("window_start_min")), windowEnd: Self.minutes(r.intOrNil("window_end_min")),
                    oncePerDay: r.bool("once_per_day"), minRunMinutes: r.int("min_run_minutes"), days: days ?? .everyDay))
            }
        }
        return db.query("SELECT * FROM checkin WHERE profile_id = ? ORDER BY position", [p]).map { r in
            let id = r.str("id")
            var c = Checkin(
                id: id, name: r.str("name"), times: times[id] ?? [],
                repeat: Self.repeatOf(r.str("repeat_kind"), r.int("repeat_days"), r.strOrNil("repeat_date")) ?? .everyDay,
                enabled: r.bool("enabled"), aboutYesterday: r.bool("about_yesterday"), steps: steps[id] ?? [],
                soundUri: { switch r.str("alert") {
                    case "vibrate": return Checkin.silent
                    case "quiet": return Checkin.quiet
                    default: return r.strOrNil("sound_uri")
                } }(),
                soundTitle: r.str("sound_title"),
                background: Background(kind: r.str("background_kind"), intervalSec: r.int("background_interval_sec"),
                                       caption: r.str("background_caption")),
                events: events[id] ?? [], category: r.str("category"), commitment: r.str("commitment"),
                snoozeMinutes: r.int("snooze_minutes"), voiceSource: r.str("voice_source"), voiceText: r.str("voice_text"),
                voiceHeadphonesOnly: r.bool("voice_headphones_only"), task: r.str("kind") == "task",
                doneAt: r.intOrNil("done_at"), backlogAt: r.intOrNil("backlog_at"), description: r.str("description"),
                timeCommitment: r.str("time_commitment"), followsUp: r.strOrNil("follows_up_id"))
            c.sharedWith = shares[id] ?? []
            c.assignee = r.str("assignee")
            c.doneBy = r.strOrNil("done_by")
            c.linkedFrom = r.strOrNil("linked_from")
            c.linkedAssignee = r.str("linked_assignee")
            c.linkedGone = r.bool("linked_gone")
            c.linkedDoneAt = r.intOrNil("linked_done_at")
            c.updatedAt = r.intOrNil("updated_at")
            c.note = r.bool("is_note")
            c.seeNote = r.strOrNil("note_id")
            return c
        }
    }

    // MARK: - Results

    private func writeResults(from old: [String: [String: DayResults]], to new: [String: [String: DayResults]]) throws {
        // Gone: deleted (their answers with them).
        for (day, byId) in old {
            for (id, slots) in byId {
                for time in slots.keys where new[day]?[id]?[time] == nil {
                    try db.exec("DELETE FROM slot_result WHERE profile_id = ? AND checkin_id = ? AND day = ? AND time = ?",
                                [p, .text(id), .text(day), .text(time)])
                }
            }
        }
        // New or changed.
        for (day, byId) in new {
            for (id, slots) in byId {
                for (time, r) in slots where old[day]?[id]?[time] != r { try put(id, day, time, r) }
            }
        }
    }

    private func put(_ id: String, _ day: String, _ time: String, _ r: SlotResult) throws {
        let key: [GistDB.Value] = [p, .text(id), .text(day), .text(time)]
        try db.exec("DELETE FROM slot_result WHERE profile_id = ? AND checkin_id = ? AND day = ? AND time = ?", key)
        try db.exec("""
            INSERT INTO slot_result (profile_id, checkin_id, day, time, status, early, soft, rang_at, took_start_s,
                took_steps_s, changed_at, extra)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)
            """, key + [.text(r.status), .of(r.early), .of(r.soft), .of(r.rangAt), .of(r.took?.start),
                        .of(r.took?.steps), .of(r.w)])
        for q in Set(r.answers.keys).union(r.values.keys).sorted() {
            try db.exec("""
                INSERT INTO answer (profile_id, checkin_id, day, time, question_id, yes_no, value) VALUES (?, ?, ?, ?, ?, ?, ?)
                """, key + [.text(q), r.answers[q].map { GistDB.Value.of($0) } ?? .null, .of(r.values[q])])
        }
    }

    private func readResults() -> [String: [String: DayResults]] {
        var answers: [String: [String: Bool]] = [:]
        var values: [String: [String: String]] = [:]
        for r in db.query("SELECT * FROM answer WHERE profile_id = ?", [p]) {
            let k = "\(r.str("checkin_id"))|\(r.str("day"))|\(r.str("time"))"
            if let yn = r.intOrNil("yes_no") { answers[k, default: [:]][r.str("question_id")] = yn != 0 }
            if let v = r.strOrNil("value") { values[k, default: [:]][r.str("question_id")] = v }
        }
        var out: [String: [String: DayResults]] = [:]
        for r in db.query("SELECT * FROM slot_result WHERE profile_id = ?", [p]) {
            let (id, day, time) = (r.str("checkin_id"), r.str("day"), r.str("time"))
            let k = "\(id)|\(day)|\(time)"
            var s = SlotResult(r.str("status"), answers: answers[k] ?? [:], early: r.bool("early"), soft: r.bool("soft"),
                               values: values[k] ?? [:], rangAt: r.intOrNil("rang_at"),
                               took: r.intOrNil("took_steps_s").map { Took(start: r.intOrNil("took_start_s"), steps: $0) })
            s.w = r.intOrNil("changed_at")
            out[day, default: [:]][id, default: [:]][time] = s
        }
        return out
    }

    // MARK: - Deleted check-ins

    private func writeDeleted(_ map: [String: Int]) throws {
        try db.exec("DELETE FROM deleted_item WHERE profile_id = ?", [p])
        for (id, at) in map {
            try db.exec("INSERT INTO deleted_item (profile_id, item_id, deleted_at) VALUES (?, ?, ?)", [p, .text(id), .int(at)])
        }
    }

    private func readDeleted() -> [String: Int] {
        Dictionary(db.query("SELECT item_id, deleted_at FROM deleted_item WHERE profile_id = ?", [p])
            .map { ($0.str("item_id"), $0.int("deleted_at")) }, uniquingKeysWith: { a, _ in a })
    }

    // MARK: - Waiting

    /// What's waiting to be answered, in the order it came.
    public func pending() -> [Pending] {
        let list = db.query("SELECT * FROM pending WHERE profile_id = ? ORDER BY seq", [p]).map {
            Pending(checkinId: $0.str("checkin_id"), day: $0.str("day"), time: $0.str("time"), practice: $0.bool("practice"))
        }
        savedPending = list
        return list
    }

    public func setPending(_ list: [Pending]) throws {
        if savedPending == list { return }
        try db.tx {
            try db.exec("DELETE FROM pending WHERE profile_id = ?", [p])
            var seen = Set<Pending>()
            var seq = 0
            for x in list where seen.insert(x).inserted {
                try db.exec("INSERT INTO pending (profile_id, seq, checkin_id, day, time, practice) VALUES (?, ?, ?, ?, ?, ?)",
                            [p, .int(seq), .text(x.checkinId), .text(x.day), .text(x.time), .of(x.practice)])
                seq += 1
            }
        }
        savedPending = list
    }
}

/// Sync state for one part (connections, devices, the Gist folder…) as text settings, like
/// Android's preferences files of the same names ("gist-links", "gist-devices", "gist-folder").
public final class DBPrefs: SyncPrefs {
    let db: GistDB
    let profile: String
    let ns: String

    public init(_ db: GistDB, ns: String, profile: String = GistDB.defaultProfile) {
        self.db = db
        self.ns = ns
        self.profile = profile
    }

    public func string(_ key: String) -> String? { db.setting(profile, ns, key)?.value }
    public func set(_ key: String, _ value: String?) { db.setSetting(profile, ns, key, type: "s", value) }
    /// Forgets everything here.
    public func clear() { db.clearSettings(profile, ns) }
}

/// The app's own settings (the start page's view, ring on this device…) as typed settings rows,
/// with the handful of UserDefaults-like calls the app uses.
public final class DBDefaults {
    let db: GistDB
    let profile: String
    let ns: String

    public init(_ db: GistDB, ns: String = GistStore.ns, profile: String = GistDB.defaultProfile) {
        self.db = db
        self.ns = ns
        self.profile = profile
    }

    private func raw(_ key: String) -> (type: String, value: String?)? { db.setting(profile, ns, key) }

    public func string(forKey key: String) -> String? { raw(key)?.value }
    public func set(_ value: String?, forKey key: String) { db.setSetting(profile, ns, key, type: "s", value) }

    public func bool(forKey key: String) -> Bool? { raw(key)?.value.map { $0 == "1" } }
    public func set(_ value: Bool, forKey key: String) { db.setSetting(profile, ns, key, type: "b", value ? "1" : "0") }

    public func int(forKey key: String) -> Int? { raw(key)?.value.flatMap { Int($0) } }
    public func set(_ value: Int, forKey key: String) { db.setSetting(profile, ns, key, type: "l", String(value)) }

    /// A list, in its order (a JSON array).
    public func stringArray(forKey key: String) -> [String]? {
        guard let v = raw(key)?.value, let a = try? JSONText.parse(v).arrayValue else { return nil }
        return a.compactMap { $0.stringValue }
    }
    public func set(_ value: [String], forKey key: String) {
        db.setSetting(profile, ns, key, type: "list", JSONText.string(.array(value.map { .string($0) })))
    }

    /// Anything Codable, as JSON.
    public func decode<T: Decodable>(_ type: T.Type, forKey key: String) -> T? {
        guard let v = raw(key)?.value else { return nil }
        return try? JSONDecoder().decode(type, from: Data(v.utf8))
    }
    public func encode<T: Encodable>(_ value: T, forKey key: String) {
        guard let d = try? JSONEncoder().encode(value) else { return }
        db.setSetting(profile, ns, key, type: "json", String(decoding: d, as: UTF8.self))
    }

    public func removeObject(forKey key: String) { db.setSetting(profile, ns, key, type: "s", nil) }
}
