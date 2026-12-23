import SwiftUI

enum Theme {
    static let atmosBlue = Color(red: 0.357, green: 0.553, blue: 0.937)
    static let tile: CGFloat = 260
}

struct CoverImage: View {
    /// Covers take the corners of the theme; in the search albums are always square and artists always round.
    enum Form { case theme, square, round }
    let url: URL?
    var size: CGFloat = Theme.tile
    var form = Form.theme
    @Environment(\.look) private var look

    var body: some View {
        AsyncImage(url: url, transaction: Transaction(animation: .easeOut(duration: 0.2))) { phase in
            if case .success(let img) = phase {
                img.resizable().aspectRatio(contentMode: .fill)
            } else {
                ZStack {
                    look.card
                    Image(systemName: form == .round ? "person.fill" : "music.note").font(.system(size: size / 4)).foregroundStyle(look.dim)
                }
            }
        }
        .frame(width: size, height: size)
        .clipped()
        .clipShape(shape)
        .overlay { if let ring = look.ring { shape.strokeBorder(ring, lineWidth: look.ringWidth) } }
        .background { if let shadow = look.hardShadow, form != .round { Rectangle().fill(shadow).offset(x: 8, y: 8) } }
    }

    private var shape: RoundedRectangle {
        // the corner follows the size of the cover, round covers stay round
        if form == .round { return RoundedRectangle(cornerRadius: size / 2, style: .circular) }
        if form == .square { return RoundedRectangle(cornerRadius: min(look.radius, 8), style: .continuous) }
        return RoundedRectangle(cornerRadius: min(look.radius * max(1, min(size / Theme.tile, 1.5)), size / 2), style: look.radius >= 1000 ? .circular : .continuous)
    }
}

/// The discreet quality line, the same as on the phone and the PC: thin icon and small dimmed capitals.
struct Badge: View {
    let quality: String?
    @Environment(\.look) private var look

    private var label: (String, String)? {
        switch quality {
        case "atmos": ("DOLBY ATMOS", "hifispeaker.2")
        case "hires": ("HI-RES", "waveform")
        case "cd": ("LOSSLESS", "opticaldisc")
        case "lossy": ("STANDARD", "chart.bar")
        default: nil
        }
    }

    var body: some View {
        if let (text, icon) = label {
            HStack(spacing: 7) {
                Image(systemName: icon)
                Text(text).tracking(1.5)
            }
            .font(.system(size: 18, weight: .semibold)).foregroundStyle(look.dim.opacity(0.85)).lineLimit(1)
        }
    }
}

struct Tile: View {
    let route: Route
    let cover: URL?
    let title: String
    let subtitle: String?
    var atmos = false
    var quality: String? = nil
    var size: CGFloat = Theme.tile
    var form = CoverImage.Form.theme
    /// What a long press plays without opening the page
    var tracks: (() async -> [Track])? = nil
    @EnvironmentObject var player: Player
    @Environment(\.look) private var look

    var body: some View {
        NavigationLink(value: route) {
            VStack(alignment: .leading, spacing: 10) {
                CoverImage(url: cover, size: size, form: form)
                    .overlay(alignment: look.radius >= 1000 && form == .theme ? .top : .topTrailing) {
                        if atmos {
                            Image(systemName: "hifispeaker.2.fill").font(.caption).foregroundStyle(.white)
                                .padding(8).background(Theme.atmosBlue, in: Circle()).padding(8)
                        }
                    }
                Text(title).font(.callout).foregroundStyle(look.text).lineLimit(1)
                if let subtitle { Text(subtitle).font(.caption).foregroundStyle(look.dim).lineLimit(1) }
                Badge(quality: quality)
            }
            .frame(width: size)
        }
        .buttonStyle(.borderless)
        .contextMenu {
            if let tracks {
                Button { Task { player.play(await tracks()) } } label: { Label("Lire", systemImage: "play.fill") }
                Button { Task { player.playShuffled(await tracks()) } } label: { Label("Lecture aléatoire", systemImage: "shuffle") }
                Button { Task { player.playNext(await tracks()) } } label: { Label("Lire ensuite", systemImage: "text.insert") }
            }
        }
    }
}

/// An artist: the photo in a circle, bigger than the covers, so that it is not taken for an album.
struct ArtistTile: View {
    static let size: CGFloat = 300
    @EnvironmentObject var api: Api
    @Environment(\.look) private var look
    let artist: Artist
    var body: some View {
        NavigationLink(value: Route.artist(artist.id)) {
            VStack(spacing: 14) {
                CoverImage(url: api.url("/api/artist-image/" + artist.id), size: Self.size, form: .round)
                Text(artist.name).font(.headline).foregroundStyle(look.text).lineLimit(2).multilineTextAlignment(.center)
            }
            .frame(width: Self.size)
        }
        .buttonStyle(.borderless)
    }
}

struct AlbumTile: View {
    @EnvironmentObject var api: Api
    let album: Album
    var size: CGFloat = Theme.tile
    var form = CoverImage.Form.theme
    /// The year instead of the artist (the artist's own page)
    var showYear = false
    var body: some View {
        Tile(route: .album(album.id), cover: api.cover(album.id, size: 400), title: album.name,
             subtitle: showYear ? album.year.flatMap { $0 > 0 ? String($0) : nil } : album.artist,
             atmos: api.atmosByLibrary[album.id] != nil, quality: album.quality, size: size, form: form,
             tracks: { await api.albumTracks(album.id) })
    }
}

struct AtmosTile: View {
    @EnvironmentObject var api: Api
    let album: AtmosAlbum
    var body: some View {
        Tile(route: .atmosAlbum(album.id), cover: api.atmosCover(album.id, size: 400), title: album.name, subtitle: album.artist, atmos: true, quality: "atmos")
    }
}

