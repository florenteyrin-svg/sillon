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
    /// What Radarr / Sonarr are downloading right now (Seerr reads their queue every minute)
    let downloadStatus: [Download]?
}

struct Download: Decodable, Identifiable {
    struct Episode: Decodable {
        let seasonNumber: Int?
        let episodeNumber: Int?
    }
    let externalId: Int?
    let title: String?
    let status: String?
    let size: Double?
    let sizeLeft: Double?
    let timeLeft: String?
    let episode: Episode?

    var id: String { "\(externalId ?? 0)-\(title ?? "")-\(episode?.seasonNumber ?? 0)-\(episode?.episodeNumber ?? 0)" }

    var fraction: Double {
        guard let size, size > 0 else { return 0 }
        return min(1, max(0, (size - (sizeLeft ?? size)) / size))
    }

    var episodeLabel: String? {
        guard let s = episode?.seasonNumber, let e = episode?.episodeNumber else { return nil }
        return String(format: "S%02dE%02d", s, e)
    }

    /// "1 Go sur 4 Go · encore 12 min"
    var detail: String {
        var parts: [String] = []
        if let size, size > 0 {
            parts.append("\(Download.bytes(size - (sizeLeft ?? 0))) sur \(Download.bytes(size))")
        }
        if status == "queued" || status == "delay" { parts.append("en attente") }
        else if status == "paused" { parts.append("en pause") }
        else if let t = Download.remaining(timeLeft) { parts.append("encore " + t) }
        return parts.joined(separator: " · ")
    }

    static func bytes(_ b: Double) -> String {
        b >= 1_000_000_000 ? String(format: "%.1f Go", b / 1_000_000_000) : String(format: "%.0f Mo", b / 1_000_000)
    }

    /// Radarr / Sonarr give "hh:mm:ss" or "d.hh:mm:ss".
    static func remaining(_ raw: String?) -> String? {
        guard let raw, !raw.isEmpty else { return nil }
        var days = 0
        var clock = Substring(raw)
        if let dot = raw.firstIndex(of: "."), dot < (raw.firstIndex(of: ":") ?? raw.endIndex) {
            days = Int(raw[..<dot]) ?? 0
            clock = raw[raw.index(after: dot)...]
        }
        let p = clock.split(separator: ":").compactMap { Int(Double($0) ?? 0) }
        guard p.count >= 2 else { return nil }
        let h = days * 24 + p[0], m = p[1]
        if h > 0 { return "\(h) h \(String(format: "%02d", m))" }
        return m > 0 ? "\(m) min" : "moins d'une minute"
    }
}

/// One entry of Seerr's media list (no title: the page is loaded for that).
struct MediaRow: Decodable {
    let tmdbId: Int
    let mediaType: String
    let status: Int?
    let downloadStatus: [Download]?
}

struct Video: Decodable {
    let key: String?
    let name: String?
    let site: String?
    let type: String?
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

    init(tmdbId: Int, mediaType: String, title: String?, posterPath: String?, backdropPath: String?, mediaInfo: MediaInfo?) {
        self.tmdbId = tmdbId; self.mediaType = mediaType; self.title = title; self.name = nil
        self.posterPath = posterPath; self.backdropPath = backdropPath
        self.releaseDate = nil; self.firstAirDate = nil; self.mediaInfo = mediaInfo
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
    let relatedVideos: [Video]?

    var displayTitle: String { title ?? name ?? "" }
    var year: String? {
        guard let d = releaseDate ?? firstAirDate, d.count >= 4 else { return nil }
        return String(d.prefix(4))
    }
    /// The YouTube trailer (else a teaser, else any YouTube video).
    var trailer: Video? {
        let yt = (relatedVideos ?? []).filter { $0.site == "YouTube" && !($0.key ?? "").isEmpty }
        return yt.first { $0.type == "Trailer" } ?? yt.first { $0.type == "Teaser" } ?? yt.first
    }
    var downloads: [Download] { mediaInfo?.downloadStatus ?? [] }

    /// Real seasons (no "specials" season 0).
    var realSeasons: [Season] { (seasons ?? []).filter { $0.seasonNumber > 0 } }
    func seasonStatus(_ n: Int) -> Int? {
        mediaInfo?.seasons?.first { $0.seasonNumber == n }?.status
    }
}

/// A film or series being downloaded, for the Downloads tab.
struct DownloadEntry: Identifiable {
    let item: Item
    let downloads: [Download]
    var id: String { item.id }
}

/// Where a request can go: a Radarr / Sonarr server and one of its folders.
struct FolderChoice: Identifiable, Hashable {
    let serverId: Int
    let profileId: Int?
    let path: String
    let label: String
    var id: String { "\(serverId)|\(path)" }
    var isAnimation: Bool { (label + path).lowercased().contains("anim") }
}

struct GenreItem: Decodable, Identifiable, Hashable {
    let id: Int
    let name: String
}

struct Provider: Decodable, Identifiable {
    let id: Int
    let name: String
    let logoPath: String?
    let displayPriority: Double?
}
