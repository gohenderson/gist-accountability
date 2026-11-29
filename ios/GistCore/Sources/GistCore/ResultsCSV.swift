import Foundation

/// Every result as a spreadsheet (CSV): one row per day, check-in and time, with its status,
/// whether it was done early, how long it took, and each question's answer. The same file as
/// Gist for Android's "Export results (CSV)" (BackupActivity.buildCsv). Soft and voice
/// check-ins aren't counted, so they aren't in it.
public enum ResultsCSV {
    public static func make(_ data: GistData) -> String {
        func esc(_ s: String) -> String { "\"" + s.replacingOccurrences(of: "\"", with: "\"\"") + "\"" }
        let checkins = data.checkins
        let qs = checkins.flatMap { $0.questions }
        var out = "date,time,check-in,status,early,getting started (s),doing it (s)"
        for q in qs { out += "," + esc(q.text) }
        out += "\n"
        var rows: [(day: String, time: String, order: Int, checkin: Checkin, result: SlotResult)] = []
        for c in checkins {
            for (day, slots) in data.allResults(c.id) {
                for (time, r) in slots { rows.append((day, time, rows.count, c, r)) }
            }
        }
        rows.sort { ($0.day, $0.time, $0.order) < ($1.day, $1.time, $1.order) }
        for row in rows {
            let r = row.result
            out += "\(row.day),\(row.time),\(esc(row.checkin.name)),\(r.status == SlotResult.rang ? "missed" : r.status)"
            out += "," + (r.early ? "yes" : "")
            out += "," + (r.took?.start.map(String.init) ?? "")
            out += "," + (r.took.map { String($0.steps) } ?? "")
            for q in qs {
                out += ","
                if q.takesValue, let v = r.values[q.id] {
                    out += esc(v)
                } else if let a = r.answers[q.id] {
                    out += a ? "yes" : "no"
                }
            }
            out += "\n"
        }
        return out
    }
}