/// A titled row scrolling sideways.
struct Shelf<Item: Identifiable, Cell: View>: View {
    let title: String
    let items: [Item]
    @ViewBuilder let cell: (Item) -> Cell

    var body: some View {
        if !items.isEmpty {
            VStack(alignment: .leading, spacing: 20) {
                SectionTitle(title).padding(.horizontal, 60)
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 48) {
                        ForEach(items) { cell($0) }
                    }
                    .padding(.horizontal, 60)
                    .padding(.vertical, 30)
                }
            }
        }
    }
}

struct TileGrid<Item: Identifiable, Cell: View>: View {
    let items: [Item]
    var onLast: (() -> Void)? = nil
    @ViewBuilder let cell: (Item) -> Cell

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: Theme.tile), spacing: 48)], alignment: .leading, spacing: 60) {
            ForEach(items) { item in
                cell(item).onAppear { if item.id == items.last?.id { onLast?() } }
            }
        }
        .padding(.horizontal, 60)
        .padding(.vertical, 30)
    }
}

struct TrackRow: View {
    let number: String
    let title: String
    let subtitle: String?
    let duration: Double
    var playing = false
    /// The library song of this row: a long press opens its menu
    var song: Song? = nil
    let action: () -> Void
    @EnvironmentObject var api: Api
    @EnvironmentObject var player: Player
    @EnvironmentObject var nav: Navigation
    @Environment(\.look) private var look

    var body: some View {
        Button(action: action) {
            HStack(spacing: 24) {
                Group {
                    if playing { Image(systemName: "speaker.wave.2.fill").foregroundStyle(look.accent) }
                    else { Text(number).foregroundStyle(.secondary) }
                }
                .frame(width: 60, alignment: .trailing)
                VStack(alignment: .leading, spacing: 4) {
                    Text(title).lineLimit(1)
                    if let subtitle, !subtitle.isEmpty { Text(subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                }
                Spacer()
                if let song, api.favorites.contains(song.id) { Image(systemName: "heart.fill").font(.caption).foregroundStyle(.secondary) }
                Text(duration.clock).foregroundStyle(.secondary).monospacedDigit()
            }
        }
        .buttonStyle(RowStyle())
        .contextMenu {
            if let song {
                Button { player.playNext([api.track(song)]) } label: { Label("Lire ensuite", systemImage: "text.insert") }
                Button { api.toggleFavorite(song.id) } label: {
                    api.favorites.contains(song.id) ? Label("Retirer des favoris", systemImage: "heart.slash") : Label("Ajouter aux favoris", systemImage: "heart")
                }
                Button { nav.spectrum = SpectrumPick(id: song.id, title: song.title, artist: song.artist ?? "") } label: {
                    Label("Voir son spectre", systemImage: "waveform.path.ecg.rectangle")
                }
            }
        }
    }
}

/// Loading / error / content.
struct Loader<T, Content: View>: View {
    let load: () async throws -> T
    @ViewBuilder let content: (T) -> Content
    @State private var value: T?
    @State private var error: String?

    var body: some View {
        Group {
            if let value {
                content(value)
            } else if let error {
                VStack(spacing: 30) {
                    Text(error).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    Button("Réessayer") { Task { await run() } }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .task { if value == nil { await run() } }
    }

    private func run() async {
        error = nil
        do { value = try await load() } catch is CancellationError {
        } catch let e as URLError where e.code == .cancelled {
        } catch {
            self.error = error.localizedDescription
        }
    }
}

struct PlayButtons: View {
    let tracks: () -> [Track]
    var atmos: (() async -> [Track])? = nil
    @EnvironmentObject var player: Player
    @EnvironmentObject var nav: Navigation

    var body: some View {
        HStack(spacing: 30) {
            Button { start(tracks(), shuffle: false) } label: { Label("Lecture", systemImage: "play.fill") }
            Button { start(tracks(), shuffle: true) } label: { Label("Aléatoire", systemImage: "shuffle") }
            if let atmos {
                Button {
                    Task { start(await atmos(), shuffle: false) }
                } label: {
                    Label("Dolby Atmos", systemImage: "hifispeaker.2.fill")
                }
            }
        }
        .buttonStyle(PillStyle())
    }

    private func start(_ list: [Track], shuffle: Bool) {
        guard !list.isEmpty else { return }
        if shuffle { player.playShuffled(list) } else { player.play(list) }
        nav.tab = .nowPlaying
    }
}

/// Album / playlist header: cover on the left, text and buttons on the right.
struct Header<Buttons: View>: View {
    let cover: URL?
    let title: String
    let subtitle: String?
    let info: String
    let quality: String?
    @ViewBuilder let buttons: Buttons
    @Environment(\.look) private var look

    var body: some View {
        HStack(alignment: .bottom, spacing: 50) {
            CoverImage(url: cover, size: 400)
            VStack(alignment: .leading, spacing: 14) {
                Text(look.upper ? title.uppercased() : title).font(look.title(56)).foregroundStyle(look.text).lineLimit(2)
                if let subtitle { Text(subtitle).font(.title3).foregroundStyle(look.accent).lineLimit(1) }
                HStack(spacing: 16) {
                    Text(info).font(.callout).foregroundStyle(look.dim)
                    Badge(quality: quality)
                }
                buttons.padding(.top, 20)
            }
            Spacer()
        }
        .padding(.horizontal, 60)
        .focusSection()
    }
}

func songCountText(_ n: Int, _ seconds: Double) -> String {
    let mins = Int(seconds / 60)
    let length = mins >= 60 ? "\(mins / 60) h \(mins % 60) min" : "\(mins) min"
    return "\(n) titre\(n > 1 ? "s" : "") · \(length)"
}
