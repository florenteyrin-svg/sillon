import SwiftUI

extension Color {
    /// "#RRGGBB" or "#AARRGGBB"
    init(hex: String) {
        let v = UInt64(hex.dropFirst(), radix: 16) ?? 0
        let a = hex.count > 7 ? Double((v >> 24) & 0xFF) / 255 : 1
        self.init(.sRGB, red: Double((v >> 16) & 0xFF) / 255, green: Double((v >> 8) & 0xFF) / 255, blue: Double(v & 0xFF) / 255, opacity: a)
    }
}

/// A theme: the same 13 as the phone (Styles.kt) and the PC (Look.cs). The choice is shared by all the user's
/// devices through the server.
struct Look: Identifiable {
    typealias Band = (GraphicsContext, CGFloat, CGFloat) -> Void

    let id: String
    let name: String
    let blurb: String
    var bg: Color, text: Color, dim: Color, card: Color, line: Color, accent: Color
    /// Dark words on a light background
    var light = false
    /// A dark band on a light page: the menu over it is written in white
    var darkBand = false
    var titleFont: String?
    var sectionFont: String?
    var titleScale: CGFloat = 1
    var upper = false, sectionUpper = false
    var titleInk: Color, titleSub: Color
    var sectionInk: AnyShapeStyle
    var sectionChip: Color?
    /// The page title inside a tilted frame, like a rubber stamp
    var stamp = false
    var glow: Color?
    /// Corner of a 260 pt cover; 1000: round
    var radius: CGFloat = 12
    var ring: Color?
    var ringWidth: CGFloat = 0
    var hardShadow: Color?
    /// Draws the band behind the page title, in the PC's units (about 1070 x 190)
    var band: Band?

    init(_ id: String, _ name: String, _ blurb: String, bg: String, text: String, dim: String, card: String, line: String, accent: String) {
        self.id = id
        self.name = name
        self.blurb = blurb
        self.bg = Color(hex: bg)
        self.text = Color(hex: text)
        self.dim = Color(hex: dim)
        self.card = Color(hex: card)
        self.line = Color(hex: line)
        self.accent = Color(hex: accent)
        titleInk = Color(hex: text)
        titleSub = Color(hex: dim)
        sectionInk = AnyShapeStyle(Color(hex: text))
    }

    func title(_ size: CGFloat) -> Font { Look.font(titleFont, size * titleScale) }
    func section(_ size: CGFloat) -> Font { Look.font(sectionFont ?? titleFont, size * titleScale) }
    static func font(_ name: String?, _ size: CGFloat) -> Font {
        name.map { Font.custom("Sillon" + $0, fixedSize: size) } ?? .system(size: size, weight: .bold)
    }

    /// White on the dark colours of the cover, whatever the theme (the player).
    var onCover: Look {
        var l = self
        l.bg = .black
        l.text = .white
        l.dim = .white.opacity(0.72)
        l.card = .white.opacity(0.16)
        l.accent = .white
        l.titleInk = .white
        l.sectionInk = AnyShapeStyle(Color.white)
        l.sectionChip = nil
        l.light = false
        return l
    }

    static func byId(_ id: String) -> Look? { all.first { $0.id == id } }

    static let all: [Look] = [
        classic, salon, hifi, pochette, cassette, jukebox, studio, velours, disquaire, synthwave, jazz, scandinave, platine,
    ]

    // ---- drawing helpers ----

