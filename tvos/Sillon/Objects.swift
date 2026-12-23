import SwiftUI

/// The "objet" player, like on the phone (RetroFull.kt) and the PC (Objects.cs): a record for Hi-Res, a CD for
/// Lossless, a cassette for MP3 / AAC, a reel-to-reel for Dolby Atmos. It turns only while the music plays.
/// Everything is drawn once; the turning parts are pictures moved by the graphics chip (Moving.swift).
struct SpinObject: View {
    let track: Track
    let playing: Bool
    var height: CGFloat = 600
    @ObservedObject var head = Player.shared.head

    var body: some View {
        // by steps: what follows the progress of the song is not drawn again for nothing
        let progress = (min(max(head.position / max(head.duration, 1), 0), 1) * 400).rounded() / 400
        Group {
            switch UserDefaults.standard.string(forKey: "q") ?? track.quality {
            case "hires": Vinyl(cover: track.cover, progress: progress, playing: playing, k: height / 340)
            case "cd": Disc(cover: track.cover, playing: playing, k: height / 325)
            case "atmos": Reels(progress: progress, second: Int(head.position), playing: playing, k: height / 355)
            default: Cassette(track: track, progress: progress, playing: playing, k: 2)
            }
        }
        .frame(width: 660, height: height)
    }
}

// ---- drawing helpers ----

private func dot(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat) -> Path { Path(ellipseIn: CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r)) }
private func box(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ r: CGFloat = 0) -> Path { Path(roundedRect: CGRect(x: x, y: y, width: w, height: h), cornerRadius: r) }
private func segment(_ x0: CGFloat, _ y0: CGFloat, _ x1: CGFloat, _ y1: CGFloat) -> Path { Path { $0.move(to: CGPoint(x: x0, y: y0)); $0.addLine(to: CGPoint(x: x1, y: y1)) } }

private extension GraphicsContext {
    func fill(_ p: Path, _ hex: String) { fill(p, with: .color(Color(hex: hex))) }
    func line(_ p: Path, _ hex: String, _ w: CGFloat) { stroke(p, with: .color(Color(hex: hex)), lineWidth: w) }
    func fill(_ p: Path, down hex: [String], _ y0: CGFloat, _ y1: CGFloat) {
        fill(p, with: .linearGradient(Gradient(colors: hex.map { Color(hex: $0) }), startPoint: CGPoint(x: 0, y: y0), endPoint: CGPoint(x: 0, y: y1)))
    }
    func fill(_ p: Path, across hex: [String], _ x0: CGFloat, _ x1: CGFloat) {
        fill(p, with: .linearGradient(Gradient(colors: hex.map { Color(hex: $0) }), startPoint: CGPoint(x: x0, y: 0), endPoint: CGPoint(x: x1, y: 0)))
    }
    /// Light reflections around the centre of a disc
    func sheen(_ p: Path, _ c: CGFloat, _ stops: [(Color, Double)]) {
        fill(p, with: .conicGradient(Gradient(stops: stops.map { Gradient.Stop(color: $0.0, location: $0.1) }), center: CGPoint(x: c, y: c)))
    }
}

/// A drawing in the units of the PC and the phone, `k` times larger here.
private struct Drawn: View {
    let w: CGFloat, h: CGFloat, k: CGFloat
    let draw: (GraphicsContext) -> Void
    var body: some View {
        Canvas { c, _ in
            c.scaleBy(x: k, y: k)
            draw(c)
        }
        .frame(width: w * k, height: h * k)
    }
}

/// A drawing made once into a picture, for the parts that move.
@MainActor
private enum Drawings {
    private static var made: [String: UIImage] = [:]
    static func picture<V: View>(_ name: String, _ k: CGFloat, _ scale: CGFloat, _ view: () -> V) -> UIImage? {
        let key = "\(name) \(k) \(scale)"
        if let done = made[key] { return done }
        let r = ImageRenderer(content: view())
        r.scale = scale
        made[key] = r.uiImage
        return made[key]
    }
}

