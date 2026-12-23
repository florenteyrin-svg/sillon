import SwiftUI

struct LoginView: View {
    @EnvironmentObject var api: Api
    @State private var server = UserDefaults.standard.string(forKey: "server") ?? ""
    @State private var user = UserDefaults.standard.string(forKey: "user") ?? ""
    @State private var password = ""
    @State private var busy = false
    @State private var error: String?
    @Environment(\.look) private var look

    var body: some View {
        VStack(spacing: 40) {
            Image(systemName: "opticaldisc.fill").font(.system(size: 120)).foregroundStyle(look.accent)
            Text("Sillon").font(.largeTitle.bold())
            VStack(spacing: 24) {
                TextField("Adresse du serveur (ex. 192.168.1.20:4747)", text: $server)
                    .textContentType(.URL).autocorrectionDisabled()
                TextField("Utilisateur", text: $user).textContentType(.username).autocorrectionDisabled()
                SecureField("Mot de passe", text: $password).textContentType(.password)
            }
            .frame(width: 900)
            if let error { Text(error).foregroundStyle(look.accent) }
            Button {
                Task { await signIn() }
            } label: {
                if busy { ProgressView() } else { Text("Se connecter").frame(width: 400) }
            }
            .disabled(busy || server.isEmpty || user.isEmpty || password.isEmpty)
        }
        .padding(80)
    }

    private func signIn() async {
        busy = true
        error = nil
        var address = server.trimmingCharacters(in: .whitespaces)
        // A local address without "http" is most likely plain http (no certificate on the box)
        if !address.lowercased().hasPrefix("http"),
           address.hasPrefix("192.168.") || address.hasPrefix("10.") || address.hasPrefix("172.") || address.contains(".local") || address.contains(":") {
            address = "http://" + address
        }
        do {
            try await api.signIn(server: address, user: user, password: password)
        } catch {
            self.error = error.localizedDescription
        }
        busy = false
    }
}

struct HomeView: View {
    @EnvironmentObject var api: Api
    @State private var newest: [Album] = []
    @State private var recent: [Album] = []
    @State private var frequent: [Album] = []
    @State private var random: [Album] = []

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 30) {
                Banner(title: "Accueil") {
                    NavigationLink(value: Route.settings) { Label("Réglages", systemImage: "gearshape") }.buttonStyle(PillStyle())
                }
                Shelf(title: "Ajoutés récemment", items: newest) { AlbumTile(album: $0) }
                Shelf(title: "Dolby Atmos", items: Array(api.atmosAlbums.prefix(30))) { AtmosTile(album: $0) }
                Shelf(title: "Écoutés récemment", items: recent) { AlbumTile(album: $0) }
                Shelf(title: "Les plus écoutés", items: frequent) { AlbumTile(album: $0) }
                Shelf(title: "Au hasard", items: random) { AlbumTile(album: $0) }
            }
            .padding(.bottom, 40)
        }
        .scrollClipDisabled()
        .task {
            async let n = try? api.albumList("newest", size: 30)
            async let r = try? api.albumList("recent", size: 30)
            async let f = try? api.albumList("frequent", size: 30)
            async let x = try? api.albumList("random", size: 30)
            newest = await n ?? []
            recent = await r ?? []
            frequent = await f ?? []
            random = await x ?? []
            await api.loadAtmos()
        }
    }
}

struct AlbumsView: View {
    @EnvironmentObject var api: Api
    @State private var albums: [Album] = []
    @State private var sort = "alphabeticalByArtist"
    @State private var done = false
    @State private var loading = false

    var body: some View {
        ScrollView {
            Banner("Albums")
            Picker("Trier", selection: $sort) {
                Text("Artiste").tag("alphabeticalByArtist")
                Text("Titre").tag("alphabeticalByName")
                Text("Ajout").tag("newest")
                Text("Année").tag("byYear")
            }
            .pickerStyle(.segmented)
            .frame(width: 900)
            TileGrid(items: albums, onLast: { Task { await more() } }) { AlbumTile(album: $0) }
        }
        .scrollClipDisabled()
        .task(id: sort) {
            albums = []
            done = false
            await more()
        }
    }

