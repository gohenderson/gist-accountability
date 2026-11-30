import GistCore
import SwiftUI

@main
struct GistApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate

    var body: some Scene {
        WindowGroup {
            RootView()
                .tint(Theme.primaryColor)
        }
    }
}

/// The start page of the profile you're on, with whatever's ringing (in any profile) shown
/// over it full screen.
struct RootView: View {
    @Environment(\.scenePhase) private var phase
    private var session: ProfileSession { .shared }

    var body: some View {
        let model = session.model
        StartView()
            .environment(model)
            .id(session.current) // a profile of its own: its pages start afresh
            .overlay { MenuDrawer() }
            .fullScreenCover(item: Binding(get: { session.run }, set: { if $0 == nil, let m = session.run?.model { m.running = nil } })) { run in
                RunView(request: run.request)
                    .environment(run.model)
                    .interactiveDismissDisabled()
            }
            .sheet(item: Binding(get: { session.taskDone }, set: { if $0 == nil, let m = session.taskDone?.model { m.justDone = nil } }),
                   onDismiss: { for m in session.all { m.doneWithTaskDone() } }) { done in
                TaskDoneSheet(task: done.task)
                    .environment(done.model)
                    .presentationDetents([.medium])
            }
            .sheet(item: Binding(get: { session.ringAgain }, set: { if $0 == nil, let m = session.ringAgain?.model { m.ringAgain = nil } }),
                   onDismiss: { for m in session.all { m.doneWithRingAgain() } }) { again in
                RingAgainSheet(checkin: again.task)
                    .environment(again.model)
                    .presentationDetents([.medium, .large])
            }
            .preferredColorScheme(model.colorScheme)
            .onChange(of: session.run?.id) { _, id in if id != nil { NavMenu.shared.close() } }
            .onChange(of: phase) { _, now in
                if now == .active { Task { await session.refreshAll() } }
                if now == .background { AutoConnections.shared.wentToBackground() }
            }
            .task { await AutoConnections.shared.run() }
            .task {
                #if DEBUG
                let args = ProcessInfo.processInfo.arguments
                if args.contains("-gist-demo") {
                    session.debugOnlyFirst()
                    session.model.loadDemo()
                    await AutoConnections.shared.setOn(false) // each test starts with them off
                }
                if args.contains("-gist-demo-tasks") { session.model.loadDemoTasks() }
                if args.contains("-gist-demo-comment") { session.model.debugPlantComment() }
                if args.contains("-gist-sync-test") { session.model.debugSyncTest() }
                if args.contains("-gist-invite-alex") { session.model.debugPlantInvite() }
                if args.contains("-gist-tablet") { session.model.debugPlantTablet() }
                if args.contains("-gist-auto-test") { await session.model.debugAutoTest() }
                if let i = args.firstIndex(of: "-gist-route"), i + 1 < args.count {
                    session.model.debugRoute = args[i + 1]
                }
                #endif
                await session.refreshAll()
                // Keep in step with your other devices and connections while Gist is open.
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 30_000_000_000)
                    if phase == .active { session.syncAll() }
                }
            }
            .alert("Gist", isPresented: Binding(get: { session.noticeModel != nil },
                                                set: { if !$0, let m = session.noticeModel { m.notice = nil } })) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(session.noticeModel?.notice ?? "")
            }
    }
}
