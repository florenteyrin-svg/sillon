import Foundation
import Security

struct ApiError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

/// Saved sign-in (the password stays in the Keychain, so the app signs in again by itself).
enum Keychain {
    private static func query(_ key: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: "films",
         kSecAttrAccount as String: key]
    }

    static func set(_ value: String, for key: String) {
        SecItemDelete(query(key) as CFDictionary)
        var add = query(key)
        add[kSecValueData as String] = Data(value.utf8)
        if SecItemAdd(add as CFDictionary, nil) != errSecSuccess {
            // Some re-signed apps get no Keychain: keep it on the Apple TV anyway
            UserDefaults.standard.set(value, forKey: "kc." + key)
        }
    }

    static func get(_ key: String) -> String? {
        var q = query(key)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: AnyObject?
        if SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data {
            return String(data: d, encoding: .utf8)
        }
        return UserDefaults.standard.string(forKey: "kc." + key)
    }

    static func remove(_ key: String) {
        SecItemDelete(query(key) as CFDictionary)
        UserDefaults.standard.removeObject(forKey: "kc." + key)
    }
}

/// The Seerr server.
@MainActor
final class Api: ObservableObject {
    static let shared = Api()
    static let defaultServer = "https://films.tazr2.ovh"

    @Published private(set) var server: String
    @Published private(set) var user: String
    @Published private(set) var signedIn: Bool
    @Published private(set) var checking = true