    private static func fill(_ c: GraphicsContext, _ color: Color, _ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) {
        c.fill(Path(CGRect(x: x, y: y, width: w, height: h)), with: .color(color))
    }
    private static func down(_ c: GraphicsContext, _ colors: [Color], _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) {
        c.fill(Path(CGRect(x: 0, y: y, width: w, height: h)),
               with: .linearGradient(Gradient(colors: colors), startPoint: CGPoint(x: 0, y: y), endPoint: CGPoint(x: 0, y: y + h)))
    }
    private static func circle(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat) -> Path {
        Path(ellipseIn: CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r))
    }
    private static func halo(_ c: GraphicsContext, _ color: String, _ alpha: Double, _ x: CGFloat, _ y: CGFloat, _ r: CGFloat) {
        let col = Color(hex: color)
        c.fill(circle(x, y, r), with: .radialGradient(Gradient(colors: [col.opacity(alpha), col.opacity(0)]),
                                                      center: CGPoint(x: x, y: y), startRadius: 0, endRadius: r))
    }

    // ---- the 13 themes ----

    static let classic = Look("classic", "Sillon (classique)", "Le look d'origine, sombre",
                              bg: "#121216", text: "#F2F2F5", dim: "#9A9AA5", card: "#202027", line: "#2A2A33", accent: "#FA2D48")

    static let salon: Look = {
        var l = Look("salon", "Salon", "Bois sombre, crème, ambre",
                     bg: "#1E1611", text: "#F3EAD8", dim: "#CDB998", card: "#2C2018", line: "#4A3526", accent: "#E0A04A")
        l.titleFont = "Serif"; l.titleScale = 1.12; l.radius = 5
        l.titleInk = Color(hex: "#F6E7C8"); l.sectionInk = AnyShapeStyle(Color(hex: "#F6E7C8"))
        l.band = { c, w, h in
            down(c, [Color(hex: "#3B2A1F"), Color(hex: "#2A1D15")], 0, w, h)
            for x in stride(from: CGFloat(0), to: w, by: 46) { fill(c, .black.opacity(0.16), x, 0, 2, h) }
            halo(c, "#E0A04A", 0.27, w * 0.85, h * 0.3, 320)
        }
        return l
    }()

    static let hifi: Look = {
        var l = Look("hifi", "Hi-Fi 70s", "Alu brossé, noir, orange ampli",
                     bg: "#121212", text: "#EEEEEE", dim: "#9A9A9A", card: "#1C1C1C", line: "#2E2E2E", accent: "#FF7A1A")
        l.titleFont = "Oswald"; l.upper = true; l.sectionUpper = true; l.radius = 3
        l.ring = Color(hex: "#2C2C2C"); l.ringWidth = 1.5
        l.titleInk = Color(hex: "#1A1A1A"); l.titleSub = Color(hex: "#333333")
        l.band = { c, w, h in
            down(c, [Color(hex: "#D9D9D6"), Color(hex: "#B5B5B1")], 0, w, h)
            for y in stride(from: CGFloat(0), to: h, by: 3) { fill(c, .white.opacity(0.18), 0, y, w, 1) }
            fill(c, Color(hex: "#FF7A1A"), 0, h - 3, w, 3)
            for i in 0..<24 { fill(c, Color(hex: i < 15 ? "#FF7A1A" : "#2A2A2A"), w - 60 - 264 + CGFloat(i) * 11, h - 24, 8, 9) }
        }
        return l
    }()

    static let pochette: Look = {
        var l = Look("pochette", "Pochette", "Papier crème, encre noire, rouge",
                     bg: "#F2EBDD", text: "#1B1714", dim: "#6F655A", card: "#FFFAF0", line: "#1B1714", accent: "#C8202F")
        l.light = true; l.titleFont = "Serif"; l.titleScale = 1.2; l.radius = 0; l.hardShadow = Color(hex: "#2E1B1714")
        l.band = { c, w, h in fill(c, Color(hex: "#1B1714"), 60, h - 2, w - 120, 2) }
        return l
    }()

    static let cassette: Look = {
        var l = Look("cassette", "Cassette 80s", "Beige et brun, bandes arc-en-ciel",
                     bg: "#E9DFCC", text: "#2A2420", dim: "#7B6D60", card: "#FFFAF0", line: "#B9A98F", accent: "#D9352B")
        l.light = true; l.darkBand = true; l.titleFont = "Righteous"; l.radius = 9; l.ring = Color(hex: "#FFFAF0"); l.ringWidth = 5
        l.titleInk = Color(hex: "#F1E7D2"); l.titleSub = Color(hex: "#CBBDA3")
        l.band = { c, w, h in
            fill(c, Color(hex: "#3A332D"), 0, 0, w, h)
            for (i, s) in ["#F6A21A", "#EF6A1F", "#D9352B", "#8F2A5C"].enumerated() { fill(c, Color(hex: s), 0, h - 4 * CGFloat(4 - i), w, 4) }
        }
        return l
    }()

    static let jukebox: Look = {
        var l = Look("jukebox", "Juke-box 50s", "Rouge diner, chrome, néon, pochettes rondes",
                     bg: "#1A0D12", text: "#FBEFE3", dim: "#D9B9A8", card: "#2A1219", line: "#7D6A70", accent: "#66E3FF")
        l.titleFont = "Pacifico"; l.titleScale = 1.05; l.radius = 1000; l.ring = Color(hex: "#C9C9C9"); l.ringWidth = 3
        l.glow = Color(hex: "#FF6EAA"); l.sectionInk = AnyShapeStyle(Color(hex: "#FF8FC0"))
        l.titleInk = Color(hex: "#FFF4E0"); l.titleSub = Color(hex: "#F3C9C9")
        l.band = { c, w, h in
            c.fill(Path(CGRect(x: 0, y: 0, width: w, height: h)),
                   with: .radialGradient(Gradient(colors: [Color(hex: "#B3132B"), Color(hex: "#5E0A18")]),
                                         center: CGPoint(x: w / 2, y: h * 1.2), startRadius: 0, endRadius: w * 0.7))
            down(c, [.white, Color(hex: "#C8CCCC"), Color(hex: "#99AAAA")], h - 6, w, 6)
        }
        return l
    }()

    static let studio: Look = {
        var l = Look("studio", "Studio", "Console de mixage la nuit, vert menthe",
                     bg: "#0F1720", text: "#DDE6EE", dim: "#7F93A5", card: "#18222D", line: "#2A3846", accent: "#2EE6A6")
        l.titleFont = "Mono"; l.titleScale = 0.86; l.sectionUpper = true; l.radius = 9
        l.titleInk = Color(hex: "#E8F1F8"); l.sectionInk = AnyShapeStyle(Color(hex: "#8FA3B5"))
        l.band = { c, w, h in
            fill(c, Color(hex: "#18222D"), 0, 0, w, h)
            fill(c, Color(hex: "#2A3846"), 0, h - 1, w, 1)
            let pos: [CGFloat] = [0.55, 0.8, 0.35, 0.65, 0.9, 0.45, 0.7, 0.3]
            for (i, p) in pos.enumerated() {
                let x = w - 70 - CGFloat(pos.count - i) * 24
                c.fill(Path(roundedRect: CGRect(x: x, y: h - 56, width: 6, height: 40), cornerRadius: 2), with: .color(Color(hex: "#2A3846")))
                c.fill(Path(roundedRect: CGRect(x: x - 5, y: h - 56 + 34 * (1 - p), width: 16, height: 6), cornerRadius: 1), with: .color(Color(hex: "#2EE6A6")))
            }
        }
        return l
    }()

    static let velours: Look = {
        var l = Look("velours", "Velours noir & or", "Micro-sillons, or, italique élégante",
                     bg: "#0B0A0A", text: "#EFE6D2", dim: "#9B917E", card: "#141211", line: "#3A3122", accent: "#E4C27A")
        l.titleFont = "Playfair"; l.titleScale = 1.15; l.radius = 3; l.ring = Color(hex: "#3A3122"); l.ringWidth = 1.5
        l.titleInk = Color(hex: "#E4C27A"); l.sectionInk = AnyShapeStyle(Color(hex: "#E4C27A"))
        l.band = { c, w, h in
            fill(c, Color(hex: "#0B0A0A"), 0, 0, w, h)
            let far = (w * w / 4 + 3.24 * h * h).squareRoot()
            for r in stride(from: 0.8 * h, to: far, by: 5) { c.stroke(circle(w / 2, -0.8 * h, r), with: .color(Color(hex: "#1C1816")), lineWidth: 2) }
            fill(c, Color(hex: "#B8964F"), 0, h - 1, w, 1)
        }
        return l
    }()

    static let disquaire: Look = {
        var l = Look("disquaire", "Disquaire", "Carton kraft, tampons, étiquettes",
                     bg: "#C9A676", text: "#2B1F14", dim: "#5D4630", card: "#E8D3AD", line: "#7A5F40", accent: "#A3261B")
        l.light = true; l.titleFont = "Typed"; l.radius = 1.5; l.hardShadow = Color(hex: "#592B1F14"); l.stamp = true
        l.sectionChip = Color(hex: "#2B1F14"); l.sectionInk = AnyShapeStyle(Color(hex: "#E8D3AD"))
        l.band = { c, w, h in
            for y in stride(from: CGFloat(3), to: h, by: 7) { fill(c, Color(hex: "#142B1F14"), 0, y, w, 1) }
            fill(c, Color(hex: "#802B1F14"), 60, h - 2, w - 120, 2)
        }
        return l
    }()

    static let synthwave: Look = {
        var l = Look("synthwave", "Synthwave", "Violet nuit, soleil rose, grille cyan",
                     bg: "#140A2A", text: "#F4E9FF", dim: "#B9A3D6", card: "#22113F", line: "#66327A", accent: "#FF7AD9")
        l.titleFont = "Neon"; l.sectionFont = "Grotesk"; l.titleScale = 0.95; l.sectionUpper = true; l.radius = 9; l.glow = Color(hex: "#FF4FD8")
        l.titleInk = Color(hex: "#FFE3F6"); l.titleSub = Color(hex: "#F0D2F0")
        l.sectionInk = AnyShapeStyle(LinearGradient(colors: [Color(hex: "#FF7AD9"), Color(hex: "#5FF0FF")], startPoint: .leading, endPoint: .trailing))
        l.band = { c, w, h in
            c.fill(Path(CGRect(x: 0, y: 0, width: w, height: h)),
                   with: .linearGradient(Gradient(stops: [.init(color: Color(hex: "#2A0F4F"), location: 0), .init(color: Color(hex: "#561A6E"), location: 0.7),
                                                          .init(color: Color(hex: "#FF5FA2"), location: 1)]),
                                         startPoint: .zero, endPoint: CGPoint(x: 0, y: h)))
            let top = h - 26
            var grid = Path()
            for i in 0...5 {
                let y = top + 26 * CGFloat(i * i) / 25
                grid.move(to: CGPoint(x: 0, y: y)); grid.addLine(to: CGPoint(x: w, y: y))
            }
            for k in -60...60 {
                grid.move(to: CGPoint(x: w / 2 + CGFloat(k) * 18, y: top)); grid.addLine(to: CGPoint(x: w / 2 + CGFloat(k) * 48, y: h))
            }
            c.stroke(grid, with: .color(Color(hex: "#B350F0FF")), lineWidth: 1.5)
        }
        return l
    }()

    static let jazz: Look = {
        var l = Look("jazz", "Jazz graphique", "Aplats bleu, orange et noir",
                     bg: "#F1EDE4", text: "#111111", dim: "#555555", card: "#E6E0D4", line: "#111111", accent: "#1F4E9C")
        l.light = true; l.darkBand = true; l.titleFont = "Archivo"; l.upper = true; l.sectionUpper = true; l.radius = 0
        l.titleInk = .white; l.titleSub = Color(hex: "#CFE0FF")
        l.band = { c, w, h in
            fill(c, Color(hex: "#1F4E9C"), 0, 0, w, h)
            c.fill(circle(w + 10, h * 0.55, 90), with: .color(Color(hex: "#F28C28")))
            fill(c, Color(hex: "#111111"), w - 190, h * 0.55, 90, 90)
        }
        return l
    }()

    static let scandinave: Look = {
        var l = Look("scandinave", "Scandinave", "Chêne clair, crème, vert sauge",
                     bg: "#F6F2EA", text: "#2F3A33", dim: "#7D857E", card: "#FFFFFF", line: "#E8E1D4", accent: "#6F8F72")
        l.light = true; l.titleFont = "Nunito"; l.radius = 24
        l.titleInk = Color(hex: "#3C3326"); l.titleSub = Color(hex: "#6B5B44")
        l.band = { c, w, h in
            down(c, [Color(hex: "#E3C9A0"), Color(hex: "#D8BB8D")], 0, w, h)
            for x in stride(from: CGFloat(0), to: w, by: 11) { fill(c, Color(hex: "#12784F28"), x, 0, 3, h) }
        }
        return l
    }()

    static let platine: Look = {
        var l = Look("platine", "Platine", "Alu de platine, voyant rouge",
                     bg: "#1B1C1E", text: "#E9E9EA", dim: "#9A9B9F", card: "#26272A", line: "#3A3B3E", accent: "#FF4040")
        l.titleFont = "Bebas"; l.titleScale = 1.35; l.radius = 6; l.ring = Color(hex: "#3A3B3E"); l.ringWidth = 1.5
        l.titleInk = Color(hex: "#111111"); l.titleSub = Color(hex: "#333333")
        l.band = { c, w, h in
            c.fill(Path(CGRect(x: 0, y: 0, width: w, height: h)),
                   with: .linearGradient(Gradient(colors: [Color(hex: "#8E9095"), Color(hex: "#C9CBCF"), Color(hex: "#7C7E83")]),
                                         startPoint: .zero, endPoint: CGPoint(x: w, y: h)))
            for x in stride(from: CGFloat(60), to: w - 60, by: 9) { fill(c, Color(hex: "#8C222222"), x, h - 13, 4, 8) }
            halo(c, "#FF2D2D", 0.6, w - 70, h * 0.62, 18)
            c.fill(circle(w - 70, h * 0.62, 7), with: .color(Color(hex: "#FF2D2D")))
        }
        return l
    }()
}