/// The cover in a circle, turning.
private struct RoundCover: View {
    let url: URL?
    let empty: String
    let side: CGFloat, speed: Double
    let playing: Bool
    @Environment(\.displayScale) private var scale
    @State private var loaded: (url: URL, image: UIImage)?

    var body: some View {
        let pixels = Int(side * scale)
        ZStack {
            Circle().fill(Color(hex: empty))
            Moving(image: loaded?.url == url ? loaded?.image : Pictures.shared.ready(url, pixels: pixels, as: .round),
                   size: CGSize(width: side, height: side), motion: .turn(speed), playing: playing)
        }
        .frame(width: side, height: side)
        .task(id: url) {
            guard let url, loaded?.url != url, let image = await Pictures.shared.load(url, pixels: pixels, as: .round) else { return }
            loaded = (url, image)
        }
    }
}

/// The cover, over a plain colour while it loads.
private struct Art: View {
    let url: URL?
    let empty: String
    let side: CGFloat
    var body: some View {
        Picture(url: url, size: side) { Color(hex: empty) }.frame(width: side, height: side).clipped()
    }
}

// ---- the record: 33 1/3 turns a minute ----

private struct Vinyl: View {
    let cover: URL?
    let progress: Double
    let playing: Bool
    let k: CGFloat
    @Environment(\.displayScale) private var scale

    var body: some View {
        ZStack(alignment: .topLeading) {
            Circle().fill(.black.opacity(0.4)).frame(width: 330 * k, height: 330 * k).offset(y: 11 * k)
            Moving(image: Drawings.picture("platter", k, scale) { VinylPlatter(k: k) }, size: CGSize(width: 330 * k, height: 330 * k),
                   motion: .turn(200), playing: playing)
            VinylDisc(k: k)
            RoundCover(url: cover, empty: "#7A2E2E", side: 106 * k, speed: 200, playing: playing).offset(x: 112 * k, y: 112 * k)
            VinylPin(k: k)
            // the arm turns around the point (318, 52), in the middle of the top of its picture
            Moving(image: Drawings.picture("arm", k, scale) { VinylArm(k: k) }, size: CGSize(width: 60 * k, height: 320 * k),
                   motion: .swing(playing ? Vinyl.angle(radius: 142 - 78 * progress) : 2), playing: playing, pivot: CGPoint(x: 0.5, y: 45.0 / 320))
                .offset(x: 288 * k, y: 7 * k)
            VinylPivot(k: k)
        }
        .frame(width: 330 * k, height: 330 * k, alignment: .topLeading)
    }

    /// The angle that puts the needle at this distance from the centre of the record.
    private static func angle(radius: Double) -> Double {
        var lo = 0.0, hi = 70.0
        for _ in 0..<30 {
            let m = (lo + hi) / 2, a = m * .pi / 180
            let x = 318 - 236 * sin(a) - 165, y = 52 + 236 * cos(a) - 165
            if (x * x + y * y).squareRoot() > radius { lo = m } else { hi = m }
        }
        return (lo + hi) / 2
    }
}

private struct VinylPlatter: View {
    let k: CGFloat
    var body: some View {
        Drawn(w: 330, h: 330, k: k) { c in
            c.fill(dot(165, 165, 165), "#2B2B2E")
            c.fill(dot(165, 165, 163), "#1A1A1C")
            for i in 0..<100 { let a = CGFloat(i) * .pi / 50; c.fill(dot(165 + 158 * cos(a), 165 + 158 * sin(a), 1.6), "#5A5A60") }
        }
    }
}

private struct VinylDisc: View {
    let k: CGFloat
    var body: some View {
        Drawn(w: 330, h: 330, k: k) { c in
            c.fill(dot(165, 165, 147), "#0E0E0E")
            for r in stride(from: CGFloat(56), to: 142.5, by: 1.6) { c.line(dot(165, 165, r), "#1F1F1F", 0.7) }
            let w = Color.white
            c.sheen(dot(165, 165, 147), 165, [(w.opacity(0), 0), (w.opacity(0.13), 0.14), (w.opacity(0), 0.28), (w.opacity(0), 0.57), (w.opacity(0.09), 0.71), (w.opacity(0), 0.85), (w.opacity(0), 1)])
        }
    }
}

