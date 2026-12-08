import SwiftUI

@main
struct SillonApp: App {
    @StateObject private var api = Api.shared
    @StateObject private var player = Player.shared

    var body: some Scene {
        WindowGroup {
            Group {
                if api.signedIn {
                    RootView()
                } else {
                    LoginView()
                }
            }
            .environmentObject(api)
            .environmentObject(player)
            .preferredColorScheme(.dark)
            .tint(Theme.accent)
        }
    }
}

enum Tab: Hashable { case home, albums, artists, playlists, atmos, search, nowPlaying, settings }

@MainActor
final class Navigation: ObservableObject {
    static let shared = Navigation()
    @Published var tab: Tab = .home
}

struct RootView: View {
    @EnvironmentObject var api: Api
    @EnvironmentObject var player: Player
    @StateObject private var nav = Navigation.shared

    var body: some View {
        TabView(selection: $nav.tab) {
            Stacked { HomeView() }
                .tabItem { Text("Accueil") }.tag(Tab.home)
            Stacked { AlbumsView() }
                .tabItem { Text("Albums") }.tag(Tab.albums)
            Stacked { ArtistsView() }
                .tabItem { Text("Artistes") }.tag(Tab.artists)
            Stacked { PlaylistsView() }
                .tabItem { Text("Playlists") }.tag(Tab.playlists)
            Stacked { AtmosView() }
                .tabItem { Text("Dolby Atmos") }.tag(Tab.atmos)
            Stacked { SearchView() }
                .tabItem { Image(systemName: "magnifyingglass") }.tag(Tab.search)
            NowPlayingView()
                .tabItem { Image(systemName: player.isPlaying ? "speaker.wave.2.fill" : "play.circle") }.tag(Tab.nowPlaying)
            Stacked { SettingsView() }
                .tabItem { Image(systemName: "gearshape") }.tag(Tab.settings)
        }
        .environmentObject(nav)
        .onPlayPauseCommand { player.toggle() }
        .task { await api.loadAtmos() }
        .alert("Lecture", isPresented: Binding(get: { player.message != nil }, set: { if !$0 { player.message = nil } })) {
            Button("OK") { player.message = nil }
        } message: {
            Text(player.message ?? "")
        }
    }
}

/// A tab with its own navigation (album → artist → album...).
struct Stacked<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        NavigationStack {
            content
                .navigationDestination(for: Route.self) { r in
                    switch r {
                    case .album(let id): AlbumView(id: id)
                    case .atmosAlbum(let id): AtmosAlbumView(id: id)
                    case .artist(let id): ArtistView(id: id)
                    case .playlist(let id): PlaylistView(id: id)
                    }
                }
        }
    }
}
