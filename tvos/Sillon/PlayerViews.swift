import AVFoundation
import SwiftUI

struct AtmosView: View {
    @EnvironmentObject var api: Api
    @Environment(\.look) private var look

    var body: some View {
        ScrollView {
            Banner("Dolby Atmos")
            if api.atmosAlbums.isEmpty {
                VStack(spacing: 20) {
                    Image(systemName: "hifispeaker.2").font(.system(size: 80)).foregroundStyle(.secondary)
                    Text("Aucun album Dolby Atmos").font(.title3)
                    Text("Les albums du dossier « Mes Dolby Atmos » apparaissent ici.\nUn cœur sur un album Apple Music en Atmos l'y télécharge.")
                        .multilineTextAlignment(.center).foregroundStyle(.secondary)
                    if let note = api.atmosNote {
                        Text(note).multilineTextAlignment(.center).foregroundStyle(Theme.atmosBlue).padding(.top, 20)
                    }
                    if api.atmosIndexing { ProgressView().padding(.top, 10) }
                }
                .padding(.top, 60)
                .foregroundStyle(look.text, look.dim)
                .frame(maxWidth: .infinity)
            } else {
                TileGrid(items: api.atmosAlbums) { AtmosTile(album: $0) }
            }
        }
        .scrollClipDisabled()
        .task {
            await api.loadAtmos()
            // While the server reads the folder, the list fills in by itself
            while api.atmosIndexing && !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                await api.loadAtmos()
            }
        }
    }
}

struct AtmosAlbumView: View {
    @EnvironmentObject var api: Api
    @EnvironmentObject var player: Player
    let id: String

