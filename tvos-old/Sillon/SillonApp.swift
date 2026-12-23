import SwiftUI

@main
struct SillonApp: App {
    @StateObject private var api = Api.shared
    @StateObject private var player = Player.shared
    @StateObject private var looks = Looks.shared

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
            .environmentObject(looks)
            .environment(\.look, looks.current)
            .tint(looks.current.accent)
        }
    }
}

enum Tab: Hashable { case home, albums, artists, playlists, atmos, clips, search, nowPlaying }

@MainActor
final class Navigation: ObservableObject {
    static let shared = Navigation()
    @Published var tab: Tab = .home
    /// The song whose spectrum is shown over everything
    @Published var spectrum: SpectrumPick?
}

struct RootView: View {
    @EnvironmentObject var api: Api
    @EnvironmentObject var player: Player
    @StateObject private var nav = Navigation.shared
    @Environment(\.look) private var look

    var body: some View {
        TabView(selection: $nav.tab) {
            Stacked { switch UserDefaults.standard.string(forKey: "shot") { case "themes": ThemesView(); case "settings": SettingsView(); case "album": FirstAlbum(); case "artist": FirstArtist(); default: HomeView() } }
                .tabItem { Text("Accueil") }.tag(Tab.home)
            Stacked { AlbumsView() }
                .tabItem { Text("Albums") }.tag(Tab.albums)
            Stacked { ArtistsView() }
                .tabItem { Text("Artistes") }.tag(Tab.artists)
            Stacked { PlaylistsView() }
                .tabItem { Text("Playlists") }.tag(Tab.playlists)
            Stacked { AtmosView() }
                .tabItem { Text("Atmos") }.tag(Tab.atmos)
            Stacked { ClipsView() }
                .tabItem { Text("Clips") }.tag(Tab.clips)
            Stacked { SearchView() }
                .tabItem { Image(systemName: "magnifyingglass") }.tag(Tab.search)
            NowPlayingView()
                .tabItem { Image(systemName: player.isPlaying ? "speaker.wave.2.fill" : "play.circle") }.tag(Tab.nowPlaying)
        }
        .environmentObject(nav)
        .onPlayPauseCommand { player.toggle() }
        .background(look.bg.ignoresSafeArea())
        // the player is always on dark colours
        .preferredColorScheme(look.light && nav.tab != .nowPlaying ? .light : .dark)
        .task { await api.loadAtmos() }
        .task { await api.loadFavorites() }
        .task {
            let shot = UserDefaults.standard.string(forKey: "shot") ?? ""
            let tabs: [String: Tab] = ["albums": .albums, "artists": .artists, "clips": .clips, "atmos": .atmos, "playlists": .playlists, "search": .search]
            if let t = tabs[shot] { nav.tab = t }
            if shot.hasPrefix("play-") || shot == "spectre" {
                let songs = (try? await api.randomSongs()) ?? []
                let first = songs.filter { $0.title == "Nuit orange" }, rest = songs.filter { $0.title != "Nuit orange" }
                player.play((first + rest).map { api.track($0) })
                nav.tab = .nowPlaying
                if shot == "spectre", let s = first.first { nav.spectrum = SpectrumPick(id: s.id, title: s.title, artist: s.artist ?? "") }
            }
        }
        .fullScreenCover(item: $nav.spectrum) { SpectrumView(pick: $0) }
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
            Page { content }
                .navigationDestination(for: Route.self) { r in
                    Page { switch r {
                    case .album(let id): AlbumView(id: id)
                    case .atmosAlbum(let id): AtmosAlbumView(id: id)
                    case .artist(let id): ArtistView(id: id)
                    case .playlist(let id): PlaylistView(id: id)
                    case .settings: SettingsView()
                    case .themes: ThemesView()
                    } }
                }
        }
    }
}

/// The background of the theme behind a page.
struct Page<Content: View>: View {
    @ViewBuilder var content: Content
    @Environment(\.look) private var look
    var body: some View {
        content
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(look.bg.ignoresSafeArea())
            .toolbarColorScheme(look.darkBand ? .dark : nil, for: .tabBar)
    }
}

struct FirstAlbum: View {
    @EnvironmentObject var api: Api
    var body: some View { Loader(load: { try await api.albumList("alphabeticalByName") }) { AlbumView(id: $0[2].id) } }
}
struct FirstArtist: View {
    @EnvironmentObject var api: Api
    var body: some View { Loader(load: { try await api.artists() }) { ArtistView(id: $0.first { $0.name == "Nova Ray" }!.id) } }
}
