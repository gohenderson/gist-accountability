import GistCore
import Observation
import SwiftUI

/// The menu that slides out from the left when you tap ☰ on any page (as on Android): a rail
/// of profile pictures down its left side (tap one to switch, + for a new profile), and the
/// places to go: the start page's Tasks, Backlog, Check-ins and Notes, Connections, This device, Backup, Profile settings, About · Donate, and
/// Diagnostics in developer mode. The page behind is
/// dimmed; tap it or ✕ to close.
@MainActor
@Observable
final class NavMenu {
    static let shared = NavMenu()

    enum Item: String, CaseIterable, Identifiable {
        case tasks, backlog, checkins, notes, connections, thisDevice, backup, settings, about, diagnostics
        var id: String { rawValue }

        var title: String {
            switch self {
            case .tasks: return "Tasks"
            case .backlog: return "Backlog"
            case .checkins: return "Check-ins"
            case .notes: return "Notes"
            case .connections: return "Connections"
            case .thisDevice: return "This device"
            case .backup: return "Backup"
            case .settings: return "Profile settings"
            case .about: return "About · Donate"
            case .diagnostics: return "Diagnostics"
            }
        }

        var icon: String {
            switch self {
            case .tasks: return "checkmark.circle"
            case .backlog: return "tray"
            case .checkins: return "alarm"
            case .notes: return "doc.text"
            case .connections: return "arrow.left.arrow.right"
            case .thisDevice: return "iphone"
            case .backup: return "arrow.down.doc"
            case .settings: return "gearshape"
            case .about: return "info.circle"
            case .diagnostics: return "gauge.with.dots.needle.67percent"
            }
        }

        /// The start page's tab it opens, if it's one.
        var tab: StartTab? {
            switch self {
            case .tasks: return .tasks
            case .backlog: return .backlog
            case .checkins: return .checkins
            case .notes: return .notes
            default: return nil
            }
        }

        /// The page it opens over the start page (a tab: none).
        var route: Route? {
            switch self {
            case .tasks, .backlog, .checkins, .notes: return nil
            case .connections: return .connections
            case .thisDevice: return .thisDevice
            case .backup: return .backup
            case .settings: return .settings
            case .about: return .about
            case .diagnostics: return .diagnostics
            }
        }
    }

    /// A page the start page's stack should show (it clears the request once it has).
    struct Request: Equatable {
        let route: Route?
        /// The start page's tab to show (the menu's Tasks, Backlog, Check-ins and Notes).
        let tab: StartTab?
        let serial: Int
    }

    private(set) var isOpen = false
    var request: Request?
    /// The menu's page you're on, if any (it's highlighted); on the start page, its tab.
    private(set) var here: Item? = nil
    /// You're on the start page (its tab says which item is highlighted).
    private(set) var atHome = true
    /// Developer mode is on: Diagnostics is in the menu.
    private(set) var developer = DeveloperMode.isOn

    /// Developer mode was turned on or off.
    func developerChanged() { developer = DeveloperMode.isOn }
    @ObservationIgnored private var serial = 0

    func open() { withAnimation(.easeOut(duration: 0.2)) { isOpen = true } }
    func close() { withAnimation(.easeOut(duration: 0.2)) { isOpen = false } }

    /// Opens [item]'s page; from one of the menu's pages to another, Back goes to the start
    /// page. The page you're on just closes the menu.
    func go(_ item: Item, tab current: StartTab) {
        close()
        guard !isHere(item, tab: current) else { return }
        serial += 1
        request = Request(route: item.route, tab: item.tab, serial: serial)
    }

    /// [item] is where you are: its page, or the start page on its tab ([current]).
    func isHere(_ item: Item, tab current: StartTab) -> Bool {
        if let t = item.tab { return atHome && t == current }
        return item == here
    }

    /// The start page's stack now shows [path].
    func showing(_ path: [Route]) {
        atHome = path.isEmpty
        if path.isEmpty {
            here = nil
        } else if path.count == 1 {
            here = Item.allCases.first { $0.route == path[0] }
        } else {
            here = nil
        }
    }
}

/// ☰, at the top left of every page.
struct MenuButton: View {
    var body: some View {
        Button { NavMenu.shared.open() } label: {
            Image(systemName: "line.3.horizontal")
        }
        .accessibilityLabel("Menu")
        .accessibilityIdentifier("menu")
    }
}