    var body: some View {
        Loader(load: { try await api.atmosAlbum(id) }) { album in
            let songs = album.songs ?? []
            let tracks = { songs.map { api.track($0, album: album) } }
            ScrollView {
                VStack(alignment: .leading, spacing: 40) {
                    Header(cover: api.atmosCover(album.id, size: 800), title: album.name, subtitle: album.artist,
                           info: [album.year > 0 ? String(album.year) : nil, songCountText(songs.count, album.duration)]
                               .compactMap { $0 }.joined(separator: " · "),
                           quality: "atmos") {
                        HStack(spacing: 30) {
                            PlayButtons(tracks: tracks)
                            if let lib = album.libraryId {
                                NavigationLink(value: Route.album(lib)) { Label("Version Lossless", systemImage: "opticaldisc") }
                                    .buttonStyle(PillStyle())
                            }
                        }
                    }
                    VStack(spacing: 0) {
                        ForEach(Array(songs.enumerated()), id: \.element.id) { i, s in
                            TrackRow(number: s.track > 0 ? String(s.track) : "", title: s.title,
                                     subtitle: s.artist != album.artist ? s.artist : nil, duration: s.duration,
                                     playing: player.current?.url.lastPathComponent == s.id) {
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

/// The player: the cover, or the object of the song's quality, over the colours of the cover.
struct NowPlayingView: View {
    @EnvironmentObject var player: Player
    @Environment(\.look) private var look
    @AppStorage("playerSkin") private var skin = "objet"
    @AppStorage("playerLyrics") private var words = false
    @EnvironmentObject var api: Api
    @EnvironmentObject var nav: Navigation

    var body: some View {
        if let t = player.current {
            full(t)
                .environment(\.look, look.onCover)
                .environment(\.colorScheme, .dark)
        } else {
            VStack(spacing: 20) {
                Image(systemName: "music.note").font(.system(size: 80)).foregroundStyle(.white.opacity(0.6))
                Text("Rien en lecture").font(.title3).foregroundStyle(.white)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color.black.ignoresSafeArea())
        }
    }

    private func full(_ t: Track) -> some View {
        let total = max(player.duration, 1)
        let progress = min(max(player.position / total, 0), 1)
        return HStack(alignment: .center, spacing: 70) {
            VStack(spacing: 34) {
                if skin == "objet" {
                    SpinObject(track: big(t), progress: progress, playing: player.isPlaying)
                } else {
                    CoverImage(url: big(t).cover, size: 600).shadow(color: .black.opacity(0.5), radius: 30, y: 12)
                        .frame(width: 660)
                }
                VStack(spacing: 10) {
                    Capsule().fill(.white.opacity(0.25)).frame(width: 640, height: 8)
                        .overlay(alignment: .leading) { Capsule().fill(.white).frame(width: max(8, 640 * progress)) }
                    HStack {
                        Text(player.position.clock)
                        Spacer()
                        Text("-" + max(player.duration - player.position, 0).clock)
                    }
                    .font(.caption).foregroundStyle(.white.opacity(0.72)).monospacedDigit()
                }
                .frame(width: 640)
                HStack(spacing: 24) {
                    Button { player.previous() } label: { Image(systemName: "backward.fill") }
                    Button { player.toggle() } label: { Image(systemName: player.isPlaying ? "pause.fill" : "play.fill") }
                    Button { player.next() } label: { Image(systemName: "forward.fill") }
                    Button { skin = skin == "objet" ? "original" : "objet" } label: {
                        Text(skin == "objet" ? "Voir la pochette" : "Voir l'objet").font(.callout)
                    }
                }
                .buttonStyle(PillStyle())
            }
            .focusSection()

            VStack(alignment: .leading, spacing: 14) {
                Text(look.upper ? t.title.uppercased() : t.title).font(look.title(54)).foregroundStyle(.white).lineLimit(2)
                Text(t.artist).font(.title3).foregroundStyle(.white.opacity(0.85)).lineLimit(1)
                Text(t.album).foregroundStyle(.white.opacity(0.65)).lineLimit(1)
                HStack(spacing: 24) {
                    Badge(quality: t.quality)
                    OutputInfo(atmos: t.atmos)
                }
                .padding(.top, 6)
                if !t.songId.isEmpty { // a song of the library, not a Dolby Atmos version
                    HStack(spacing: 24) {
                        Button { words.toggle() } label: { Label(words ? "À suivre" : "Paroles", systemImage: words ? "list.bullet" : "quote.bubble") }
                        Button { api.toggleFavorite(t.songId) } label: { Image(systemName: api.favorites.contains(t.songId) ? "heart.fill" : "heart") }
                        Button { nav.spectrum = SpectrumPick(id: t.songId, title: t.title, artist: t.artist) } label: { Label("Spectre", systemImage: "waveform") }
                    }
                    .font(.callout)
                    .buttonStyle(PillStyle())
                    .padding(.top, 16)
                }
                if words && !t.songId.isEmpty {
                    LyricsView(songId: t.songId)
                } else {
                Text("À suivre").font(.headline).foregroundStyle(.white).padding(.top, 26)
                ScrollView {
                    VStack(spacing: 0) {
                        ForEach(Array(player.queue.enumerated()).dropFirst(player.index + 1).prefix(50), id: \.element.id) { i, q in
                            TrackRow(number: "", title: q.title, subtitle: q.artist, duration: q.duration) { player.jump(to: i) }
                        }
                    }
                }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .focusSection()
        }
        .padding(.horizontal, 60)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background {
            ZStack {
                Color.black
                AsyncImage(url: t.cover) { img in img.resizable().aspectRatio(contentMode: .fill) } placeholder: { Color.black }
                    .blur(radius: 90)
                Color.black.opacity(0.5)
            }
            .ignoresSafeArea()
        }
    }

    /// The same song with a larger cover.
    private func big(_ t: Track) -> Track {
        guard let u = t.cover, var c = URLComponents(url: u, resolvingAgainstBaseURL: false) else { return t }
        c.queryItems = c.queryItems?.map { $0.name == "size" ? URLQueryItem(name: "size", value: "1000") : $0 }
        return Track(id: t.id, songId: t.songId, title: t.title, artist: t.artist, album: t.album, cover: c.url ?? u, url: t.url,
                     fallback: t.fallback, duration: t.duration, atmos: t.atmos, quality: t.quality)
    }
}

/// How many channels the Apple TV sends: with Dolby Atmos on, more than 2.
struct OutputInfo: View {
    let atmos: Bool
    @EnvironmentObject var player: Player
    @State private var channels = AVAudioSession.sharedInstance().outputNumberOfChannels
    var body: some View {
        Group {
            if atmos {
                Text(channels > 2 ? "Sortie Atmos (\(channels) canaux)" : "Sortie stéréo : Atmos non actif")
                    .foregroundStyle(channels > 2 ? Theme.atmosBlue : .orange)
            } else {
                Text(channels <= 2 ? "Sortie stéréo" : "Sortie \(channels) canaux")
                    .foregroundStyle(.secondary)
            }
        }
        .font(.caption)
        .task(id: atmos) {
            while !Task.isCancelled {
                channels = AVAudioSession.sharedInstance().outputNumberOfChannels
                try? await Task.sleep(nanoseconds: 2_000_000_000)
            }
        }
    }
}

struct SettingsView: View {
    @EnvironmentObject var api: Api
    @EnvironmentObject var player: Player
    @EnvironmentObject var looks: Looks
    @AppStorage("playerSkin") private var skin = "objet"

    var body: some View {
        VStack(spacing: 0) {
            Banner("Réglages")
            list
        }
    }

    private var list: some View {
        List {
            Section("Apparence") {
                NavigationLink(value: Route.themes) { LabeledContent("Thème", value: looks.current.name) }
                Button { skin = skin == "objet" ? "original" : "objet" } label: {
                    LabeledContent("Lecteur", value: skin == "objet" ? "Objet (vinyle, CD, cassette)" : "Pochette")
                }
            }
            Section("Compte") {
                LabeledContent("Serveur", value: api.server)
                LabeledContent("Utilisateur", value: api.user)
                Button("Se déconnecter", role: .destructive) {
                    player.stop()
                    api.signOut()
                }
            }
            Section("Son") {
                LabeledContent("Canaux de sortie", value: "\(AVAudioSession.sharedInstance().outputNumberOfChannels) (max. \(AVAudioSession.sharedInstance().maximumOutputNumberOfChannels))")
                LabeledContent("Sortie", value: AVAudioSession.sharedInstance().currentRoute.outputs.map(\.portName).joined(separator: ", "))
                Text("Pour le Dolby Atmos : Réglages de l'Apple TV › Vidéo et audio › Format audio › Dolby Atmos activé, et l'ampli branché en HDMI.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Section("Bibliothèque") {
                LabeledContent("Albums Dolby Atmos", value: String(api.atmosAlbums.count))
                Button("Actualiser") { Task { await api.loadAtmos() } }
            }
            Section {
                LabeledContent("Version", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "")
            }
        }
        .frame(maxWidth: 1200)
    }
}
