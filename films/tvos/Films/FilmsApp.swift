import SwiftUI

enum Theme {
    static let accent = Color(red: 0.506, green: 0.549, blue: 0.973)
    static let green = Color(red: 0.204, green: 0.78, blue: 0.349)
    static let orange = Color(red: 0.96, green: 0.62, blue: 0.2)
    static let posterW: CGFloat = 240
    static let posterH: CGFloat = 360
}

@main
struct FilmsApp: App {
    @StateObject private var api = Api.shared
    @StateObject private var prefs = Prefs.shared

    var body: some Scene {
        WindowGroup {
            Group {
                if api.signedIn {
                    if api.checking {
                        ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
                    } else {
                        RootView()
                    }
                } else {
                    LoginView()
                }
            }
            .task { await api.check() }
            .environmentObject(api)
            .environmentObject(prefs)
            .preferredColorScheme(.dark)
            .tint(Theme.accent)
        }
    }
}

struct RootView: View {
    var body: some View {
        TabView {
            Stacked { HomeView() }.tabItem { Text("Découvrir") }
            Stacked { BrowseView(kind: .movies) }.tabItem { Text("Films") }
            Stacked { BrowseView(kind: .upcoming) }.tabItem { Text("Bientôt") }
            Stacked { BrowseView(kind: .tv) }.tabItem { Text("Séries") }
            Stacked { DownloadsView() }.tabItem { Label("Téléchargements", systemImage: "arrow.down.circle") }
            Stacked { SearchView() }.tabItem { Image(systemName: "magnifyingglass") }
            Stacked { SettingsView() }.tabItem { Image(systemName: "gearshape") }
        }
    }
}

/// A tab with its own navigation (list -> film page).
struct Stacked<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        NavigationStack {
            content.navigationDestination(for: Item.self) { DetailView(item: $0) }
        }
    }
}