/// The menu itself, over everything on the start page's stack.
struct MenuDrawer: View {
    private var menu: NavMenu { .shared }
    private var session: ProfileSession { .shared }
    @State private var adding = false

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                if menu.isOpen {
                    Color.black.opacity(0.45)
                        .ignoresSafeArea()
                        .onTapGesture { menu.close() }
                        .accessibilityElement()
                        .accessibilityLabel("Close menu")
                        .accessibilityAddTraits(.isButton)
                        .accessibilityAction { menu.close() }
                        .accessibilityIdentifier("drawer-scrim")
                        .transition(.opacity)
                    panel
                        .frame(width: min(320, geo.size.width * 0.85))
                        .transition(.move(edge: .leading))
                }
            }
        }
        .allowsHitTesting(menu.isOpen || adding)
        .newProfileAlert(isPresented: $adding)
    }

    private var panel: some View {
        HStack(spacing: 0) {
            ScrollView {
                VStack(spacing: 12) {
                    ForEach(session.profiles) { p in
                        Button {
                            menu.close()
                            session.switchTo(p.id)
                        } label: {
                            ProfileAvatar(profile: p, size: 48)
                                .padding(4)
                                .overlay {
                                    if p.id == session.current { Circle().stroke(Theme.primaryColor, lineWidth: 2) }
                                }
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(railLabel(p))
                        .accessibilityAddTraits(p.id == session.current ? .isSelected : [])
                        .accessibilityIdentifier("drawer-profile:\(p.key)")
                    }
                    Button { adding = true } label: {
                        Image(systemName: "plus")
                            .font(.title2)
                            .foregroundStyle(Theme.primaryColor)
                            .frame(width: 48, height: 48)
                            .overlay(Circle().stroke(Theme.outline, lineWidth: 1))
                            .padding(4)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("New profile")
                    .accessibilityIdentifier("drawer-new-profile")
                }
                .padding(.horizontal, 8)
                .padding(.vertical, 12)
            }
            .scrollIndicators(.hidden)
            .background(Theme.surfaceVariant.ignoresSafeArea())

            ScrollView {
                VStack(alignment: .leading, spacing: 2) {
                    HStack {
                        Text(session.currentProfile.name)
                            .font(.title3.bold())
                            .lineLimit(2)
                            .accessibilityIdentifier("drawer-profile-name")
                        Spacer(minLength: 0)
                        Button { menu.close() } label: {
                            Image(systemName: "xmark").font(.title3).frame(width: 44, height: 44)
                        }
                        .accessibilityLabel("Close menu")
                        .accessibilityIdentifier("drawer-close")
                    }
                    .padding(.leading, 8)
                    .padding(.bottom, 12)
                    item(.tasks)
                    item(.backlog)
                    item(.checkins)
                    item(.notes)
                    Divider().padding(.vertical, 8)
                    item(.connections)
                    item(.thisDevice)
                    item(.backup)
                    Divider().padding(.vertical, 8)
                    item(.settings)
                    item(.about)
                    if menu.developer { item(.diagnostics) }
                }
                .padding(8)
            }
        }
        .background(Theme.surface.ignoresSafeArea())
        .shadow(radius: 8)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("drawer")
    }

    private func item(_ i: NavMenu.Item) -> some View {
        let tab = session.model.tab
        let here = menu.isHere(i, tab: tab)
        return Button { menu.go(i, tab: tab) } label: {
            HStack(spacing: 16) {
                Image(systemName: i.icon).frame(width: 28)
                Text(i.title).fontWeight(here ? .semibold : .regular)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 12)
            .frame(minHeight: 52)
            .foregroundStyle(here ? Theme.primaryColor : Color.primary)
            .background(here ? Theme.primaryContainer : Color.clear, in: RoundedRectangle(cornerRadius: 12))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(i.title)
        .accessibilityAddTraits(here ? .isSelected : [])
        .accessibilityRemoveTraits(here ? [] : .isSelected)
        // What the tests (and VoiceOver) go by: the selected trait alone wasn't reliable.
        .accessibilityValue(here ? "Current" : "")
        .accessibilityIdentifier("nav:\(i.rawValue)")
    }

    private func railLabel(_ p: Profile) -> String {
        if p.id == session.current { return "\(p.name) (this one)" }
        let n = session.waitingCount(p.id)
        return "\(p.name), switch to it" + (n > 0 ? ", \(n) waiting" : "")
    }
}
