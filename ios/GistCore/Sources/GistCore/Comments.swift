import Foundation

/// A comment on a check-in, task or note, as on Android (Comments.kt). [thread] says what it's
/// on: one of yours (its id), or something a connection shares ("<connection id>/<their id>", the
/// same for the shared card and the copy you added, see [Checkin.linkedFrom]).
///
/// [mine]: you wrote it (on any of your devices); only yours can be edited or deleted. [via]: the
/// connection it came through ("" when it's yours). [gotAt]: when it reached this device (what
/// "new" goes by). A deleted one stays as a blank tombstone, so the delete spreads.
public struct Comment: Equatable, Identifiable {
    public var id: String
    public var thread: String
    public var text: String
    public var authorName: String
    public var mine: Bool
    public var via = ""
    public var at: Int
    public var updatedAt: Int
    public var deleted = false
    public var gotAt: Int

    public init(id: String, thread: String, text: String, authorName: String, mine: Bool, via: String = "",
                at: Int, updatedAt: Int? = nil, deleted: Bool = false, gotAt: Int? = nil) {
        self.id = id
        self.thread = thread
        self.text = text
        self.authorName = authorName
        self.mine = mine
        self.via = via
        self.at = at
        self.updatedAt = updatedAt ?? at
        self.deleted = deleted
        self.gotAt = gotAt ?? at
    }

    public var edited: Bool { updatedAt > at }

    public var json: JSONObject {
        var o = JSONObject([("id", .string(id)), ("thread", .string(thread)), ("text", .string(text)), ("name", .string(authorName)),
                            ("mine", .bool(mine)), ("via", .string(via)), ("at", .int(at)), ("updatedAt", .int(updatedAt))])
        if deleted { o["deleted"] = .bool(true) }
        return o
    }

    public static func from(_ o: JSONObject) -> Comment? {
        let id = o.string("id"), thread = o.string("thread")
        guard !id.isEmpty, !thread.isEmpty else { return nil }
        let at = o.int("at", 0)
        return Comment(id: id, thread: thread, text: o.string("text"), authorName: o.string("name"), mine: o.bool("mine", false),
                       via: o.string("via"), at: at, updatedAt: o.int("updatedAt", at), deleted: o.bool("deleted", false))
    }
}

/**
 Comments, kept in the profile's database (table `comment`), on your devices (device sync, "k:"
 items) and with the people things are shared with (connection items "~c:<id>"), exactly as on
 Android:

 - On something of yours shared with a connection, you pass on every comment on it (yours, and
   those from everyone it's shared with), so everyone it's shared with sees the same thread.
 - On something a connection shares with you, you send only yours.
 - A comment only changes through the side it came from: nobody can edit someone else's.
 */
public final class Comments {
    public static let devicePrefix = "k:"
    public static let linkPrefix = "~c:"
    public static let maxLength = 4000
    static let itemSenders = "sender", itemYours = "you", seenNS = "comments-seen"

    let db: GistDB
    let profile: String
    /// Your name, as people see it on your comments.
    public var myName: () -> String = { "" }
    /// Someone else's comments just synced in (to tell you about).
    public var onNew: (([Comment]) -> Void)?

    public init(db: GistDB, profile: String = GistDB.defaultProfile) {
        self.db = db
        self.profile = profile
    }

    /// The thread for [c]: its connection's item for one you added, else its own id.
    public static func thread(of c: Checkin) -> String { c.linkedFrom ?? c.id }

    /// The thread for [item], shared with you by connection [linkId].
    public static func thread(_ linkId: String, _ item: Checkin) -> String { "\(linkId)/\(item.id)" }

    private var p: GistDB.Value { .text(profile) }

    /// Every comment, tombstones too.
    public func all() -> [Comment] {
        db.query("SELECT * FROM comment WHERE profile_id = ? ORDER BY created_at, id", [p]).map(read)
    }

    /// The comments on [thread], oldest first (not the deleted ones).
    public func on(_ thread: String) -> [Comment] {
        db.query("SELECT * FROM comment WHERE profile_id = ? AND thread = ? AND deleted = 0 ORDER BY created_at, id",
                 [p, .text(thread)]).map(read)
    }

    public func get(_ id: String) -> Comment? {
        db.query("SELECT * FROM comment WHERE profile_id = ? AND id = ?", [p, .text(id)]).first.map(read)
    }

    public func count(_ thread: String) -> Int { on(thread).count }

