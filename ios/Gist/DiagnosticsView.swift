import Darwin
import GistCore
import SwiftUI
import UIKit

/// Developer mode: tap the About page's title 7 times. It's for this device (every profile), and
/// puts Diagnostics in the ☰ menu.
enum DeveloperMode {
    static let taps = 7
    private static let key = "developerMode"

    static var isOn: Bool {
        get { UserDefaults.standard.bool(forKey: key) }
        set { UserDefaults.standard.set(newValue, forKey: key) }
    }
}

/// How busy the app is: the share of the phone's CPU, from two samples of its CPU time.
enum CpuUse {
    /// CPU time used ([cpu] seconds, every thread) over the time passed ([wall]) on all
    /// [cores]. 100 means every core, flat out.
    static func percent(cpu: Double, wall: Double, cores: Int) -> Double {
        guard wall > 0, cores > 0 else { return 0 }
        return min(100, max(0, cpu / (wall * Double(cores)) * 100))
    }

    /// The same, as a share of one core (can pass 100 with several threads busy).
    static func ofOneCore(cpu: Double, wall: Double) -> Double {
        guard wall > 0 else { return 0 }
        return max(0, cpu / wall * 100)
    }

    /// The app's CPU time so far (seconds, user and system, every thread).
    static func processTime() -> Double {
        var usage = rusage()
        guard getrusage(RUSAGE_SELF, &usage) == 0 else { return 0 }
        func seconds(_ t: timeval) -> Double { Double(t.tv_sec) + Double(t.tv_usec) / 1_000_000 }
        return seconds(usage.ru_utime) + seconds(usage.ru_stime)
    }
}

/// What the app holds in memory, as iOS counts it against its limit.
enum MemoryUse {
    /// The app's footprint (bytes): what iOS counts when it decides to close it.
    static func footprint() -> UInt64? {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
        let r = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count) }
        }
        return r == KERN_SUCCESS ? UInt64(info.phys_footprint) : nil
    }

    /// The app's threads now.
    static func threads() -> Int? {
        var list: thread_act_array_t?
        var count = mach_msg_type_number_t(0)
        guard task_threads(mach_task_self_, &list, &count) == KERN_SUCCESS, let list else { return nil }
        for i in 0..<Int(count) { mach_port_deallocate(mach_task_self_, list[i]) }
        vm_deallocate(mach_task_self_, vm_address_t(UInt(bitPattern: list)), vm_size_t(Int(count) * MemoryLayout<thread_t>.stride))
        return Int(count)
    }
}