/// What does not move: the edge of the label, the pin, the foot of the arm.
private struct VinylPin: View {
    let k: CGFloat
    var body: some View {
        Drawn(w: 350, h: 350, k: k) { c in
            c.line(dot(165, 165, 53), "#050505", 1)
            c.fill(dot(165, 165, 3.5), "#DDDDDD"); c.line(dot(165, 165, 3.5), "#555555", 1.5)
            c.fill(box(306, 8, 24, 34, 4), across: ["#555555", "#CCCCCC", "#555555"], 306, 330)
        }
    }
}

private struct VinylArm: View {
    let k: CGFloat
    var body: some View {
        Drawn(w: 60, h: 320, k: k) { c in
            let x: CGFloat = 30, y: CGFloat = 45, n: CGFloat = 236
            c.stroke(segment(x, y, x, y - n * 0.16), with: .color(Color(hex: "#555555")), style: StrokeStyle(lineWidth: 15, lineCap: .round))
            c.stroke(segment(x + 7, y + 7, x + 7, y + n + 7), with: .color(.black.opacity(0.33)), style: StrokeStyle(lineWidth: 7, lineCap: .round))
            c.fill(box(x - 3.5, y - 3, 7, n + 6, 3.5), across: ["#8A8A8A", "#F4F4F4", "#8A8A8A"], x - 3.5, x + 3.5)
            c.fill(box(x - 10, y + n - 3.5, 20, 31, 3), "#2A2A2A"); c.line(box(x - 10, y + n - 3.5, 20, 31, 3), "#6A6A6E", 1)
        }
    }
}

private struct VinylPivot: View {
    let k: CGFloat
    var body: some View {
        Drawn(w: 350, h: 350, k: k) { c in
            c.fill(dot(318, 52, 23), "#8E8E90"); c.line(dot(318, 52, 23), "#5A5A5C", 1)
            c.fill(dot(316, 50, 14), "#D8D8DA")
        }
    }
}

// ---- the CD: the cover printed on it, the light staying still over it ----

private struct Disc: View {
    let cover: URL?
    let playing: Bool
    let k: CGFloat

    var body: some View {
        ZStack {
            Circle().fill(.black.opacity(0.4)).frame(width: 310 * k, height: 310 * k).offset(y: 11 * k)
            Circle().fill(Color(hex: "#111111")).overlay { Circle().strokeBorder(Color(hex: "#333333"), lineWidth: 2 * k) }
                .frame(width: 310 * k, height: 310 * k)
            Circle().fill(Color(hex: "#B9BDC2")).frame(width: 290 * k, height: 290 * k)
            RoundCover(url: cover, empty: "#D9DCE0", side: 282 * k, speed: 300, playing: playing)
            DiscLight(k: k)
        }
        .frame(width: 310 * k, height: 310 * k)
    }
}

private struct DiscLight: View {
    let k: CGFloat
    var body: some View {
        Drawn(w: 310, h: 310, k: k) { c in
            func s(_ hex: String, _ a: Double) -> Color { Color(hex: hex).opacity(a) }
            c.sheen(dot(155, 155, 145), 155, [(s("#FFFFFF", 0), 0), (s("#F5C8E8", 0.25), 0.12), (s("#C6E9FF", 0.25), 0.25), (s("#FFFFFF", 0), 0.37), (s("#FFFFFF", 0), 0.5),
                                              (s("#E8F7C3", 0.22), 0.62), (s("#F0D2F6", 0.25), 0.75), (s("#FFFFFF", 0), 0.87), (s("#FFFFFF", 0), 1)])
            c.fill(dot(155, 155, 43), "#D9CFD3D8"); c.line(dot(155, 155, 43), "#66FFFFFF", 1.5)
            c.fill(dot(155, 155, 23), "#D9DCE0")
            c.fill(dot(155, 155, 16.5), "#9BA0A6")
            c.fill(dot(155, 155, 11), "#0F0F10")
        }
    }
}

