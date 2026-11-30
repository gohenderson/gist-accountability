import Foundation

/// The start page's tabs (the Android app's), in their order: Tasks (active ones), Backlog
/// (tasks that are off), Check-ins (everything that isn't a task or a note; they still ring
/// while another tab is shown) and Notes (never ring). The start page opens on the first.
public enum StartTab: String, CaseIterable, Identifiable {
    case tasks, backlog, checkins, notes

    /// The tab the start page opens on.
    public static var first: StartTab { allCases[0] }

    public var id: String { rawValue }

    public var title: String {
        switch self {
        case .checkins: return "Check-ins"
        case .tasks: return "Tasks"
        case .backlog: return "Backlog"
        case .notes: return "Notes"
        }
    }

    /// What this tab lists (done tasks are on their own page).
    public func items(_ checkins: [Checkin]) -> [Checkin] {
        checkins.filter { c in
            switch self {
            case .checkins: return !c.isTask && !c.isNote
            case .tasks: return c.isTask && !c.inBacklog && !c.taskDone
            case .backlog: return c.inBacklog
            case .notes: return c.isNote
            }
        }
    }

    /// What the tab says when it has nothing to list.
    public func empty(anyCheckins: Bool) -> String {
        switch self {
        case .checkins: return anyCheckins ? "No check-ins here: they're all tasks. Tap + to add one." : "No check-ins yet. Add one to get started."
        case .tasks: return "No active tasks. Tap + for a new one, or pick some from the Backlog."
        case .backlog: return "The backlog is empty. Tap + to add a task to it."
        case .notes: return "No notes yet. Tap + for one: instructions, lists, anything to keep. A task or check-in can point to one."
        }
    }
}