private struct LookKey: EnvironmentKey { static let defaultValue = Look.classic }
extension EnvironmentValues {
    var look: Look {
        get { self[LookKey.self] }
        set { self[LookKey.self] = newValue }
    }
}

/// The current theme, and its exchange with the server.
@MainActor
final class Looks: ObservableObject {
    static let shared = Looks()
    @Published private(set) var current: Look
    private let defaults = UserDefaults.standard
    private var busy = false
    /// Picked here and not yet known by the server
    private var toSend: Bool {
        get { defaults.bool(forKey: "themeToSend") }
        set { defaults.set(newValue, forKey: "themeToSend") }
    }

    private init() { current = Look.byId(defaults.string(forKey: "theme") ?? "") ?? .classic }

    func pick(_ look: Look) {
        show(look)
        toSend = true
        Task { await sync() }
    }

    private func show(_ look: Look) {
        current = look
        defaults.set(look.id, forKey: "theme")
    }

    /// Sends the theme picked here, or takes the one picked on another device.
    func sync() async {
        guard !busy, Api.shared.signedIn else { return }
        busy = true
        defer { busy = false }
        do {
            while toSend {
                let sent = current.id
                try await Api.shared.setLook(sent)
                if current.id == sent { toSend = false; return }
            }
            let v = try await Api.shared.look()
            if toSend { return } // picked here meanwhile: it goes at the next pass
            if v.isEmpty {
                if current.id != "classic" { try await Api.shared.setLook(current.id) }
            } else if v != current.id, let l = Look.byId(v) {
                show(l)
            }
        } catch {} // server away or not updated yet: tried again later
    }
}