    /// Someone else's comments on [thread] that reached this device since you last looked.
    public func unread(_ thread: String) -> Int {
        let since = Int(db.setting(profile, Self.seenNS, thread)?.value ?? "") ?? 0
        return on(thread).filter { !$0.mine && $0.gotAt > since }.count
    }

    /// You've seen [thread]'s comments (on this device).
    public func markSeen(_ thread: String, now: Int = GistData.nowMs) {
        db.setSetting(profile, Self.seenNS, thread, type: "l", String(now))
    }

    /// Adds your comment [text] on [thread].
    @discardableResult
    public func add(_ thread: String, _ text: String, now: Int = GistData.nowMs) -> Comment? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return nil }
        let c = Comment(id: Ids.new() + Ids.new(), thread: thread, text: String(t.prefix(Self.maxLength)), authorName: myName(),
                        mine: true, at: now)
        put(c)
        return c
    }

    /// Changes your comment [id] to [text].
    @discardableResult
    public func edit(_ id: String, _ text: String, now: Int = GistData.nowMs) -> Bool {
        guard var c = get(id), c.mine, !c.deleted else { return false }
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty, t != c.text else { return false }
        c.text = String(t.prefix(Self.maxLength))
        c.updatedAt = max(now, c.updatedAt + 1)
        put(c)
        return true
    }

    /// Deletes your comment [id] (everyone who has it loses it too).
    @discardableResult
    public func delete(_ id: String, now: Int = GistData.nowMs) -> Bool {
        guard var c = get(id), c.mine, !c.deleted else { return false }
        c.text = ""
        c.deleted = true
        c.updatedAt = max(now, c.updatedAt + 1)
        put(c)
        return true
    }

    /// Forgets the comments on things of yours that were deleted ([ids]).
    public func forget(threads ids: [String]) {
        for id in ids { try? db.exec("DELETE FROM comment WHERE profile_id = ? AND thread = ?", [p, .text(id)]) }
    }

    func put(_ c: Comment) {
        try? db.exec("""
            INSERT OR REPLACE INTO comment (profile_id, id, thread, text, author_name, mine, via, created_at, updated_at, deleted, got_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, [p, .text(c.id), .text(c.thread), .text(c.text), .text(c.authorName), .of(c.mine), .text(c.via), .int(c.at),
                  .int(c.updatedAt), .of(c.deleted), .int(c.gotAt)])
    }

    func read(_ r: GistDB.Row) -> Comment {
        Comment(id: r.str("id"), thread: r.str("thread"), text: r.str("text"), authorName: r.str("author_name"), mine: r.bool("mine"),
                via: r.str("via"), at: r.int("created_at"), updatedAt: r.int("updated_at"), deleted: r.bool("deleted"),
                gotAt: r.int("got_at"))
    }

    // MARK: - Backups

    /// [thread]'s comments for a backup, oldest first: {id, text, name, mine, via, at, updatedAt}.
    public func backup(_ thread: String) -> [JSONObject] {
        on(thread).map { c in
            JSONObject([("id", .string(c.id)), ("text", .string(c.text)), ("name", .string(c.mine ? myName() : c.authorName)),
                        ("mine", .bool(c.mine)), ("via", .string(c.via)), ("at", .int(c.at)), ("updatedAt", .int(c.updatedAt))])
        }
    }

    /// Brings a backup's comments ([list], from [backup]) onto [thread]: added, or updated where
    /// the file's is newer. [keepIds] false (a copy, on another thread) gives them new ids. They
    /// don't count as new. Returns how many it wrote.
    @discardableResult
    public func restore(_ thread: String, _ list: [JSONObject], keepIds: Bool, now: Int = GistData.nowMs) -> Int {
        var n = 0
        for o in list {
            let text = String(o.string("text").trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.maxLength))
            let fileId = o.string("id")
            guard !text.isEmpty, !fileId.isEmpty else { continue }
            let at = o.int("at", now)
            var c = Comment(id: keepIds ? fileId : Ids.new() + Ids.new(), thread: thread, text: text,
                            authorName: String(o.string("name").prefix(100)), mine: o.bool("mine", false), via: o.string("via"),
                            at: at, updatedAt: o.int("updatedAt", at), gotAt: at)
            let cur = get(c.id)
            if let cur, cur.thread != thread || cur.updatedAt >= c.updatedAt { continue }
            c.gotAt = cur?.gotAt ?? at
            put(c)
            n += 1
        }
        if n > 0 {
            let seen = Int(db.setting(profile, Self.seenNS, thread)?.value ?? "") ?? 0
            markSeen(thread, now: max(now, seen))
        }
        return n
    }

    // MARK: - Your devices

    /// Every comment, for your other devices: "k:<id>".
    public func deviceItems() -> [String: String] {
        var out: [String: String] = [:]
        for c in all() { out[Self.devicePrefix + c.id] = JSONText.string(c.json) }
        return out
    }

    /// Takes in your other devices' comments ([items]): the later change of each wins. [gone]:
    /// your things deleted for good (their comments went with them). Returns the ones new here
    /// written by someone else; nil when nothing changed.
    @discardableResult
    public func takeDeviceItems(_ items: [String: String], gone: Set<String> = [], now: Int = GistData.nowMs) -> [Comment]? {
        var changed = false
        var news: [Comment] = []
        for (k, text) in items.sorted(by: { $0.key < $1.key }) where k.hasPrefix(Self.devicePrefix) {
            guard var c = JSONText.object(Data(text.utf8)).flatMap(Comment.from) else { continue }
            if gone.contains(c.thread) { continue }
            let cur = get(c.id)
            if let cur, cur.updatedAt >= c.updatedAt { continue }
            c.gotAt = cur?.gotAt ?? now
            put(c)
            changed = true
            if cur == nil && !c.mine && !c.deleted { news.append(c) }
        }
        return changed ? news : nil
    }

    // MARK: - Connections

    /// What connection [linkId] gets: every comment on your things shared with it ([mine]: your
    /// check-ins), and yours on what it shares with you.
    public func linkItems(_ linkId: String, _ mine: [Checkin]) -> [String: String] {
        let sharedIds = Set(mine.filter { $0.sharedWith.contains(linkId) && !$0.isLinked }.map { $0.id })
        let theirs = linkId + "/"
        var out: [String: String] = [:]
        for c in all() {
            var o: JSONObject
            if sharedIds.contains(c.thread) {
                o = JSONObject([("on", .string(c.thread)), ("item", .string(Self.itemSenders))])
            } else if c.mine && c.thread.hasPrefix(theirs) {
                o = JSONObject([("on", .string(String(c.thread.dropFirst(theirs.count)))), ("item", .string(Self.itemYours))])
            } else {
                continue
            }
            o["name"] = .string(c.mine ? myName() : c.authorName)
            o["text"] = .string(c.text)
            o["at"] = .int(c.at)
            o["updatedAt"] = .int(c.updatedAt)
            if c.deleted { o["deleted"] = .bool(true) }
            out[Self.linkPrefix + c.id] = JSONText.string(o)
        }
        return out
    }

    /// Takes in the comments connection [linkId] sends ([got], its items): on its own things, and
    /// on yours shared with it ([mine]: your check-ins). Only ones that came from it can change.
    /// Returns the new ones; nil when nothing changed.
    @discardableResult
    public func takeLinkItems(_ linkId: String, _ got: [String: String], _ mine: [Checkin], now: Int = GistData.nowMs) -> [Comment]? {
        let sharedIds = Set(mine.filter { $0.sharedWith.contains(linkId) && !$0.isLinked }.map { $0.id })
        var changed = false
        var news: [Comment] = []
        for (k, text) in got.sorted(by: { $0.key < $1.key }) where k.hasPrefix(Self.linkPrefix) {
            let id = String(k.dropFirst(Self.linkPrefix.count))
            guard !id.isEmpty, let o = JSONText.object(Data(text.utf8)) else { continue }
            let on = o.string("on")
            guard !on.isEmpty else { continue }
            let thread: String
            switch o.string("item") {
            case Self.itemSenders: thread = "\(linkId)/\(on)"
            case Self.itemYours:
                guard sharedIds.contains(on) else { continue } // only what you share with them
                thread = on
            default: continue
            }
            let cur = get(id)
            if let cur, cur.mine || cur.via != linkId || cur.thread != thread { continue }
            let updatedAt = o.int("updatedAt", o.int("at", 0))
            if let cur, cur.updatedAt >= updatedAt { continue }
            let deleted = o.bool("deleted", false)
            let c = Comment(id: id, thread: thread, text: deleted ? "" : String(o.string("text").prefix(Self.maxLength)),
                            authorName: String(o.string("name").prefix(100)), mine: false, via: linkId, at: o.int("at", 0),
                            updatedAt: updatedAt, deleted: deleted, gotAt: cur?.gotAt ?? now)
            put(c)
            changed = true
            if cur == nil && !deleted { news.append(c) }
        }
        return changed ? news : nil
    }
}
