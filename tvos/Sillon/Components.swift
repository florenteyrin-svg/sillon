import SwiftUI

enum Theme {
    static let accent = Color(red: 0.898, green: 0.137, blue: 0.247)
    static let gold = Color(red: 0.949, green: 0.757, blue: 0.306)
    static let atmosBlue = Color(red: 0.357, green: 0.553, blue: 0.937)
    static let tile: CGFloat = 260
}

struct CoverImage: View {
    let url: URL?
    var size: CGFloat = Theme.tile

    var body: some View {
        AsyncImage(url: url, transaction: Transaction(animation: .easeOut(duration: 0.2))) { phase in
            if case .success(let img) = phase {
                img.resizable().aspectRatio(contentMode: .fill)
            } else {
                ZStack {
                    Color.white.opacity(0.08)
                    Image(systemName: "music.note").font(.system(size: size / 4)).foregroundStyle(.secondary)
                }
            }
        }
        .frame(width: size, height: size)
        .clipped()
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}

/// "Dolby Atmos" / "Hi-Res" label.
struct Badge: View {
    let quality: String?
    var body: some View {
        switch quality {
        case "atmos":
            Label("Dolby Atmos", systemImage: "hifispeaker.2.fill")
                .font(.caption2.bold()).padding(.horizontal, 10).padding(.vertical, 4)
                .background(Theme.atmosBlue.opacity(0.85), in: Capsule())
        case "hires":
            Text("Hi-Res Lossless").font(.caption2.bold()).padding(.horizontal, 10).padding(.vertical, 4)
                .foregroundStyle(.black).background(Theme.gold, in: Capsule())
        case "cd":
            Text("Lossless").font(.caption2.bold()).padding(.horizontal, 10).padding(.vertical, 4)
                .background(.white.opacity(0.18), in: Capsule())
        default:
            EmptyView()
        }
    }
}

struct Tile: View {
    let route: Route
    let cover: URL?
    let title: String
    let subtitle: String?
    var atmos = false

    var body: some View {
        NavigationLink(value: route) {
            VStack(alignment: .leading, spacing: 10) {
                CoverImage(url: cover)
                    .overlay(alignment: .topTrailing) {
                        if atmos {
                            Image(systemName: "hifispeaker.2.fill").font(.caption)
                                .padding(8).background(Theme.atmosBlue, in: Circle()).padding(8)
                        }
                    }
                Text(title).font(.callout).lineLimit(1)
                if let subtitle { Text(subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
            }
            .frame(width: Theme.tile)
        }
        .buttonStyle(.borderless)
    }
}

struct AlbumTile: View {
    @EnvironmentObject var api: Api
    let album: Album
    var body: some View {
        Tile(route: .album(album.id), cover: api.cover(album.id, size: 400), title: album.name, subtitle: album.artist,
             atmos: api.atmosByLibrary[album.id] != nil)
    }
}

struct AtmosTile: View {
    @EnvironmentObject var api: Api
    let album: AtmosAlbum
    var body: some View {
        Tile(route: .atmosAlbum(album.id), cover: api.atmosCover(album.id, size: 400), title: album.name, subtitle: album.artist, atmos: true)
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
                Text(title).font(.title3.bold()).padding(.horizontal, 60)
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
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 24) {
                Group {
                    if playing { Image(systemName: "speaker.wave.2.fill").foregroundStyle(Theme.accent) }
                    else { Text(number).foregroundStyle(.secondary) }
                }
                .frame(width: 60, alignment: .trailing)
                VStack(alignment: .leading, spacing: 4) {
                    Text(title).lineLimit(1)
                    if let subtitle, !subtitle.isEmpty { Text(subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                }
                Spacer()
                Text(duration.clock).foregroundStyle(.secondary).monospacedDigit()
            }
            .padding(.vertical, 6)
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
                .tint(Theme.atmosBlue)
            }
        }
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

    var body: some View {
        HStack(alignment: .bottom, spacing: 50) {
            CoverImage(url: cover, size: 400)
            VStack(alignment: .leading, spacing: 14) {
                Text(title).font(.title2.bold()).lineLimit(2)
                if let subtitle { Text(subtitle).font(.title3).foregroundStyle(Theme.accent).lineLimit(1) }
                HStack(spacing: 16) {
                    Text(info).font(.callout).foregroundStyle(.secondary)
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