// ---- pieces of a themed page ----

/// The page title on its decorated band, which goes up behind the menu.
struct Banner<Trailing: View>: View {
    let title: String
    var subtitle: String? = nil
    @ViewBuilder var trailing: Trailing
    @Environment(\.look) private var look

    var body: some View {
        HStack(alignment: .center) {
            VStack(alignment: .leading, spacing: 4) {
                titleText
                if let subtitle { Text(subtitle).font(.callout).foregroundStyle(look.titleSub) }
            }
            Spacer()
            trailing
        }
        .padding(.horizontal, 60)
        .padding(.top, 20)
        .padding(.bottom, 44)
        .background { BandBackground(look: look) }
        .padding(.bottom, 24)
        .focusSection()
    }

    @ViewBuilder private var titleText: some View {
        let t = Text(look.upper ? title.uppercased() : title).font(look.title(62)).foregroundStyle(look.titleInk).lineLimit(1)
            .shadow(color: look.glow ?? .clear, radius: look.glow == nil ? 0 : 14)
        if look.stamp {
            t.padding(.horizontal, 18).padding(.vertical, 6)
                .overlay { RoundedRectangle(cornerRadius: 4).strokeBorder(look.titleInk, lineWidth: 4) }
                .rotationEffect(.degrees(-2))
        } else {
            t
        }
    }
}