// ---- the red cassette (Cassette.kt): the tape goes from the left reel to the right one ----

private struct Cassette: View {
    let track: Track
    let progress: Double
    let playing: Bool
    let k: CGFloat
    @Environment(\.displayScale) private var scale

    var body: some View {
        let reel = Moving(image: Drawings.picture("cassette", k, scale) { CassetteReel(k: k) }, size: CGSize(width: 82 * k, height: 82 * k),
                          motion: .turn(-140), playing: playing)
        ZStack(alignment: .topLeading) {
            RoundedRectangle(cornerRadius: 12 * k).fill(.black.opacity(0.4)).frame(width: 320 * k, height: 210 * k).offset(y: 10 * k)
            CassetteShell(k: k)
            CassetteTape(k: k, progress: progress)
            reel.offset(x: 45 * k, y: 56 * k)
            reel.offset(x: 193 * k, y: 56 * k)
            CassetteLabel(k: k, track: track)
        }
        .frame(width: 320 * k, height: 210 * k, alignment: .topLeading)
    }
}

private struct CassetteShell: View {
    let k: CGFloat
    var body: some View {
        Drawn(w: 320, h: 210, k: k) { c in
            c.fill(box(1, 1, 318, 208, 11), down: ["#B0302F", "#9A2627", "#821E21"], 0, 210)
            c.line(box(1, 1, 318, 208, 11), "#55000000", 1.5)
            c.line(box(3, 3, 314, 204, 9), "#30FFFFFF", 1)
            let lower = Path { $0.addLines([CGPoint(x: 54, y: 209), CGPoint(x: 70, y: 150), CGPoint(x: 250, y: 150), CGPoint(x: 266, y: 209)]); $0.closeSubpath() }
            c.fill(lower, "#22000000"); c.line(lower, "#33000000", 1)
            var g = c
            g.clip(to: lower)
            for x in stride(from: CGFloat(52), to: 270, by: 3) { g.line(segment(x, 150, x, 210), "#14FFFFFF", 0.5) }
            for y in stride(from: CGFloat(151), to: 210, by: 3) { g.line(segment(50, y, 270, y), "#14FFFFFF", 0.5) }
            c.fill(dot(108, 190, 6), "#1A0E0E"); c.fill(dot(212, 190, 6), "#1A0E0E")
            c.fill(box(136, 184, 11, 11), "#1A0E0E"); c.fill(box(173, 184, 11, 11), "#1A0E0E")
            for p in [CGPoint(x: 14, y: 14), CGPoint(x: 306, y: 14), CGPoint(x: 14, y: 196), CGPoint(x: 306, y: 196), CGPoint(x: 160, y: 165)] {
                c.fill(dot(p.x, p.y, 5.5), "#2A1414"); c.fill(dot(p.x, p.y, 4.2), "#4A2A2A")
                c.line(segment(p.x - 2.6, p.y, p.x + 2.6, p.y), "#1A0A0A", 1.1); c.line(segment(p.x, p.y - 2.6, p.x, p.y + 2.6), "#1A0A0A", 1.1)
            }
            c.fill(box(14, 27, 292, 19), "#F7F1EA"); c.fill(box(14, 45, 292, 1), "#22000000")
            c.line(segment(260, 41, 298, 41), "#55000000", 0.6)
            c.draw(Text("A").font(.system(size: 13, weight: .bold, design: .serif)).foregroundColor(Color(hex: "#B0302F")), at: CGPoint(x: 27, y: 36.5))
            let typed = Font.custom("SillonTyped", fixedSize: 6.2)
            c.draw(Text("TYPE I").font(typed).foregroundColor(Color(hex: "#F5E6DD")), at: CGPoint(x: 272, y: 12), anchor: .leading)
            c.draw(Text("NORMAL").font(typed).foregroundColor(Color(hex: "#F5E6DD")), at: CGPoint(x: 272, y: 19.5), anchor: .leading)
        }
    }
}