/// Diagnostics (developer mode): how the app is doing, every second: CPU, memory, threads,
/// battery, storage, the database, and Gist's Syncthing. Copy puts it all on the clipboard, for a
/// bug report.
struct DiagnosticsView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var rows: [String: String] = [:]
    @State private var last = (cpu: CpuUse.processTime(), wall: ProcessInfo.processInfo.systemUptime)
    @State private var ticks = 0
    @State private var copied = false
    private let started = Date()
    private let timer = Timer.publish(every: 1, on: .main, in: .common).autoconnect()

    private static let sections: [(String, [(String, String)])] = [
        ("App", [("cpu", "CPU (all cores)"), ("cpu-core", "CPU (one core)"), ("threads", "Threads"), ("uptime", "Running for")]),
        ("Memory", [("footprint", "Used (footprint)"), ("available", "Left before iOS closes it"), ("phone-memory", "Phone's memory")]),
        ("Phone", [("battery", "Battery"), ("power-saver", "Low Power Mode"), ("thermal", "Temperature"), ("storage", "Free storage"),
                   ("database", "Database"), ("version", "Versions")]),
        ("Syncthing", [("syncthing", "Syncthing")]),
    ]

    var body: some View {
        Form {
            ForEach(Self.sections, id: \.0) { title, items in
                Section(title) {
                    ForEach(items, id: \.0) { key, name in
                        LabeledContent(name) {
                            Text(rows[key] ?? "…").monospacedDigit().multilineTextAlignment(.trailing)
                        }
                        .accessibilityIdentifier("diag:\(key)")
                    }
                }
            }
            Section {
                Button(copied ? "Copied" : "Copy") { copy() }.accessibilityIdentifier("diagnostics-copy")
                Button("Turn off developer mode", role: .destructive) {
                    DeveloperMode.isOn = false
                    NavMenu.shared.developerChanged()
                    dismiss()
                }
                .accessibilityIdentifier("developer-off")
            }
        }
        .navigationTitle("Diagnostics")
        .pageBar()
        .onAppear {
            UIDevice.current.isBatteryMonitoringEnabled = true
            update()
        }
        .onReceive(timer) { _ in update() }
    }

    private func update() {
        let cpu = CpuUse.processTime()
        let wall = ProcessInfo.processInfo.systemUptime
        let cores = ProcessInfo.processInfo.activeProcessorCount
        var r = rows
        r["cpu"] = String(format: "%.1f%% of %d cores", CpuUse.percent(cpu: cpu - last.cpu, wall: wall - last.wall, cores: cores), cores)
        r["cpu-core"] = String(format: "%.1f%%", CpuUse.ofOneCore(cpu: cpu - last.cpu, wall: wall - last.wall))
        last = (cpu, wall)
        r["threads"] = MemoryUse.threads().map(String.init) ?? "?"
        r["uptime"] = Self.duration(Date().timeIntervalSince(Self.launched))

        r["footprint"] = MemoryUse.footprint().map { Self.mb(Int64($0)) } ?? "?"
        r["available"] = Self.mb(Int64(os_proc_available_memory()))
        r["phone-memory"] = Self.mb(Int64(ProcessInfo.processInfo.physicalMemory))

        let device = UIDevice.current
        let level = device.batteryLevel < 0 ? "?" : "\(Int((device.batteryLevel * 100).rounded()))%"
        let charging = device.batteryState == .charging || device.batteryState == .full
        r["battery"] = level + (charging ? ", charging" : "")
        r["power-saver"] = ProcessInfo.processInfo.isLowPowerModeEnabled ? "On" : "Off"
        r["thermal"] = switch ProcessInfo.processInfo.thermalState {
        case .nominal: "Normal"
        case .fair: "Warm"
        case .serious: "Hot"
        case .critical: "Very hot"
        @unknown default: "?"
        }
        let home = URL(fileURLWithPath: NSHomeDirectory())
        if let v = try? home.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey, .volumeTotalCapacityKey]),
           let free = v.volumeAvailableCapacityForImportantUsage, let total = v.volumeTotalCapacity {
            r["storage"] = "\(Self.mb(free)) of \(Self.mb(Int64(total)))"
        }
        let db = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent(GistDB.fileName)
        r["database"] = ((try? FileManager.default.attributesOfItem(atPath: db.path))?[.size] as? Int64).map(Self.mb) ?? "?"
        let v = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "dev"
        r["version"] = "Gist \(v) · iOS \(device.systemVersion) · \(device.model)"
        rows = r
        if ticks % 5 == 0 { Task { await syncthing() } }
        ticks += 1
    }

    /// Gist's own Syncthing (automatic connections): whether it runs, and its memory and uptime.
    private func syncthing() async {
        var text: String
        if !SyncthingEngine.available {
            text = "Not in this build"
        } else if let api = AutoConnections.shared.api, AutoConnections.shared.isOn {
            if let h = try? await api.health() {
                var parts = ["Running"]
                if let m = h.memory { parts.append("Memory: \(Self.mb(Int64(m)))") }
                if let a = h.inUse { parts.append("In use: \(Self.mb(Int64(a)))") }
                if let g = h.goroutines { parts.append("Goroutines: \(g)") }
                if let u = h.uptime { parts.append("Running for: \(Self.duration(TimeInterval(u)))") }
                text = parts.joined(separator: "\n")
            } else {
                text = "Running, not answering"
            }
        } else {
            text = "Not running (automatic connections are off)"
        }
        rows["syncthing"] = text
    }

    private func copy() {
        UIPasteboard.general.string = Self.sections.map { title, items in
            ([title] + items.map { key, name in "  \(name): \(rows[key] ?? "?")" }).joined(separator: "\n")
        }.joined(separator: "\n")
        copied = true
    }

    /// When the app started (roughly: when this was first read).
    static let launched: Date = {
        var info = kinfo_proc()
        var size = MemoryLayout<kinfo_proc>.stride
        var mib: [Int32] = [CTL_KERN, KERN_PROC, KERN_PROC_PID, getpid()]
        guard sysctl(&mib, 4, &info, &size, nil, 0) == 0 else { return Date() }
        let t = info.kp_proc.p_starttime
        return Date(timeIntervalSince1970: Double(t.tv_sec) + Double(t.tv_usec) / 1_000_000)
    }()

    static func mb(_ bytes: Int64) -> String {
        bytes < 1024 * 1024 ? "\(bytes / 1024) KB" : String(format: "%.1f MB", Double(bytes) / 1_048_576)
    }

    static func duration(_ seconds: TimeInterval) -> String {
        let s = max(0, Int(seconds))
        switch s {
        case ..<60: return "\(s)s"
        case ..<3600: return "\(s / 60)m \(s % 60)s"
        case ..<86400: return "\(s / 3600)h \(s / 60 % 60)m"
        default: return "\(s / 86400)d \(s / 3600 % 24)h"
        }
    }
}
