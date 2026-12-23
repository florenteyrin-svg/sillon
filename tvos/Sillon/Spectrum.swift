import SwiftUI

/// What the server found in a song's file (server: spectrum.go).
struct SpectrumInfo: Decodable {
    let codec: String
    let lossless: Bool
    let sampleRate: Int
    let bitDepth: Int
    let bitrate: Int
    let duration: Double
    let maxHz: Int
    let cutoffHz: Int
    let level: String       // good, doubt, bad, info
    let verdict: String
    let detail: String
    let version: String
}

struct SpectrumPick: Identifiable {
    let id: String
    let title: String
    let artist: String
}

/// "Voir son spectre", like on the phone and the PC: the spectrogram of the real file, with the server's opinion.
struct SpectrumView: View {
    let pick: SpectrumPick
    @EnvironmentObject var api: Api
    @Environment(\.dismiss) private var dismiss
    @State private var info: SpectrumInfo?
    @State private var picture: UIImage?
    @State private var error: String?
    @State private var attempt = 0

    private let soft = Color(hex: "#A6A6B0")

    var body: some View {
        VStack(alignment: .leading, spacing: 24) {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text(pick.title).font(.title3.bold()).foregroundStyle(.white).lineLimit(1)
                    Text(pick.artist).font(.callout).foregroundStyle(soft).lineLimit(1)
                }
                Spacer()
                Button("Fermer") { dismiss() }.buttonStyle(PillStyle())
            }
            if let info, let picture {
                Spectrogram(info: info, picture: picture)
                verdict(info)
            } else {
                VStack(spacing: 30) {
                    if let error {
                        Text("Spectre indisponible : " + error).foregroundStyle(.white).multilineTextAlignment(.center)
                        Button("Réessayer") { attempt += 1 }.buttonStyle(PillStyle())
                    } else {
                        ProgressView()
                        Text("Le serveur analyse le titre en entier…").foregroundStyle(soft)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .padding(.horizontal, 80).padding(.vertical, 60)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(hex: "#101014"))
        .ignoresSafeArea()
        .environment(\.look, Look.classic)
        .environment(\.colorScheme, .dark)
        .task(id: attempt) {
            error = nil
            do {
                let i = try await api.spectrum(pick.id)
                let img = try await api.spectrumImage(pick.id, version: i.version)
                info = i
                picture = img
            } catch {
                if !Task.isCancelled { self.error = error.localizedDescription }
            }
        }
    }

    private func verdict(_ i: SpectrumInfo) -> some View {
        let color = Color(hex: ["good": "#4CC38A", "doubt": "#F0A93B", "bad": "#F2555A"][i.level] ?? "#8AB4F8")
        let facts = [i.codec, i.bitDepth > 0 && i.lossless ? "\(i.bitDepth) bits" : "", khz(i.sampleRate), i.bitrate > 0 ? "\(i.bitrate) kb/s" : ""]
        return VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 14) {
                Circle().fill(color).frame(width: 18, height: 18)
                Text(i.verdict).font(.headline).foregroundStyle(.white)
            }
            Text(i.detail).font(.callout).foregroundStyle(Color(hex: "#DCDCE2")).fixedSize(horizontal: false, vertical: true)
            Text(facts.filter { !$0.isEmpty }.joined(separator: " · ")).font(.caption).foregroundStyle(soft)
            Text("Avis automatique, d'après l'image : il aide à repérer un faux, il ne le prouve pas.").font(.caption).foregroundStyle(soft)
        }
        .padding(26)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color(hex: "#1C1C22"), in: RoundedRectangle(cornerRadius: 20))
    }
}

private func khz(_ hz: Int) -> String {
    let v = Double(hz) / 1000
    let s = v == v.rounded() ? String(Int(v)) : String(format: "%.1f", v).replacingOccurrences(of: ".", with: ",")
    return s + " kHz"
}

/// The picture between its scales: frequencies on the left, time below, a dashed line where the music stops.
private struct Spectrogram: View {
    let info: SpectrumInfo
    let picture: UIImage

    var body: some View {
        Canvas { c, size in
            let left: CGFloat = 110, bottom: CGFloat = 40
            let w = size.width - left, h = size.height - bottom
            guard w > 10, h > 10 else { return }
            let soft = Color(hex: "#A6A6B0")
            func label(_ s: String, _ color: Color) -> GraphicsContext.ResolvedText {
                c.resolve(Text(s).font(.system(size: 22)).foregroundColor(color))
            }
            func line(_ y: CGFloat) -> Path {
                Path { p in p.move(to: CGPoint(x: left, y: y)); p.addLine(to: CGPoint(x: size.width, y: y)) }
            }
            let area = CGRect(x: left, y: 0, width: w, height: h)
            c.fill(Path(area), with: .color(.black))
            c.draw(Image(uiImage: picture), in: area)
            if info.maxHz > 0 {
                let step = info.maxHz <= 24_000 ? 5_000 : info.maxHz <= 48_000 ? 10_000 : 20_000
                for f in stride(from: 0, through: info.maxHz, by: step) {
                    let y = h * (1 - CGFloat(f) / CGFloat(info.maxHz))
                    c.draw(label(f == 0 ? "0" : "\(f / 1000) kHz", soft), at: CGPoint(x: left - 12, y: min(max(y, 13), h - 13)), anchor: .trailing)
                    if f > 0 { c.stroke(line(y), with: .color(.white.opacity(0.14)), lineWidth: 1) }
                }
                if info.cutoffHz > 0 && info.cutoffHz < info.maxHz - 1000 {
                    let y = h * (1 - CGFloat(info.cutoffHz) / CGFloat(info.maxHz))
                    c.stroke(line(y), with: .color(.white), style: StrokeStyle(lineWidth: 2.5, dash: [12, 8]))
                    let above = y > 36
                    c.draw(label(khz(info.cutoffHz), .white), at: CGPoint(x: size.width - 12, y: above ? y - 6 : y + 6), anchor: above ? .bottomTrailing : .topTrailing)
                }
            }
            for k in 0...4 {
                let x = left + w * CGFloat(k) / 4
                c.draw(label((info.duration * Double(k) / 4).clock, soft), at: CGPoint(x: x, y: h + 10), anchor: k == 0 ? .topLeading : k == 4 ? .topTrailing : .top)
            }
        }
    }
}
