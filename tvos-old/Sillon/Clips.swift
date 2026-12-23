import AVKit
import Combine
import SwiftUI

struct Clip: Decodable, Identifiable, Hashable {
    let id: String
    let artist: String
    let title: String
    let hasThumb: Bool?
}

/// The music videos of the server, by artist.
struct ClipsView: View {
    @EnvironmentObject var api: Api
    @Environment(\.look) private var look
    @State private var playing: ClipPick?

    /// Grouped and sorted once, not each time the page is drawn.
    private struct Groups { let count: Int; let list: [Group] }
    private struct Group: Identifiable { let id: String; let clips: [Clip] }

    var body: some View {
        Loader(load: { groups(try await api.clips()) }) { groups in
            ScrollView {
                // lazy: with hundreds of clips, only the artists on screen are made
                LazyVStack(alignment: .leading, spacing: 20) {
                    Banner("Clips", subtitle: "\(groups.count) clip\(groups.count > 1 ? "s" : "")")
                    if groups.list.isEmpty {
                        Text("Aucun clip pour l'instant.\nCeux que tu télécharges avec À la carte apparaissent ici.")
                            .multilineTextAlignment(.center).foregroundStyle(look.dim)
                            .frame(maxWidth: .infinity).padding(.top, 120)
                    }
                    ForEach(groups.list) { g in
                        Shelf(title: g.id, items: g.clips) { c in
                            Button { playing = ClipPick(clips: g.clips, start: c) } label: { ClipTile(clip: c) }
                                .buttonStyle(.borderless)
                        }
                    }
                }
                .padding(.bottom, 60)
            }
            .scrollClipDisabled()
        }
        .fullScreenCover(item: $playing) { p in
            ClipScreen(pick: p) { playing = nil }.ignoresSafeArea()
        }
    }

    private func groups(_ clips: [Clip]) -> Groups {
        Groups(count: clips.count, list: Dictionary(grouping: clips, by: \.artist)
            .map { Group(id: $0.key, clips: $0.value.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }) }
            .sorted { $0.id.localizedStandardCompare($1.id) == .orderedAscending })
    }
}

struct ClipPick: Identifiable {
    let id = UUID()
    let clips: [Clip]
    let start: Clip
}

private struct ClipTile: View {
    @EnvironmentObject var api: Api
    @Environment(\.look) private var look
    let clip: Clip

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Picture(url: api.url("/api/clips/thumb", [("id", clip.id)]), size: 416) {
                ZStack { look.card; Image(systemName: "film").font(.system(size: 60)).foregroundStyle(look.dim) }
            }
            .frame(width: 416, height: 234)
            .clipShape(RoundedRectangle(cornerRadius: min(look.radius, 20)))
            .overlay {
                Image(systemName: "play.fill").font(.title3).foregroundStyle(.white).padding(24).background(.black.opacity(0.5), in: Circle())
            }
            Text(clip.title).font(.callout).foregroundStyle(look.text).lineLimit(1)
        }
        .frame(width: 416)
    }
}

/// The Apple TV's own video player; the artist's other clips follow. The music waits, then goes on.
private struct ClipScreen: View {
    let close: () -> Void
    @StateObject private var show: ClipShow
    @State private var wasPlaying = false

    init(pick: ClipPick, close: @escaping () -> Void) {
        self.close = close
        _show = StateObject(wrappedValue: ClipShow(pick))
    }

    var body: some View {
        ClipPlayer(player: show.player)
            .onAppear {
                wasPlaying = Player.shared.beginClip()
                show.player.play()
            }
            .onDisappear {
                show.player.pause()
                show.player.removeAllItems()
                Player.shared.endClip(resume: wasPlaying)
            }
            .onChange(of: show.finished) { _, done in if done { close() } }
            .alert("Clip", isPresented: Binding(get: { show.error != nil }, set: { if !$0 { show.error = nil } })) {
                Button("OK") { close() }
            } message: { Text(show.error ?? "") }
    }
}

@MainActor
private final class ClipShow: ObservableObject {
    let player: AVQueuePlayer
    @Published var finished = false
    @Published var error: String?
    private var bag = Set<AnyCancellable>()

    init(_ pick: ClipPick) {
        let from = pick.clips.firstIndex(of: pick.start) ?? 0
        let items = pick.clips[from...].map { clip -> AVPlayerItem in
            let item = AVPlayerItem(url: Api.shared.url("/api/clips/video", [("id", clip.id)]))
            item.externalMetadata = [ClipShow.meta(.commonIdentifierTitle, clip.title), ClipShow.meta(.iTunesMetadataTrackSubTitle, clip.artist)]
            return item
        }
        player = AVQueuePlayer(items: items)
        for (i, item) in items.enumerated() {
            item.publisher(for: \.status).receive(on: RunLoop.main).sink { [weak self, weak item] st in
                guard st == .failed, let self else { return }
                let why = item?.error?.localizedDescription ?? "format inconnu"
                self.error = "L'Apple TV n'arrive pas à lire « \(pick.clips[from + i].title) » : \(why)"
            }.store(in: &bag)
        }
        if let last = items.last {
            NotificationCenter.default.publisher(for: .AVPlayerItemDidPlayToEndTime, object: last).receive(on: RunLoop.main)
                .sink { [weak self] _ in self?.finished = true }.store(in: &bag)
        }
    }

    private static func meta(_ id: AVMetadataIdentifier, _ text: String) -> AVMetadataItem {
        let m = AVMutableMetadataItem()
        m.identifier = id
        m.value = text as NSString
        m.extendedLanguageTag = "und"
        return m
    }
}

private struct ClipPlayer: UIViewControllerRepresentable {
    let player: AVPlayer
    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let v = AVPlayerViewController()
        v.player = player
        return v
    }
    func updateUIViewController(_ v: AVPlayerViewController, context: Context) {}
}