private struct CassetteTape: View {
    let k: CGFloat
    let progress: Double
    var body: some View {
        Drawn(w: 320, h: 210, k: k) { ctx in
            let left = 64 - 22 * CGFloat(progress), right = 42 + 22 * CGFloat(progress)
            let window = box(10, 52, 300, 90, 3)
            var c = ctx
            c.clip(to: window)
            c.fill(window, down: ["#D9DCDE", "#B7BCC0"], 52, 142)
            c.fill(dot(86, 97, left), "#3C3A3A"); c.fill(dot(234, 97, right), "#3C3A3A")
            for r in stride(from: CGFloat(44), to: left, by: 5) { c.line(dot(86, 97, r), "#18FFFFFF", 0.6) }
            for r in stride(from: CGFloat(44), to: right, by: 5) { c.line(dot(234, 97, r), "#18FFFFFF", 0.6) }
            c.line(segment(86 - left, 97, 18, 142), "#2E2C2C", 1); c.line(segment(234 + right, 97, 302, 142), "#2E2C2C", 1)
            for x in [CGFloat(150), 156, 164, 170] { c.line(segment(x, 52, x, 142), "#22000000", 0.8) }
            ctx.line(window, "#66000000", 1.5)
        }
    }
}

private struct CassetteReel: View {
    let k: CGFloat
    var body: some View {
        Drawn(w: 82, h: 82, k: k) { ctx in
            var c = ctx
            c.translateBy(x: 41, y: 41)
            c.fill(dot(0, 0, 40), "#A3A8AC"); c.line(dot(0, 0, 40), "#6E7377", 1.5); c.line(dot(0, 0, 36), "#33FFFFFF", 1)
            for i in 0..<12 { let a = CGFloat(i) * .pi / 6; c.fill(dot(30 * cos(a), 30 * sin(a), 4.4), "#6A6F73") }
            c.fill(dot(0, 0, 22), "#B8BCC0"); c.fill(dot(0, 0, 15), "#1B1B1C")
            for _ in 0..<6 { c.fill(box(-1.4, -12.5, 2.8, 5.5), "#E8E8E6"); c.rotate(by: .degrees(60)) }
            c.fill(dot(0, 0, 3.6), "#F2F2F0")
        }
    }
}

/// Typed on top, the song written by hand on the strip, the cover stuck on a little crooked.
private struct CassetteLabel: View {
    let k: CGFloat
    let track: Track
    var body: some View {
        ZStack(alignment: .topLeading) {
            HStack(spacing: 4 * k) {
                Text(track.album.isEmpty ? track.title : track.album).lineLimit(1)
                if track.duration > 0 { Text("..." + track.duration.clock).fixedSize() }
            }
            .font(.custom("SillonTyped", fixedSize: 13 * k)).foregroundStyle(Color(hex: "#F5E6DD"))
            .frame(width: 188 * k, height: 18 * k, alignment: .leading).offset(x: 78 * k, y: 8 * k)
            Text([track.title, track.artist].filter { !$0.isEmpty }.joined(separator: " – ")).lineLimit(1)
                .font(.custom("SillonMarker", fixedSize: 11 * k)).foregroundStyle(Color(hex: "#2B3F8F"))
                .frame(width: 200 * k, height: 18 * k).offset(x: 54 * k, y: 28 * k)
            Art(url: track.cover, empty: "#2B3F8F", side: 28 * k)
                .padding(2 * k).background(Color(hex: "#FAF8F4"))
                .shadow(color: .black.opacity(0.35), radius: 2, x: 1.5 * k, y: 2.5 * k)
                .rotationEffect(.degrees(-8)).offset(x: 32 * k, y: 2 * k)
        }
        .frame(width: 320 * k, height: 210 * k, alignment: .topLeading)
    }
}

// ---- the reel-to-reel recorder, for Dolby Atmos ----

private struct Reels: View {
    let progress: Double
    let second: Int
    let playing: Bool
    let k: CGFloat
    @Environment(\.displayScale) private var scale

