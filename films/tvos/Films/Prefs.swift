import Foundation

/// One choice of a list (code sent to Seerr, name shown).
struct Option: Identifiable, Hashable {
    let code: String
    let name: String
    init(_ code: String, _ name: String) { self.code = code; self.name = name }
    var id: String { code }
}

/// The choices of the Settings tab (kept on the Apple TV).
@MainActor
final class Prefs: ObservableObject {
    static let shared = Prefs()
    private let d = UserDefaults.standard

    /// Country of the streaming services and age ratings
    @Published var region: String { didSet { d.set(region, forKey: "p.region"); bump() } }
    /// Streaming services to keep (empty = all films)
    @Published var providers: Set<Int> { didSet { d.set(Array(providers), forKey: "p.providers"); bump() } }
    /// Original language ("" = all)
    @Published var originalLanguage: String { didSet { d.set(originalLanguage, forKey: "p.lang"); bump() } }
    /// Hide films almost nobody watched (where the odd and adult-looking ones hide)
    @Published var hideObscure: Bool { didSet { d.set(hideObscure, forKey: "p.obscure"); bump() } }
    /// Highest age rating ("" = no limit, "U" = all ages, "10", "12", "16")
    @Published var maxRating: String { didSet { d.set(maxRating, forKey: "p.rating"); bump() } }
    /// Genres shown as rows on the home page (film genre ids)
    @Published var homeGenres: [Int] { didSet { d.set(homeGenres, forKey: "p.genres"); bump() } }

    /// Changes each time a choice changes, so the lists load again.
    @Published private(set) var version = 0
    private func bump() { version += 1 }

    static let regions: [Option] = [
        Option("FR", "France"), Option("BE", "Belgique"), Option("CH", "Suisse"), Option("CA", "Canada"),
        Option("LU", "Luxembourg"), Option("US", "États-Unis"), Option("GB", "Royaume-Uni"),
    ]
    static let languages: [Option] = [
        Option("", "Toutes les langues"), Option("fr", "Français"), Option("en", "Anglais"), Option("es", "Espagnol"),
        Option("it", "Italien"), Option("de", "Allemand"), Option("ja", "Japonais"), Option("ko", "Coréen"),
    ]
    static let ratings: [Option] = [
        Option("", "Pas de limite"), Option("16", "Moins de 16 ans"), Option("12", "Moins de 12 ans"),
        Option("10", "Moins de 10 ans"), Option("U", "Tous publics"),
    ]

    private init() {
        region = d.string(forKey: "p.region") ?? "FR"
        providers = Set((d.array(forKey: "p.providers") as? [Int]) ?? [])
        originalLanguage = d.string(forKey: "p.lang") ?? ""
        hideObscure = d.object(forKey: "p.obscure") as? Bool ?? true
        maxRating = d.string(forKey: "p.rating") ?? ""
        // Animation, Comédie, Action, Familial, Science-Fiction
        homeGenres = (d.array(forKey: "p.genres") as? [Int]) ?? [16, 35, 28, 10751, 878]
    }

    /// The filters added to every film / series list.
    func filters(tv: Bool) -> [(String, String)] {
        var q: [(String, String)] = [("watchRegion", region)]
        if !providers.isEmpty {
            q.append(("watchProviders", providers.sorted().map(String.init).joined(separator: "|")))
        }
        if !originalLanguage.isEmpty { q.append(("language", originalLanguage)) }
        if hideObscure { q.append(("voteCountGte", tv ? "40" : "150")) }
        if !maxRating.isEmpty {
            // TMDB French ratings: films U/10/12/16/18, series NR/10/12/16/18
            let r = (tv && maxRating == "U") ? "NR" : maxRating
            q += [("certificationCountry", "FR"), ("certificationLte", r), ("certificationMode", "range")]
        }
        return q
    }
}
