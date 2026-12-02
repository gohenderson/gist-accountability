import Foundation

/// The check-in page's rules: what each change on it does to the check-in. The page edits a
/// draft through these and saves it (CheckinEditView). The same names as the Android app's
/// CheckinEdits (android/core) where the pages work alike.
public enum CheckinEdits {
    /// The most place triggers, and the most run triggers, one check-in can have.
    public static let maxEvents = 10

    // MARK: On, off, task

    /// The alarm on or off. Turning a done task back on puts it back on the list.
    public static func setEnabled(_ c: inout Checkin, _ on: Bool) {
        c.enabled = on
        if on { c.doneAt = nil }
    }

    /// A one-time task, or not: either way it isn't done.
    public static func setTask(_ c: inout Checkin, _ on: Bool) {
        c.task = on
        c.doneAt = nil
    }

    /// "Put it back on the list": a done task is on and not done.
    public static func reopenTask(_ c: inout Checkin) {
        c.enabled = true
        c.doneAt = nil
        c.doneBy = nil
    }

    // MARK: Times

    /// "Add a time": an hour after the last one, at the same minute (12:00 for the first),
    /// skipping hours it already rings at; the times stay in order.
    public static func addTime(_ c: inout Checkin) {
        let last = c.times.last ?? AlarmTime(11, 0)
        var t = AlarmTime((last.hour + 1) % 24, last.minute)
        var tries = 0
        while c.times.contains(where: { $0.minutesOfDay == t.minutesOfDay }) && tries < 24 {
            t.hour = (t.hour + 1) % 24
            tries += 1
        }
        c.times.append(t)
        c.times.sort()
    }

    /// Time [i] set to [hour]:[minute], keeping its days and where.
    public static func setTime(_ c: inout Checkin, _ i: Int, hour: Int, minute: Int) {
        guard c.times.indices.contains(i) else { return }
        c.times[i].hour = hour
        c.times[i].minute = minute
    }

    /// Time [i] replaced by [t] (its days or where); "anywhere" forgets the place.
    public static func setTime(_ c: inout Checkin, _ i: Int, _ t: AlarmTime) {
        guard c.times.indices.contains(i) else { return }
        var t = t
        if t.where == Trigger.anywhere { t.place = nil }
        c.times[i] = t
    }

    /// Time [i]'s own days. The check-in's own rule clears the override.
    public static func setDays(_ c: inout Checkin, _ i: Int, _ days: Repeat) {
        guard c.times.indices.contains(i) else { return }
        c.times[i].days = days == c.repeat ? nil : days
    }

    // MARK: Places and runs

    public static func canAddPlace(_ c: Checkin) -> Bool { c.events.filter(\.isPlace).count < maxEvents }
    public static func canAddRun(_ c: Checkin) -> Bool { c.events.filter(\.isMovement).count < maxEvents }

    /// "Add arrive or leave": an arrival (choose its place next).
    public static func addPlaceEvent(_ c: inout Checkin) {
        guard canAddPlace(c) else { return }
        c.events.append(Trigger(kind: Trigger.arrive))
    }

    /// "Add a run trigger": when a run of 20 minutes or more ends.
    public static func addRunEvent(_ c: inout Checkin) {
        guard canAddRun(c) else { return }
        c.events.append(Trigger(kind: Trigger.runEnd, minRunMinutes: 20))
    }

    public static func setEvent(_ c: inout Checkin, _ i: Int, _ t: Trigger) {
        guard c.events.indices.contains(i) else { return }
        c.events[i] = t
    }

    // MARK: Sharing

    /// Shared with connection [id], or not. Unshared, it can't be only theirs to do any more.
    public static func setShared(_ c: inout Checkin, _ id: String, _ on: Bool) {
        if on {
            c.sharedWith.insert(id)
        } else {
            c.sharedWith.remove(id)
            if c.assignee == id { c.assignee = "" }
        }
    }

    // MARK: Questions (a step)

    /// A new, empty question (typed in next).
    public static func addQuestion(_ s: inout StepConfig, id: String = Ids.new()) {
        s.questions.append(Question(id: id, text: ""))
    }

    /// Leaving the step: questions left empty are dropped.
    public static func dropEmptyQuestions(_ s: inout StepConfig) {
        s.questions.removeAll { $0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    }
}
