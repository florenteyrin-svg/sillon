import SwiftUI

struct Lyrics: Decodable {
    struct Line: Decodable { let start: Double?; let value: String? }   // start in milliseconds
    let synced: Bool?
    let line: [Line]?
}

/// The words of the song being played. When they are timed, the line sung is lit and stays in the middle, and a
/// click on a line goes there.
struct LyricsView: View {
    let songId: String
    @EnvironmentObject var api: Api
    @EnvironmentObject var player: Player
    @State private var lines: [Lyrics.Line]?
    @State private var synced = false
    @FocusState private var focused: Int?

    /// The line being sung
    @State private var sung: Int?

    private func follow(_ position: Double) {
        let ms = position * 1000 + 300
        let now = synced ? lines?.lastIndex { ($0.start ?? .infinity) <= ms } : nil
        if now != sung { sung = now }
    }

    var body: some View {
        Group {
            if let lines {
                if lines.isEmpty {
                    Text("Pas de paroles pour ce titre").foregroundStyle(.white.opacity(0.72)).padding(.top, 30)
                } else {
                    list(lines)
                }
            } else {
                ProgressView().padding(.top, 30)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .task(id: songId) {
            lines = nil
            let l = try? await api.lyrics(songId)
            if Task.isCancelled { return }
            synced = l?.synced ?? false
            lines = l?.line ?? []
            follow(player.position)
        }
        .onReceive(player.head.$position) { follow($0) }
    }

    private func list(_ lines: [Lyrics.Line]) -> some View {
        ScrollViewReader { reader in
            ScrollView(showsIndicators: false) {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(lines.indices, id: \.self) { i in
                        Button {
                            if synced, let s = lines[i].start { player.seek(to: s / 1000) }
                        } label: {
                            Text((lines[i].value ?? "").isEmpty ? "♪" : lines[i].value!)
                                .font(.system(size: synced ? 38 : 30, weight: .bold))
                                .multilineTextAlignment(.leading)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .opacity(!synced || i == sung || i == focused ? 1 : 0.42)
                        }
                        .buttonStyle(RowStyle())
                        .focused($focused, equals: i)
                        .id(i)
                    }
                }
                .padding(.vertical, 20)
            }
            .onChange(of: sung, initial: true) { _, i in
                // not while someone looks for a line with the remote
                if let i, focused == nil { withAnimation(.easeInOut(duration: 0.4)) { reader.scrollTo(i, anchor: .center) } }
            }
        }
    }
}
