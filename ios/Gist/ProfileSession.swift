import Foundation
import GistCore
import Observation
import SwiftUI
import UIKit

/// The profiles on this phone, and a model ([AppModel]) for each. You see one at a time (the
/// current one); every profile's alarms ring, its places and runs are heard, and it syncs.
/// AlarmKit holds one list of alarms for the whole app, so this sets them for every profile
/// together.
@MainActor
@Observable
final class ProfileSession {
    static let shared = ProfileSession()

    private(set) var profiles: [Profile]
    /// The profile you're looking at.
    private(set) var current: String
    /// Bumped when a profile's picture changes (badges read it again).
    private(set) var pictureRevision = 0
    @ObservationIgnored private var models: [String: AppModel] = [:]

    init() {
        profiles = Profiles.all(AppDB.shared)
        current = Profiles.current(AppDB.shared)
    }

    /// The current profile's model: what the pages show.
    var model: AppModel { model(current) }

    func model(_ id: String) -> AppModel {
        if let m = models[id] { return m }
        let m = AppModel(profile: id)
        models[id] = m
        return m
    }

    /// Every profile's model, the current one first.
    var all: [AppModel] {
        [model] + profiles.filter { $0.id != current }.map { model($0.id) }
    }

    var currentProfile: Profile { profiles.first { $0.id == current } ?? Profile(id: current, name: Profiles.defaultName) }

    /// More than one profile (so it's worth saying which one something is from).
    var several: Bool { profiles.count > 1 }

    /// Every profile's check-ins (for places and runs, which every profile hears).
    var allCheckins: [Checkin] { all.flatMap { $0.checkins } }

    // MARK: - Switching and changing

    func switchTo(_ id: String) {
        guard id != current, profiles.contains(where: { $0.id == id }) else { return }
        Profiles.setCurrent(AppDB.shared, id)
        current = id
        Task { await model.refresh() }
    }

    /// A new, empty profile called [name].
    @discardableResult
    func add(_ name: String) -> Profile? {
        guard let p = try? Profiles.add(AppDB.shared, name) else { return nil }
        profiles = Profiles.all(AppDB.shared)
        return p
    }

    func rename(_ id: String, _ name: String) {
        try? Profiles.rename(AppDB.shared, id, name)
        profiles = Profiles.all(AppDB.shared)
    }

    /// Deletes profile [id] (not the first, not the current): its alarms, reminders and place
    /// watches go, then everything it kept on this phone. What it synced stays in its folders.
    func remove(_ id: String) {
        guard Profiles.canRemove(AppDB.shared, id) else { return }
        let gone = model(id)
        for c in gone.checkins {
            MediaStore.clearAll(c.id)
            OneOffStore.remove(checkinId: c.id)
        }
        guard (try? Profiles.remove(AppDB.shared, id)) == true else { return }
        models[id] = nil
        ProfilePictures.remove(id)
        profiles = Profiles.all(AppDB.shared)
        Task {
            await rescheduleAll()
            await watchAll()
            await clearQuiet()
        }
    }

    // MARK: - Pictures

    func setPicture(_ id: String, _ data: Data) -> Bool {
        let ok = ProfilePictures.set(id, data)
        pictureRevision += 1
        return ok
    }

    func removePicture(_ id: String) {
        ProfilePictures.remove(id)
        pictureRevision += 1
    }

    // MARK: - Every profile at once

    /// Something is showing full screen (only one check-in runs at a time).
    var anyRunning: Bool { models.values.contains { $0.running != nil } }

    /// What's running full screen, and whose: the current profile's first.
    var run: ProfileRun? {
        for m in all { if let r = m.running { return ProfileRun(model: m, request: r) } }
        return nil
    }

    /// A task just done (its "Task done" sheet), and whose.
    var taskDone: ProfileTask? {
        for m in all { if let t = m.justDone { return ProfileTask(model: m, task: t) } }
        return nil
    }

    /// A one-off ring just answered (its "Ring again?" sheet), and whose.
    var ringAgain: ProfileTask? {
        for m in all { if let c = m.ringAgain { return ProfileTask(model: m, task: c) } }
        return nil
    }

    /// The first message to show, from any profile.
    var noticeModel: AppModel? { all.first { $0.notice != nil } }

    /// Other profiles with check-ins waiting (their alarms ring here too).
    var otherWaiting: [ProfileWaiting] {
        profiles.filter { $0.id != current }.compactMap { p in
            let n = waitingCount(p.id)
            return n > 0 ? ProfileWaiting(profile: p, count: n) : nil
        }
    }

    func waitingCount(_ id: String) -> Int { model(id).waiting.filter { !$0.practice }.count }

    /// Brings every profile up to date (rings that went off while Gist was closed).
    func refreshAll() async {
        for m in all { await m.refresh() }
    }

    func syncAll() {
        for m in all { m.syncNow() }
    }

    func placeCrossed(_ crossing: PlaceCrossing, settling: Bool) async {
        for m in all { await m.placeCrossed(crossing, settling: settling) }
    }