    var body: some View {
        let wheel = Moving(image: Drawings.picture("wheel", k, scale) { ReelWheel(k: k) }, size: CGSize(width: 128 * k, height: 128 * k),
                           motion: .turn(90), playing: playing)
        let needle = Drawings.picture("needle", k, scale) { Needle(k: k) }
        ZStack(alignment: .topLeading) {
            RoundedRectangle(cornerRadius: 12 * k).fill(.black.opacity(0.4)).frame(width: 300 * k, height: 340 * k).offset(y: 10 * k)
            ReelFace(k: k, progress: progress)
            wheel.offset(x: 12 * k, y: 16 * k)
            wheel.offset(x: 160 * k, y: 16 * k)
            ForEach(0..<2, id: \.self) { side in
                Moving(image: needle, size: CGSize(width: 96 * k, height: 51 * k), motion: .dance(side), playing: playing,
                       pivot: CGPoint(x: 0.5, y: 56.0 / 51))
                    .offset(x: (side == 0 ? 18 : 186) * k, y: 222 * k)
            }
            Text(String(format: "%04d", max(second, 0) % 10000))
                .font(.system(size: 14 * k, design: .monospaced)).foregroundStyle(Color(hex: "#7DFCD6"))
                .frame(width: 52 * k, height: 24 * k).offset(x: 124 * k, y: 236 * k)
        }
        .frame(width: 300 * k, height: 340 * k, alignment: .topLeading)
    }
}

private struct ReelFace: View {
    let k: CGFloat
    let progress: Double
    var body: some View {
        Drawn(w: 300, h: 340, k: k) { c in
            c.fill(box(0, 0, 300, 340, 12), down: ["#2A2A2C", "#1B1B1D"], 0, 340)
            c.line(box(0.5, 0.5, 299, 339, 12), "#3A3A3E", 1)
            c.line(segment(76, 130, 150, 178), "#4A2E1A", 2); c.line(segment(224, 130, 150, 178), "#4A2E1A", 2)
            for (x, amount) in [(CGFloat(76), 1 - progress), (CGFloat(224), progress)] {
                c.fill(dot(x, 80, 64), "#C9C9CC")
                c.fill(dot(x, 80, 22 + 38 * CGFloat(amount)), "#5A3A24")
            }
            c.fill(box(96, 162, 108, 40, 5), down: ["#BFC1C5", "#8C8F94"], 162, 202)
            for x in [CGFloat(18), 186] {
                c.fill(box(x, 222, 96, 52, 4), "#F3E3B5"); c.line(box(x, 222, 96, 52, 4), "#0C0C0C", 2)
                for i in 0...10 {
                    let a = CGFloat(-45 + i * 9) * .pi / 180
                    c.line(segment(x + 48 + 40 * sin(a), 276 - 40 * cos(a), x + 48 + 45 * sin(a), 276 - 45 * cos(a)), i > 7 ? "#C22B1C" : "#3A2F1C", 1.4)
                }
            }
            c.fill(box(124, 236, 52, 24, 3), "#06100D")
            for i in 0..<5 { c.fill(box(27 + CGFloat(i) * 52, 304, 38, 14, 3), down: ["#E5E5E8", "#A9ABB0"], 304, 318) }
        }
    }
}

private struct ReelWheel: View {
    let k: CGFloat
    var body: some View {
        Drawn(w: 128, h: 128, k: k) { c in
            for i in 0..<3 {
                let slice = Path { p in
                    p.move(to: CGPoint(x: 64, y: 64))
                    p.addArc(center: CGPoint(x: 64, y: 64), radius: 58, startAngle: .degrees(Double(i) * 120 - 20), endAngle: .degrees(Double(i) * 120 + 20), clockwise: false)
                    p.closeSubpath()
                }
                c.fill(slice, "#EB1B1B1D")
            }
            c.fill(dot(64, 64, 11), "#AAAAAA"); c.line(dot(64, 64, 11), "#555555", 3)
        }
    }
}

private struct Needle: View {
    let k: CGFloat
    var body: some View {
        Drawn(w: 96, h: 51, k: k) { c in
            c.line(segment(48, 56, 48, 13), "#B0231A", 1.6)
        }
    }
}