    private func more() async {
        guard !done, !loading else { return }
        loading = true
        defer { loading = false }
        let page = (try? await api.albumList(sort, size: 120, offset: albums.count)) ?? []
        if page.count < 120 { done = true }
        let known = Set(albums.map(\.id))
        albums += page.filter { !known.contains($0.id) }
    }
}

struct ArtistsView: View {
    @EnvironmentObject var api: Api
    var body: some View {
        Loader(load: { try await api.artists() }) { artists in
            VStack(spacing: 0) { Banner("Artistes", subtitle: "\(artists.count) artiste\(artists.count > 1 ? "s" : "")"); List(artists) { a in
                NavigationLink(value: Route.artist(a.id)) {
                    HStack {
                        Text(a.name)
                        Spacer()
                        if let n = a.albumCount { Text("\(n) album\(n > 1 ? "s" : "")").foregroundStyle(.secondary) }
                    }
                }
            } }
        }
    }
}

struct ArtistView: View {
    @EnvironmentObject var api: Api
    @EnvironmentObject var player: Player
    @EnvironmentObject var nav: Navigation
    @Environment(\.look) private var look
    let id: String

    var body: some View {
        Loader(load: { try await api.artist(id) }) { artist in
            ScrollView {
                VStack(alignment: .leading, spacing: 30) {
                    let kinds = AlbumKind.split(artist.album ?? [])
                    HStack(spacing: 40) {
                        CoverImage(url: api.url("/api/artist-image/" + artist.id), size: 220, form: .round)
                        VStack(alignment: .leading, spacing: 8) {
                            Text(look.upper ? artist.name.uppercased() : artist.name).font(look.title(62)).foregroundStyle(look.text)
                            Text(kinds.map(\.count).joined(separator: " · ")).font(.callout).foregroundStyle(look.dim)
                        }
                        Spacer()
                        Button {
                            Task { await shuffle(artist) }
                        } label: { Label("Aléatoire", systemImage: "shuffle") }
                        .buttonStyle(PillStyle())
                    }
                    .padding(.horizontal, 60)
                    .focusSection()
                    // Sorted like the folders: Albums, Singles, Compilations
                    ForEach(kinds) { k in
                        SectionTitle(k.id).padding(.horizontal, 60)
                        TileGrid(items: k.albums) { AlbumTile(album: $0, showYear: true) }
                    }
                }
                .padding(.vertical, 40)
            }
        }
    }

    private func shuffle(_ artist: Artist) async {
        var songs: [Song] = []
        for a in artist.album ?? [] {
            songs += (try? await api.album(a.id).song) ?? []
        }
        guard !songs.isEmpty else { return }
        player.playShuffled(songs.map { api.track($0) })
        nav.tab = .nowPlaying
    }
}

struct AlbumView: View {
    @EnvironmentObject var api: Api
    @EnvironmentObject var player: Player
    let id: String

    var body: some View {
        Loader(load: { try await api.album(id) }) { album in
            let songs = album.song ?? []
            let tracks = { songs.map { api.track($0, albumName: album.name) } }
            let atmos = api.atmosByLibrary[album.id]
            let atmosPlay: (() async -> [Track])? = atmos.map { a in { await atmosTracks(a) } }
            ScrollView {
                VStack(alignment: .leading, spacing: 40) {
                    Header(cover: api.cover(album.id, size: 800), title: album.name, subtitle: album.artist,
                           info: [album.year.map(String.init), songCountText(songs.count, Double(album.duration ?? 0))]
                               .compactMap { $0 }.joined(separator: " · "),
                           quality: album.quality) {
                        PlayButtons(tracks: tracks, atmos: atmosPlay)
                    }
                    if let atmos {
                        Text("Version Dolby Atmos disponible (\(atmos.songCount) titre\(atmos.songCount > 1 ? "s" : ""))")
                            .font(.caption).foregroundStyle(Theme.atmosBlue).padding(.horizontal, 60)
                    }
                    VStack(spacing: 0) {
                        ForEach(Array(songs.enumerated()), id: \.element.id) { i, s in
                            TrackRow(number: s.track.map(String.init) ?? "", title: s.title,
                                     subtitle: s.artist != album.artist ? s.artist : nil, duration: Double(s.duration ?? 0),
                                     playing: player.current?.songId == s.id, song: s) {
                                player.play(tracks(), from: i)
                            }
                        }
                    }
                    .padding(.horizontal, 60)
                }
                .padding(.vertical, 40)
            }
        }
    }

