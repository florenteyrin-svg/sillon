import Foundation

struct Page<T: Decodable>: Decodable {
    let page: Int?
    let totalPages: Int?
    let results: [T]
}

struct SeasonStatus: Decodable {
    let seasonNumber: Int
    let status: Int?
}

struct MediaInfo: Decodable {
    let status: Int?
    let seasons: [SeasonStatus]?
}

/// Seerr media status: 2 asked, 3 being downloaded, 4 partly there, 5 available.
enum Status {
    static func label(_ s: Int?) -> String? {
        switch s {
        case 2: return "Demandé"
        case 3: return "En téléchargement"
        case 4: return "En partie disponible"
        case 5: return "Disponible"
        default: return nil
        }
    }
}

/// A film or a series in a list (discover, search).
struct Item: Decodable, Identifiable, Hashable {
    let tmdbId: Int
    let mediaType: String?
    let title: String?
    let name: String?
    let posterPath: String?
    let backdropPath: String?
    let releaseDate: String?
    let firstAirDate: String?
    let mediaInfo: MediaInfo?

    enum CodingKeys: String, CodingKey {
        case tmdbId = "id", mediaType, title, name, posterPath, backdropPath, releaseDate, firstAirDate, mediaInfo
    }

    var id: String { (mediaType ?? "movie") + "-" + String(tmdbId) }
    var isTv: Bool { mediaType == "tv" }
    var displayTitle: String { title ?? name ?? "" }
    var year: String? {
        guard let d = releaseDate ?? firstAirDate, d.count >= 4 else { return nil }
        return String(d.prefix(4))
    }

    static func == (a: Item, b: Item) -> Bool { a.id == b.id }
    func hash(into h: inout Hasher) { h.combine(id) }
}

struct Genre: Decodable { let name: String }

struct Season: Decodable, Identifiable {
    let seasonNumber: Int
    let name: String?
    let episodeCount: Int?
    var id: Int { seasonNumber }
}

/// The page of one film or series.
struct Details: Decodable {
    let id: Int
    let title: String?
    let name: String?
    let tagline: String?
    let overview: String?
    let posterPath: String?
    let backdropPath: String?
    let releaseDate: String?
    let firstAirDate: String?
    let runtime: Int?
    let genres: [Genre]?
    let voteAverage: Double?
    let seasons: [Season]?
    let mediaInfo: MediaInfo?

    var displayTitle: String { title ?? name ?? "" }
    var year: String? {
        guard let d = releaseDate ?? firstAirDate, d.count >= 4 else { return nil }
        return String(d.prefix(4))
    }
    /// Real seasons (no "specials" season 0).
    var realSeasons: [Season] { (seasons ?? []).filter { $0.seasonNumber > 0 } }
    func seasonStatus(_ n: Int) -> Int? {
        mediaInfo?.seasons?.first { $0.seasonNumber == n }?.status
    }
}
