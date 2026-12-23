import Foundation

// What the Sillon server sends (its Subsonic API for the library, its own API for Dolby Atmos).

struct Album: Codable, Identifiable, Hashable {
    let id: String
    var name: String
    var artist: String?
    var artistId: String?
    var songCount: Int?
    var duration: Int?
    var year: Int?
    var quality: String?
    /// album | single | compilation: the folder it was sorted into
    var kind: String?
    var song: [Song]?
}

/// Albums sorted like the folders: Albums, Singles, Compilations (the empty ones are left out).
struct AlbumKind: Identifiable {
    let id: String
    let one: String
    let many: String
    let albums: [Album]
    var count: String { "\(albums.count) \(albums.count > 1 ? many : one)" }

    static func split(_ all: [Album]) -> [AlbumKind] {
        [AlbumKind(id: "Albums", one: "album", many: "albums", albums: all.filter { $0.kind != "single" && $0.kind != "compilation" }),
         AlbumKind(id: "Singles et EP", one: "single", many: "singles", albums: all.filter { $0.kind == "single" }),
         AlbumKind(id: "Compilations", one: "compilation", many: "compilations", albums: all.filter { $0.kind == "compilation" })]
            .filter { !$0.albums.isEmpty }
    }
}

struct Song: Codable, Identifiable, Hashable {
    let id: String
    var title: String
    var artist: String?
    var album: String?
    var albumId: String?
    var track: Int?
    var discNumber: Int?
    var duration: Int?
    var suffix: String?
    var quality: String?
    var starred: String?
}

struct Artist: Codable, Identifiable, Hashable {
    let id: String
    var name: String
    var albumCount: Int?
    var album: [Album]?
}

struct Playlist: Codable, Identifiable, Hashable {
    let id: String
    var name: String
    var songCount: Int?
    var duration: Int?
    var coverArt: String?
    var entry: [Song]?
}

struct AtmosAlbum: Codable, Identifiable, Hashable {
    let id: String
    var libraryId: String?
    var name: String
    var artist: String
    var year: Int
    var songCount: Int
    var duration: Double
    var songs: [AtmosSong]?
}

struct AtmosSong: Codable, Identifiable, Hashable {
    let id: String
    var title: String
    var artist: String
    var track: Int
    var disc: Int
    var duration: Double
    var codec: String
    var channels: Int
}

/// Where a page leads (navigation).
enum Route: Hashable {
    case album(String)
    case atmosAlbum(String)
    case artist(String)
    case playlist(String)
    case settings
    case themes
}

/// A song ready to be played.
struct Track: Identifiable, Hashable {
    let id: String          // unique in the queue
    let songId: String      // library id (for "écoutés récemment"), empty for Atmos
    let title: String
    let artist: String
    let album: String
    let cover: URL?
    let url: URL
    let fallback: URL?      // converted by the server, when the Apple TV cannot read the file
    let duration: Double
    let atmos: Bool
    let quality: String?
}

// ---- Subsonic envelopes ----

struct SubsonicEnvelope: Decodable {
    let response: SubsonicResponse
    enum CodingKeys: String, CodingKey { case response = "subsonic-response" }
}

struct SubsonicResponse: Decodable {
    struct Failure: Decodable { let message: String? }
    struct AlbumList: Decodable { let album: [Album]? }
    struct Index: Decodable { let artist: [Artist]? }
    struct Artists: Decodable { let index: [Index]? }
    struct Playlists: Decodable { let playlist: [Playlist]? }
    struct Search: Decodable { let artist: [Artist]?; let album: [Album]?; let song: [Song]? }
    struct Songs: Decodable { let song: [Song]? }
    struct LyricsList: Decodable { let structuredLyrics: [Lyrics]? }

    let status: String
    let error: Failure?
    let albumList2: AlbumList?
    let album: Album?
    let artists: Artists?
    let artist: Artist?
    let playlists: Playlists?
    let playlist: Playlist?
    let searchResult3: Search?
    let starred2: Search?
    let randomSongs: Songs?
    let lyricsList: LyricsList?
}

extension Int {
    /// 3:07 / 1:02:44
    var clock: String {
        let h = self / 3600, m = (self % 3600) / 60, s = self % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
    }
}

extension Double {
    var clock: String { Int(self.isFinite ? self.rounded() : 0).clock }
}