    private func atmosTracks(_ a: AtmosAlbum) async -> [Track] {
        guard let full = try? await api.atmosAlbum(a.id) else { return [] }
        return (full.songs ?? []).map { api.track($0, album: full) }
    }
}

struct PlaylistsView: View {
    @EnvironmentObject var api: Api
    var body: some View {
        Loader(load: { try await api.playlists() }) { lists in
            ScrollView {
                Banner("Playlists")
                TileGrid(items: lists) { p in
                    Tile(route: .playlist(p.id), cover: api.cover(p.coverArt ?? p.id, size: 400), title: p.name,
                         subtitle: p.songCount.map { "\($0) titre\($0 > 1 ? "s" : "")" }, tracks: { await api.playlistTracks(p.id) })
                }
            }
            .scrollClipDisabled()
        }
    }
}

struct PlaylistView: View {
    @EnvironmentObject var api: Api
    @EnvironmentObject var player: Player
    let id: String

    var body: some View {
        Loader(load: { try await api.playlist(id) }) { p in
            let songs = p.entry ?? []
            let tracks = { songs.map { api.track($0) } }
            ScrollView {
                VStack(alignment: .leading, spacing: 40) {
                    Header(cover: api.cover(p.coverArt ?? p.id, size: 800), title: p.name, subtitle: nil,
                           info: songCountText(songs.count, Double(p.duration ?? 0)), quality: nil) {
                        PlayButtons(tracks: tracks)
                    }
                    VStack(spacing: 0) {
                        ForEach(Array(songs.enumerated()), id: \.offset) { i, s in
                            TrackRow(number: String(i + 1), title: s.title, subtitle: s.artist, duration: Double(s.duration ?? 0),
                                     playing: player.current?.songId == s.id, song: s) {
                                player.play(tracks(), from: i)
                            }
                        }
                    }
                    .padding(.horizontal, 60)
                }
                .padding(.vertical, 40)
            }
        }
    }
}

struct SearchView: View {
    @EnvironmentObject var api: Api
    @EnvironmentObject var player: Player
    @State private var query = UserDefaults.standard.string(forKey: "shot") == "search" ? "nova" : ""
    @State private var result: SubsonicResponse.Search?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 30) {
                if let r = result {
                    Shelf(title: "Artistes", items: r.artist ?? []) { ArtistTile(artist: $0) }
                    ForEach(AlbumKind.split(r.album ?? [])) { k in
                        Shelf(title: k.id, items: k.albums) { AlbumTile(album: $0, size: 220, form: .square) }
                    }
                    let songs = r.song ?? []
                    if !songs.isEmpty {
                        SectionTitle("Titres").padding(.horizontal, 60)
                        VStack(spacing: 0) {
                            ForEach(Array(songs.enumerated()), id: \.element.id) { i, s in
                                TrackRow(number: "", title: s.title, subtitle: [s.artist, s.album].compactMap { $0 }.joined(separator: " · "),
                                         duration: Double(s.duration ?? 0), playing: player.current?.songId == s.id, song: s) {
                                    player.play(songs.map { api.track($0) }, from: i)
                                }
                            }
                        }
                        .padding(.horizontal, 60)
                    }
                }
            }
        }
        .searchable(text: $query, prompt: "Artistes, albums, titres")
        .task(id: query) {
            let q = query.trimmingCharacters(in: .whitespaces)
            guard q.count >= 2 else { result = nil; return }
            try? await Task.sleep(nanoseconds: 350_000_000)
            if Task.isCancelled { return }
            result = try? await api.search(q)
        }
    }
}