extension Banner where Trailing == EmptyView {
    init(_ title: String, subtitle: String? = nil) {
        self.init(title: title, subtitle: subtitle) { EmptyView() }
    }
}

/// The band covers the whole width of the screen, also the margins, and what is above the title.
private struct BandBackground: View {
    let look: Look
    private static let above: CGFloat = 200
    private static let scale: CGFloat = 1.8

    var body: some View {
        if let band = look.band {
            GeometryReader { g in
                let width = UIScreen.main.bounds.width
                let height = g.size.height + Self.above
                Canvas { c, size in
                    c.scaleBy(x: Self.scale, y: Self.scale)
                    band(c, size.width / Self.scale, size.height / Self.scale)
                }
                .frame(width: width, height: height)
                .offset(x: -g.frame(in: .global).minX, y: -Self.above)
            }
        }
    }
}

struct SectionTitle: View {
    let text: String
    @Environment(\.look) private var look
    init(_ text: String) { self.text = text }

    var body: some View {
        Text(look.sectionUpper ? text.uppercased() : text)
            .font(look.section(38)).foregroundStyle(look.sectionInk)
            .shadow(color: look.id == "jukebox" ? (look.glow ?? .clear) : .clear, radius: look.id == "jukebox" ? 10 : 0)
            .padding(.horizontal, look.sectionChip == nil ? 0 : 14)
            .padding(.vertical, look.sectionChip == nil ? 0 : 4)
            .background(look.sectionChip ?? .clear)
    }
}

