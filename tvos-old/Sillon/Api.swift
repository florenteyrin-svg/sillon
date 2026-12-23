import UIKit

struct ApiError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

/// The Sillon server: sign-in, the library (Subsonic API) and the Dolby Atmos versions.
@MainActor
final class Api: ObservableObject {
    static let shared = Api()

    @Published private(set) var server: String
    @Published private(set) var user: String
    @Published private(set) var apiKey: String
    /// Library album id -> its Dolby Atmos version
    @Published private(set) var atmosByLibrary: [String: AtmosAlbum] = [:]
    @Published private(set) var atmosAlbums: [AtmosAlbum] = []

    var signedIn: Bool { !apiKey.isEmpty && !server.isEmpty }

    private let defaults = UserDefaults.standard
    private let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 40
        return URLSession(configuration: c)
    }()

    private init() {
        server = defaults.string(forKey: "server") ?? ""
        user = defaults.string(forKey: "user") ?? ""
        apiKey = defaults.string(forKey: "apiKey") ?? ""
    }

    // ---- sign-in ----

    func signIn(server raw: String, user: String, password: String) async throws {
        var url = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        while url.hasSuffix("/") { url.removeLast() }
        if !url.lowercased().hasPrefix("http") { url = "https://" + url }
        guard let me = URL(string: url + "/api/me") else { throw ApiError(message: "Adresse du serveur invalide") }
        var req = URLRequest(url: me)
        let auth = Data("\(user):\(password)".utf8).base64EncodedString()
        req.setValue("Basic \(auth)", forHTTPHeaderField: "Authorization")
        let (data, res) = try await session.data(for: req)
        let code = (res as? HTTPURLResponse)?.statusCode ?? 0
        if code == 401 { throw ApiError(message: "Utilisateur ou mot de passe incorrect") }
        if code != 200 { throw ApiError(message: "Le serveur répond \(code)") }
        struct Me: Decodable { let name: String?; let apiKey: String? }
        let m = try JSONDecoder().decode(Me.self, from: data)
        guard let key = m.apiKey, !key.isEmpty else { throw ApiError(message: "Réponse du serveur incomplète") }
        self.server = url
        self.user = m.name ?? user
        self.apiKey = key
        defaults.set(url, forKey: "server")
        defaults.set(self.user, forKey: "user")
        defaults.set(key, forKey: "apiKey")
    }

    func signOut() {
        apiKey = ""
        defaults.removeObject(forKey: "apiKey")
        atmosAlbums = []
        atmosByLibrary = [:]
        favorites = []
    }

    // ---- addresses the player and images load directly ----

    func url(_ path: String, _ query: [(String, String?)] = []) -> URL {
        var c = URLComponents(string: server + path)!
        var items = c.queryItems ?? []
        items.append(URLQueryItem(name: "apiKey", value: apiKey))
        items.append(URLQueryItem(name: "c", value: "sillon-tvos"))
        items.append(URLQueryItem(name: "v", value: "1.16.1"))
        for (k, v) in query { if let v { items.append(URLQueryItem(name: k, value: v)) } }
        c.queryItems = items
        return c.url!
    }

    func cover(_ id: String?, size: Int = 600) -> URL? {
        guard let id, !id.isEmpty else { return nil }
        return url("/rest/getCoverArt", [("id", id), ("size", String(size))])
    }

    func atmosCover(_ id: String, size: Int = 600) -> URL {
        url("/api/atmos/cover/" + id, [("size", String(size))])
    }

    /// Formats the Apple TV reads itself; the others are converted by the server.
    private static let native: Set<String> = ["flac", "mp3", "m4a", "alac", "aac", "wav", "aif", "aiff", "mp4"]

    func track(_ s: Song, albumName: String? = nil) -> Track {
        let suffix = (s.suffix ?? "").lowercased()
        let raw = url("/rest/stream", [("id", s.id)])
        let converted = url("/rest/stream", [("id", s.id), ("format", "aac"), ("maxBitRate", "320")])
        let isNative = Api.native.contains(suffix)
        return Track(id: UUID().uuidString, songId: s.id, title: s.title, artist: s.artist ?? "", album: s.album ?? albumName ?? "",
                     cover: cover(s.albumId ?? s.id), url: isNative ? raw : converted, fallback: isNative ? converted : nil,
                     duration: Double(s.duration ?? 0), atmos: false, quality: s.quality)
    }

    func track(_ s: AtmosSong, album: AtmosAlbum) -> Track {
        Track(id: UUID().uuidString, songId: "", title: s.title, artist: s.artist, album: album.name,
              cover: atmosCover(album.id), url: url("/api/atmos/stream/" + s.id), fallback: nil,
              duration: s.duration, atmos: true, quality: "atmos")
    }

    // ---- Subsonic ----

    private func subsonic(_ method: String, _ query: [(String, String?)] = []) async throws -> SubsonicResponse {
        let (data, res) = try await session.data(from: url("/rest/" + method, [("f", "json")] + query))
        if let code = (res as? HTTPURLResponse)?.statusCode, code == 401 {
            throw ApiError(message: "Session expirée : reconnecte-toi dans Réglages")
        }
        let r = try JSONDecoder().decode(SubsonicEnvelope.self, from: data).response
        if r.status == "failed" { throw ApiError(message: r.error?.message ?? "Erreur du serveur") }
        return r
    }

    func albumList(_ type: String, size: Int = 40, offset: Int = 0) async throws -> [Album] {
        try await subsonic("getAlbumList2", [("type", type), ("size", String(size)), ("offset", String(offset))]).albumList2?.album ?? []
    }

    func album(_ id: String) async throws -> Album {
        guard let a = try await subsonic("getAlbum", [("id", id)]).album else { throw ApiError(message: "Album introuvable") }
        return a
    }

    func artists() async throws -> [Artist] {
        (try await subsonic("getArtists").artists?.index ?? []).flatMap { $0.artist ?? [] }
    }

    func artist(_ id: String) async throws -> Artist {
        guard let a = try await subsonic("getArtist", [("id", id)]).artist else { throw ApiError(message: "Artiste introuvable") }
        return a
    }

    func playlists() async throws -> [Playlist] {
        try await subsonic("getPlaylists").playlists?.playlist ?? []
    }

    func playlist(_ id: String) async throws -> Playlist {
        guard let p = try await subsonic("getPlaylist", [("id", id)]).playlist else { throw ApiError(message: "Playlist introuvable") }
        return p
    }

    func search(_ q: String) async throws -> SubsonicResponse.Search {
        try await subsonic("search3", [("query", q), ("artistCount", "12"), ("albumCount", "24"), ("songCount", "40")]).searchResult3
            ?? .init(artist: nil, album: nil, song: nil)
    }

    func starred() async throws -> SubsonicResponse.Search {
        try await subsonic("getStarred2").starred2 ?? .init(artist: nil, album: nil, song: nil)
    }

    func randomSongs(_ n: Int = 100) async throws -> [Song] {
        try await subsonic("getRandomSongs", [("size", String(n))]).randomSongs?.song ?? []
    }

    /// The songs with a heart
    @Published private(set) var favorites: Set<String> = []

    func loadFavorites() async {
        if let s = try? await starred() { favorites = Set((s.song ?? []).map(\.id)) }
    }

    func toggleFavorite(_ id: String) {
        let on = !favorites.contains(id)
        if on { favorites.insert(id) } else { favorites.remove(id) }
        Task {
            do { _ = try await subsonic(on ? "star" : "unstar", [("id", id)]) } catch {
                // the server did not take it: the heart goes back
                if on { favorites.remove(id) } else { favorites.insert(id) }
                Player.shared.message = "Favori non enregistré : " + error.localizedDescription
            }
        }
    }

    func lyrics(_ id: String) async throws -> Lyrics? {
        try await subsonic("getLyricsBySongId", [("id", id)]).lyricsList?.structuredLyrics?.first
    }

    /// A whole album or playlist, to play it without opening it
    func albumTracks(_ id: String) async -> [Track] {
        guard let a = try? await album(id) else { return [] }
        return (a.song ?? []).map { track($0, albumName: a.name) }
    }

    func playlistTracks(_ id: String) async -> [Track] {
        ((try? await playlist(id))?.entry ?? []).map { track($0) }
    }

    func scrobble(_ id: String) async {
        _ = try? await subsonic("scrobble", [("id", id), ("submission", "true")])
    }

    // ---- spectrum, clips ----

    private func check(_ res: URLResponse) throws {
        let code = (res as? HTTPURLResponse)?.statusCode ?? 0
        if code == 404 { throw ApiError(message: "Le serveur Sillon n'est pas à jour") }
        if code != 200 { throw ApiError(message: "Le serveur répond \(code)") }
    }

    /// The first time, the server decodes the whole song: a few seconds, more on a small machine.
    private let patient: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 180
        return URLSession(configuration: c)
    }()

    func spectrum(_ id: String) async throws -> SpectrumInfo {
        struct Failure: Decodable { let error: String? }
        let (data, res) = try await patient.data(from: url("/api/spectrum/" + id))
        if let code = (res as? HTTPURLResponse)?.statusCode, code != 200, let e = (try? JSONDecoder().decode(Failure.self, from: data))?.error {
            throw ApiError(message: e)
        }
        try check(res)
        return try JSONDecoder().decode(SpectrumInfo.self, from: data)
    }

    func spectrumImage(_ id: String, version: String) async throws -> UIImage {
        // "v" is already the version of the Subsonic API in url(): it is replaced by the picture's
        var c = URLComponents(url: url("/api/spectrum/" + id + "/image"), resolvingAgainstBaseURL: false)!
        c.queryItems = c.queryItems!.filter { $0.name != "v" } + [URLQueryItem(name: "v", value: version)]
        let (data, res) = try await patient.data(from: c.url!)
        try check(res)
        guard let img = UIImage(data: data) else { throw ApiError(message: "image illisible") }
        return img
    }

    func clips() async throws -> [Clip] {
        struct List: Decodable { let clips: [Clip]? }
        let (data, res) = try await session.data(from: url("/api/clips"))
        try check(res)
        return try JSONDecoder().decode(List.self, from: data).clips ?? []
    }

    // ---- Dolby Atmos ----

    /// Why the Atmos list is empty (server not updated, still reading the folder...).
    @Published private(set) var atmosNote: String?
    @Published private(set) var atmosIndexing = false

    func loadAtmos() async {
        struct List: Decodable { let albums: [AtmosAlbum]; let indexing: Bool? }
        do {
            let (data, res) = try await session.data(from: url("/api/atmos/albums"))
            let code = (res as? HTTPURLResponse)?.statusCode ?? 0
            if code == 404 {
                atmosNote = "Le serveur Sillon n'est pas à jour : lance « docker pull ghcr.io/florenteyrin-svg/sillon:latest » puis « docker compose up -d »."
                return
            }
            if code != 200 {
                atmosNote = "Le serveur répond \(code)"
                return
            }
            let list = try JSONDecoder().decode(List.self, from: data)
            atmosAlbums = list.albums
            atmosIndexing = list.indexing ?? false
            var by: [String: AtmosAlbum] = [:]
            for a in list.albums { if let lib = a.libraryId { by[lib] = a } }
            atmosByLibrary = by
            atmosNote = atmosIndexing && list.albums.isEmpty
                ? "Le serveur lit le dossier « Mes Dolby Atmos » (la première fois, ça prend quelques minutes)…" : nil
        } catch {
            atmosNote = error.localizedDescription
        }
    }

    func atmosAlbum(_ id: String) async throws -> AtmosAlbum {
        struct One: Decodable { let album: AtmosAlbum }
        let (data, res) = try await session.data(from: url("/api/atmos/album/" + id))
        if (res as? HTTPURLResponse)?.statusCode == 404 { throw ApiError(message: "Pas de version Dolby Atmos") }
        return try JSONDecoder().decode(One.self, from: data).album
    }
}
