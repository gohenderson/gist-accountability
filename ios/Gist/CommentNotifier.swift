import GistCore
import UserNotifications

/// Someone's new comments (just synced in): one notification per thing they're on, the latest
/// comment's words, like the Android app's "Comments" notifications. Tapping one opens its
/// comments (see [NotificationTaps]).
enum CommentNotifier {
    static let prefix = "comment|"

    static func id(_ thread: String, profile: String) -> String { "\(prefix)\(profile)|\(thread)" }

    static func show(_ news: [Comment], titles: [String: String], profile: String, profileName: String?) async {
        guard !news.isEmpty, await allowed() else { return }
        let center = UNUserNotificationCenter.current()
        for (thread, list) in Dictionary(grouping: news, by: { $0.thread }) {
            guard let last = list.max(by: { $0.at < $1.at }) else { continue }
            let on = titles[thread] ?? "a check-in"
            let who = last.authorName.isEmpty ? "Someone" : last.authorName
            let c = UNMutableNotificationContent()
            c.title = (list.count > 1 ? "\(list.count) comments on \(on)" : "\(who) on \(on)") + (profileName.map { " · \($0)" } ?? "")
            c.body = list.count > 1 ? "\(who): \(last.text)" : last.text
            c.sound = .default
            c.threadIdentifier = "comments"
            c.userInfo = ["thread": thread, "profile": profile]
            try? await center.add(UNNotificationRequest(identifier: id(thread, profile: profile), content: c, trigger: nil))
        }
    }

    static func clear(_ thread: String, profile: String) async {
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [id(thread, profile: profile)])
    }

    private static func allowed() async -> Bool {
        let center = UNUserNotificationCenter.current()
        switch await center.notificationSettings().authorizationStatus {
        case .authorized, .provisional, .ephemeral: return true
        case .notDetermined: return (try? await center.requestAuthorization(options: [.alert, .sound, .badge])) ?? false
        default: return false
        }
    }
}

/// Taps on Gist's notifications: a comment's opens its comments (in its profile). While Gist is
/// open, comments still show as a banner; the quiet reminders stay quiet.
final class NotificationTaps: NSObject, UNUserNotificationCenterDelegate {
    static let shared = NotificationTaps()

    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async
        -> UNNotificationPresentationOptions {
        notification.request.identifier.hasPrefix(CommentNotifier.prefix) ? [.banner, .list, .sound] : []
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        let info = response.notification.request.content.userInfo
        guard let thread = info["thread"] as? String, let profile = info["profile"] as? String else { return }
        await MainActor.run {
            let session = ProfileSession.shared
            if session.current != profile, session.profiles.contains(where: { $0.id == profile }) { session.switchTo(profile) }
            session.model.openComments = thread
        }
    }
}