    private let defaults = UserDefaults.standard
    private let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 30
        c.httpCookieStorage = HTTPCookieStorage.shared
        c.httpShouldSetCookies = true
        c.httpCookieAcceptPolicy = .always
        return URLSession(configuration: c)
    }()

    private init() {
        server = defaults.string(forKey: "server") ?? Api.defaultServer
        user = defaults.string(forKey: "user") ?? ""
        signedIn = Keychain.get("password") != nil
    }

    // ---- sign-in ----

    /// local = a Seerr account (e-mail), otherwise the Jellyfin account.
    func signIn(server raw: String, user: String, password: String, local: Bool) async throws {
        var url = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        while url.hasSuffix("/") { url.removeLast() }
        if !url.lowercased().hasPrefix("http") {
            let lan = url.hasPrefix("10.") || url.hasPrefix("192.168.") || url.hasPrefix("172.") || url.contains(":")
            url = (lan ? "http://" : "https://") + url
        }
        try await login(server: url, user: user, password: password, local: local)
        self.server = url
        self.user = user
        defaults.set(url, forKey: "server")
        defaults.set(user, forKey: "user")
        defaults.set(local, forKey: "local")
        Keychain.set(password, for: "password")
        signedIn = true
    }

    private func login(server: String, user: String, password: String, local: Bool) async throws {
        guard let url = URL(string: server + (local ? "/api/v1/auth/local" : "/api/v1/auth/jellyfin")) else {
            throw ApiError(message: "Adresse du serveur invalide")
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let body: [String: String] = local ? ["email": user, "password": password] : ["username": user, "password": password]
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        let res: URLResponse
        do {
            (_, res) = try await session.data(for: req)
        } catch {
            throw ApiError(message: "Serveur injoignable : vérifie l'adresse et ta connexion.")
        }
        let code = (res as? HTTPURLResponse)?.statusCode ?? 0
        if code == 401 || code == 403 { throw ApiError(message: "Identifiant ou mot de passe incorrect") }
        if code == 500 && local { throw ApiError(message: "Connexion locale refusée : active-la dans Seerr (Réglages › Utilisateurs)") }
        if code < 200 || code >= 300 { throw ApiError(message: "Le serveur répond \(code)") }
    }

    /// At launch: is the saved session still good? If not, sign in again with the saved password.
    func check() async {
        defer { checking = false }
        guard signedIn else { return }
        if (try? await call("GET", "/auth/me", retry: false)) != nil { return }
        // If the server is only unreachable, stay signed in: the pages will say so
        _ = try? await relogin()
    }

    private func relogin() async throws {
        guard let pw = Keychain.get("password") else { throw ApiError(message: "Reconnecte-toi dans Réglages") }
        try await login(server: server, user: user, password: pw, local: defaults.bool(forKey: "local"))
    }

    func signOut() {
        Keychain.remove("password")
        HTTPCookieStorage.shared.cookies?.forEach { HTTPCookieStorage.shared.deleteCookie($0) }
        signedIn = false
    }

    // ---- calls ----

    private static let safe = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~")

    /// Only the TMDB routes take "language": Seerr refuses any parameter a route does not know.
    private static let frenchRoutes = ["/discover/trending", "/search", "/movie/", "/tv/", "/genres"]

    private func makeURL(_ path: String, _ query: [(String, String)], method: String) -> URL? {
        let french = method == "GET" && Api.frenchRoutes.contains { path.hasPrefix($0) } && !query.contains { $0.0 == "language" }
        let all = french ? query + [("language", "fr")] : query
        let q = all.map { k, v in k + "=" + (v.addingPercentEncoding(withAllowedCharacters: Api.safe) ?? v) }
            .joined(separator: "&")
        return URL(string: server + "/api/v1" + path + "?" + q)
    }

    @discardableResult
    private func call(_ method: String, _ path: String, _ query: [(String, String)] = [], body: Data? = nil,
                      retry: Bool = true) async throws -> Data {
        guard let url = makeURL(path, query, method: method) else { throw ApiError(message: "Adresse invalide") }
        var req = URLRequest(url: url)
        req.httpMethod = method
        if let body {
            req.httpBody = body
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let data: Data, res: URLResponse
        do {
            (data, res) = try await session.data(for: req)
        } catch let e as URLError where e.code == .cancelled {
            throw CancellationError()
        } catch {
            throw ApiError(message: "Serveur injoignable : vérifie ta connexion.")
        }
        let code = (res as? HTTPURLResponse)?.statusCode ?? 0
        if (code == 401 || code == 403) && retry {
            try await relogin()
            return try await call(method, path, query, body: body, retry: false)
        }
        if code == 401 { throw ApiError(message: "Session expirée : reconnecte-toi dans Réglages") }
        if code == 409 { throw ApiError(message: "Déjà demandé.") }
        if code < 200 || code >= 300 {
            struct Msg: Decodable { let message: String?; let error: String? }
            let m = try? JSONDecoder().decode(Msg.self, from: data)
            throw ApiError(message: "Le serveur répond \(code)" + ((m?.message ?? m?.error).map { " : " + $0 } ?? ""))
        }
        return data
    }

    private func list(_ path: String, page: Int, _ extra: [(String, String)] = []) async throws -> Page<Item> {
        let data = try await call("GET", path, [("page", String(page))] + extra)
        let p = try JSONDecoder().decode(Page<Item>.self, from: data)
        let items = p.results.filter { $0.mediaType == nil || $0.mediaType == "movie" || $0.mediaType == "tv" }
        return Page(page: p.page, totalPages: p.totalPages, results: items)
    }

    func trending(page: Int = 1) async throws -> Page<Item> { try await list("/discover/trending", page: page) }

    /// Films or series, filtered by the Settings (country, streaming, language, age) and a genre.
    func discover(tv: Bool, genre: Int? = nil, upcoming: Bool = false, page: Int = 1) async throws -> Page<Item> {
        var q = Prefs.shared.filters(tv: tv)
        if let genre { q.append(("genre", String(genre))) }
        if upcoming {
            let f = DateFormatter()
            f.dateFormat = "yyyy-MM-dd"
            q.append((tv ? "firstAirDateGte" : "primaryReleaseDateGte", f.string(from: Date())))
            // nothing is much voted or on a streaming service before it comes out
            q.removeAll { ["voteCountGte", "watchProviders"].contains($0.0) }
        }
        return try await list(tv ? "/discover/tv" : "/discover/movies", page: page, q)
    }

    private var genreCache: [Bool: [GenreItem]] = [:]

    func genres(tv: Bool) async -> [GenreItem] {
        if let c = genreCache[tv] { return c }
        guard let data = try? await call("GET", tv ? "/genres/tv" : "/genres/movie"),
              let g = try? JSONDecoder().decode([GenreItem].self, from: data) else { return [] }
        genreCache[tv] = g
        return g
    }

    /// Streaming services of a country, the best known first.
    func providers(tv: Bool, region: String) async -> [Provider] {
        guard let data = try? await call("GET", tv ? "/watchproviders/tv" : "/watchproviders/movies", [("watchRegion", region)]),
              let p = try? JSONDecoder().decode([Provider].self, from: data) else { return [] }
        return p.sorted { ($0.displayPriority ?? 999) < ($1.displayPriority ?? 999) }
    }
    func search(_ q: String, page: Int = 1) async throws -> Page<Item> { try await list("/search", page: page, [("query", q)]) }

    func details(_ item: Item) async throws -> Details {
        let data = try await call("GET", (item.isTv ? "/tv/" : "/movie/") + String(item.tmdbId))
        return try JSONDecoder().decode(Details.self, from: data)
    }

    private var folderCache: [Bool: [FolderChoice]] = [:]

    /// The folders a film (Radarr) or a series (Sonarr) can go to.
    func folders(tv: Bool) async -> [FolderChoice] {
        if let c = folderCache[tv], !c.isEmpty { return c }
        struct Server: Decodable { let id: Int; let name: String?; let is4k: Bool?; let isDefault: Bool?; let activeProfileId: Int? }
        struct Folder: Decodable { let path: String }
        struct Full: Decodable { let rootFolders: [Folder]? }
        let kind = tv ? "sonarr" : "radarr"
        guard let data = try? await call("GET", "/service/" + kind),
              let servers = try? JSONDecoder().decode([Server].self, from: data) else { return [] }
        let normal = servers.filter { $0.is4k != true }.sorted { ($0.isDefault == true ? 0 : 1) < ($1.isDefault == true ? 0 : 1) }
        var out: [FolderChoice] = []
        for srv in normal {
            guard let d = try? await call("GET", "/service/\(kind)/\(srv.id)"),
                  let full = try? JSONDecoder().decode(Full.self, from: d) else { continue }
            for f in full.rootFolders ?? [] {
                let last = f.path.split(separator: "/").last.map(String.init) ?? f.path
                let label = normal.count > 1 ? "\(srv.name ?? kind) · \(last)" : last
                out.append(FolderChoice(serverId: srv.id, profileId: srv.activeProfileId, path: f.path, label: label))
            }
        }
        folderCache[tv] = out
        return out
    }

    /// Asks for a film, or for some seasons of a series, into the chosen folder.
    func request(_ item: Item, seasons: [Int] = [], folder: FolderChoice? = nil) async throws {
        var body: [String: Any] = ["mediaType": item.isTv ? "tv" : "movie", "mediaId": item.tmdbId, "is4k": false]
        if item.isTv { body["seasons"] = seasons }
        if let folder {
            body["serverId"] = folder.serverId
            body["rootFolder"] = folder.path
            if let p = folder.profileId { body["profileId"] = p }
        }
        do {
            try await call("POST", "/request", body: try JSONSerialization.data(withJSONObject: body))
        } catch let e as ApiError where e.message.contains("403") || e.message.lowercased().contains("permission") {
            throw ApiError(message: "Ton compte n'a pas le droit de faire des demandes (Seerr › Utilisateurs › Permissions).")
        }
    }

    /// The YouTube trailer: the French one, else the English one.
    func trailerKey(_ item: Item, french: Details) async -> String? {
        if let k = french.trailer?.key { return k }
        let path = (item.isTv ? "/tv/" : "/movie/") + String(item.tmdbId)
        guard let data = try? await call("GET", path, [("language", "en")]),
              let d = try? JSONDecoder().decode(Details.self, from: data) else { return nil }
        return d.trailer?.key
    }

    /// Everything Radarr / Sonarr are downloading, with its film or series.
    func downloads() async throws -> [DownloadEntry] {
        struct Rows: Decodable { let results: [MediaRow] }
        let data = try await call("GET", "/media", [("filter", "processing"), ("take", "50"), ("sort", "mediaAdded")])
        let rows = try JSONDecoder().decode(Rows.self, from: data).results
        return try await withThrowingTaskGroup(of: (Int, Item, [Download])?.self) { group in
            for (i, row) in rows.enumerated() {
                group.addTask {
                    let base = Item(tmdbId: row.tmdbId, mediaType: row.mediaType, title: nil, posterPath: nil,
                                    backdropPath: nil, mediaInfo: nil)
                    guard let d = try? await self.details(base) else { return nil }
                    let item = Item(tmdbId: row.tmdbId, mediaType: row.mediaType, title: d.displayTitle,
                                    posterPath: d.posterPath, backdropPath: d.backdropPath, mediaInfo: d.mediaInfo)
                    let list = d.downloads.isEmpty ? (row.downloadStatus ?? []) : d.downloads
                    return (i, item, list)
                }
            }
            var out: [(Int, Item, [Download])] = []
            for try await r in group { if let r { out.append(r) } }
            return out.sorted { a, b in
                // downloading first, then the ones only asked
                (a.2.isEmpty ? 1 : 0, a.0) < (b.2.isEmpty ? 1 : 0, b.0)
            }.map { DownloadEntry(item: $0.1, downloads: $0.2) }
        }
    }

    // ---- pictures (TMDB) ----

    func poster(_ path: String?, width: Int = 342) -> URL? {
        guard let path, !path.isEmpty else { return nil }
        return URL(string: "https://image.tmdb.org/t/p/w\(width)" + path)
    }

    func backdrop(_ path: String?) -> URL? {
        guard let path, !path.isEmpty else { return nil }
        return URL(string: "https://image.tmdb.org/t/p/w1280" + path)
    }
}