    func placesChanged() async {
        await watchAll()
        await rescheduleAll()
    }

    /// Watches every profile's places, and runs for any that use them.
    func watchAll() async {
        let checkins = allCheckins
        await PlaceMonitor.shared.sync(Places.watched(checkins))
        RunWatcher.shared.sync(checkins)
    }

    /// Takes away No alarm reminders for rings no profile is waiting on any more.
    func clearQuiet() async {
        await QuietNotifier.clear(keeping: models.values.flatMap { $0.waiting })
    }

    @ObservationIgnored private var rescheduling = false
    @ObservationIgnored private var rescheduleAgain = false

    /// Sets every profile's alarms and No alarm reminders. Calls while one is under way make
    /// it go round once more, so two never cancel and add alarms over each other.
    func rescheduleAll() async {
        if rescheduling {
            rescheduleAgain = true
            return
        }
        rescheduling = true
        repeat {
            rescheduleAgain = false
            let now = Date()
            var alarms: [PlannedAlarm] = []
            var quiet: [PlannedAlarm] = []
            var checkins: [String: Checkin] = [:]
            var quietNames: [String: String] = [:]
            for m in all {
                let plan = m.alarmPlan(now: now)
                alarms += plan.alarms
                quiet += plan.quiet
                let profileName = Profiles.name(AppDB.shared, m.profile)
                for var c in m.checkins where checkins[c.id] == nil {
                    // With several profiles, each alarm says whose it is.
                    quietNames[c.id] = several ? "\(c.name) · \(profileName)" : c.name
                    if several { c.name = "\(profileName) · \(c.name)" }
                    checkins[c.id] = c
                }
            }
            await AlarmService.replaceAll(with: alarms.sorted { $0.at < $1.at }, checkins: checkins)
            await QuietNotifier.sync(quiet, names: quietNames)
        } while rescheduleAgain
        rescheduling = false
    }

    #if DEBUG
    /// UI tests and screenshots: the first profile only, and on it.
    func debugOnlyFirst() {
        for p in profiles where p.id != Profiles.defaultId {
            Profiles.setCurrent(AppDB.shared, Profiles.defaultId)
            current = Profiles.defaultId
            remove(p.id)
        }
        Profiles.setCurrent(AppDB.shared, Profiles.defaultId)
        current = Profiles.defaultId
        ProfilePictures.remove(Profiles.defaultId)
        try? Profiles.rename(AppDB.shared, Profiles.defaultId, Profiles.defaultName)
        profiles = Profiles.all(AppDB.shared)
        pictureRevision += 1
    }
    #endif
}

struct ProfileWaiting: Identifiable {
    let profile: Profile
    let count: Int
    var id: String { profile.id }
}

struct ProfileRun: Identifiable {
    let model: AppModel
    let request: RunRequest
    var id: String { model.profile + "/" + request.id }
}

struct ProfileTask: Identifiable {
    let model: AppModel
    let task: Checkin
    var id: String { model.profile + "/" + task.id }
}

/// Profile pictures: a small square PNG per profile, on this phone only (not synced or backed
/// up), as on Android.
enum ProfilePictures {
    static let side: CGFloat = 256
    private static var cache: [String: (Date, UIImage)] = [:]

    static func url(_ id: String) -> URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("profiles", isDirectory: true)
            .appendingPathComponent(id.isEmpty ? "default" : id, isDirectory: true)
            .appendingPathComponent("picture.png")
    }

    static func has(_ id: String) -> Bool { FileManager.default.fileExists(atPath: url(id).path) }

    static func image(_ id: String) -> UIImage? {
        let u = url(id)
        guard let at = (try? FileManager.default.attributesOfItem(atPath: u.path))?[.modificationDate] as? Date else { return nil }
        if let hit = cache[id], hit.0 == at { return hit.1 }
        guard let image = UIImage(contentsOfFile: u.path) else { return nil }
        cache[id] = (at, image)
        return image
    }

    /// Sets [id]'s picture from an image: the middle square of it, [side] points.
    @discardableResult
    static func set(_ id: String, _ data: Data) -> Bool {
        guard let source = UIImage(data: data), let square = square(source), let png = square.pngData() else { return false }
        let u = url(id)
        do {
            try FileManager.default.createDirectory(at: u.deletingLastPathComponent(), withIntermediateDirectories: true)
            try png.write(to: u, options: .atomic)
            cache[id] = nil
            return true
        } catch {
            return false
        }
    }

    static func remove(_ id: String) {
        try? FileManager.default.removeItem(at: url(id))
        cache[id] = nil
    }

    private static func square(_ image: UIImage) -> UIImage? {
        let size = image.size
        let short = min(size.width, size.height)
        guard short > 0 else { return nil }
        let scale = side / short
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { _ in
            let w = size.width * scale, h = size.height * scale
            image.draw(in: CGRect(x: (side - w) / 2, y: (side - h) / 2, width: w, height: h))
        }
    }
}