/// Buttons in the colours of the theme; the chosen one takes the colour of the words.
struct PillStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { Face(configuration: configuration) }
    private struct Face: View {
        let configuration: Configuration
        @Environment(\.look) private var look
        @Environment(\.isFocused) private var focused
        var body: some View {
            configuration.label
                .foregroundStyle(focused ? look.bg : look.text)
                .padding(.horizontal, 34).padding(.vertical, 18)
                .background(focused ? look.text : look.card, in: Capsule())
                .scaleEffect(configuration.isPressed ? 0.97 : focused ? 1.07 : 1)
                .animation(.easeOut(duration: 0.15), value: focused)
        }
    }
}

struct RowStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { Face(configuration: configuration) }
    private struct Face: View {
        let configuration: Configuration
        @Environment(\.look) private var look
        @Environment(\.isFocused) private var focused
        var body: some View {
            configuration.label
                .foregroundStyle(focused ? look.bg : look.text, focused ? look.bg.opacity(0.75) : look.dim)
                .padding(.horizontal, 24).padding(.vertical, 12)
                .background(focused ? look.text : .clear, in: RoundedRectangle(cornerRadius: min(look.radius, 16)))
                .opacity(configuration.isPressed ? 0.8 : 1)
        }
    }
}

/// Settings › Thème: the 13 themes, each drawn with its own band, font and colours.
struct ThemesView: View {
    @EnvironmentObject var looks: Looks

    var body: some View {
        ScrollView {
            Banner("Thème", subtitle: "Le même sur ton téléphone, ton PC et ton Apple TV : change-le ici, les autres suivent.")
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 40), count: 4), spacing: 44) {
                ForEach(Look.all) { l in
                    Button { looks.pick(l) } label: { ThemeCard(look: l, chosen: l.id == looks.current.id) }
                        .buttonStyle(CardStyle())
                }
            }
            .padding(.horizontal, 60).padding(.bottom, 80)
        }
        .scrollClipDisabled()
    }
}

struct CardStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { Face(configuration: configuration) }
    private struct Face: View {
        let configuration: Configuration
        @Environment(\.look) private var look
        @Environment(\.isFocused) private var focused
        var body: some View {
            configuration.label
                .overlay { RoundedRectangle(cornerRadius: 12).strokeBorder(focused ? look.text : .clear, lineWidth: 6) }
                .scaleEffect(focused ? 1.08 : 1)
                .shadow(color: .black.opacity(focused ? 0.4 : 0), radius: 20, y: 10)
                .animation(.easeOut(duration: 0.15), value: focused)
        }
    }
}

private struct ThemeCard: View {
    let look: Look
    let chosen: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(look.upper ? look.name.uppercased() : look.name)
                .font(look.title(30)).foregroundStyle(look.titleInk).lineLimit(1).minimumScaleFactor(0.6)
                .padding(.horizontal, 18)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
                .background {
                    if let band = look.band {
                        // drawn at the size of a page, the left part is shown: the ornaments of the right do not fit here
                        Canvas { c, size in band(c, 1070, size.height) }
                    }
                }
                .frame(height: 100)
                .clipped()
            HStack(spacing: 12) {
                ForEach(Array([look.accent, look.card, look.dim].enumerated()), id: \.offset) { _, c in
                    Circle().fill(c).overlay { Circle().strokeBorder(look.line, lineWidth: 1) }.frame(width: 26, height: 26)
                }
                Spacer()
                if chosen { Image(systemName: "checkmark.circle.fill").foregroundStyle(look.accent) }
            }
            .padding(.horizontal, 18).frame(height: 64)
        }
        .background(look.bg)
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .overlay { RoundedRectangle(cornerRadius: 12).strokeBorder(chosen ? look.accent : look.line, lineWidth: chosen ? 4 : 1) }
    }
}
