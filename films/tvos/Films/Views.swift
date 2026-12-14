import SwiftUI
import UIKit

// MARK: - pieces

struct Poster: View {
    let url: URL?
    var width: CGFloat = Theme.posterW
    var height: CGFloat = Theme.posterH

    var body: some View {
        AsyncImage(url: url, transaction: Transaction(animation: .easeOut(duration: 0.2))) { phase in
            if case .success(let img) = phase {
                img.resizable().aspectRatio(contentMode: .fill)
            } else {
                ZStack {
                    Color.white.opacity(0.08)
                    Image(systemName: "film").font(.system(size: width / 4)).foregroundStyle(.secondary)
                }
            }
        }
        .frame(width: width, height: height)
        .clipped()
    }
}

struct StatusBadge: View {
    let status: Int?
    var body: some View {
        if let label = Status.label(status) {
            Text(label)
                .font(.caption2.bold())
                .padding(.horizontal, 12).padding(.vertical, 5)
                .foregroundStyle(status == 5 ? .black : .white)
                .background(status == 5 || status == 4 ? Theme.green : Theme.orange, in: Capsule())
        }
    }
}

struct PosterTile: View {
    @EnvironmentObject var api: Api
    let item: Item

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            NavigationLink(value: item) {
                Poster(url: api.poster(item.posterPath))
                    .overlay(alignment: .topTrailing) {
                        StatusBadge(status: item.mediaInfo?.status).padding(10)
                    }
            }
            .buttonStyle(.card)
            Text(item.displayTitle).font(.caption).lineLimit(1)
            Text([item.year, item.isTv ? "Série" : nil].compactMap { $0 }.joined(separator: " · "))
                .font(.caption2).foregroundStyle(.secondary)
        }
        .frame(width: Theme.posterW)
    }
}

/// A titled row scrolling sideways.
struct Shelf: View {
    let title: String
    let items: [Item]

    var body: some View {
        if !items.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text(title).font(.title3.bold()).padding(.horizontal, 60)
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 40) {
                        ForEach(items) { PosterTile(item: $0) }
                    }
                    .padding(.horizontal, 60)
                    .padding(.vertical, 30)
                }
            }
        }
    }
}

struct PosterGrid: View {
    let items: [Item]
    var onLast: (() -> Void)? = nil

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: Theme.posterW), spacing: 40)], alignment: .leading, spacing: 50) {
            ForEach(items) { item in
                PosterTile(item: item).onAppear { if item.id == items.last?.id { onLast?() } }
            }
        }
        .padding(.horizontal, 60)
        .padding(.vertical, 30)
    }
}

/// Loading / error / content.
struct Loader<T, Content: View>: View {
    let load: () async throws -> T
    @ViewBuilder let content: (T) -> Content
    @State private var value: T?
    @State private var error: String?

    var body: some View {
        Group {
            if let value {
                content(value)
            } else if let error {
                VStack(spacing: 30) {
                    Text(error).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    Button("Réessayer") { Task { await run() } }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .task { if value == nil { await run() } }
    }

    private func run() async {
        error = nil
        do { value = try await load() } catch is CancellationError {
        } catch {
            self.error = error.localizedDescription
        }
    }
}

// MARK: - sign-in

struct LoginView: View {
    @EnvironmentObject var api: Api
    @State private var server = UserDefaults.standard.string(forKey: "server") ?? Api.defaultServer
    @State private var user = UserDefaults.standard.string(forKey: "user") ?? ""
    @State private var password = ""
    @State private var local = UserDefaults.standard.bool(forKey: "local")
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        VStack(spacing: 36) {
            Image(systemName: "film.stack").font(.system(size: 110)).foregroundStyle(Theme.accent)
            Text("Films").font(.largeTitle.bold())
            Picker("Compte", selection: $local) {
                Text("Compte Jellyfin").tag(false)
                Text("Compte Seerr (e-mail)").tag(true)
            }
            .pickerStyle(.segmented)
            .frame(width: 900)
            VStack(spacing: 22) {
                TextField("Adresse du serveur", text: $server)
                    .textContentType(.URL).autocorrectionDisabled()
                TextField(local ? "E-mail" : "Utilisateur Jellyfin", text: $user)
                    .textContentType(.username).autocorrectionDisabled()
                SecureField("Mot de passe", text: $password).textContentType(.password)
            }
            .frame(width: 900)
            if let error { Text(error).foregroundStyle(Theme.orange).multilineTextAlignment(.center).frame(width: 900) }
            Button {
                Task { await signIn() }
            } label: {
                if busy { ProgressView() } else { Text("Se connecter").frame(width: 400) }
            }
            .disabled(busy || server.isEmpty || user.isEmpty || password.isEmpty)
            Text("Tu ne te connectes qu'une fois : l'Apple TV garde ton compte.")
                .font(.caption).foregroundStyle(.secondary)
        }
        .padding(80)
    }

    private func signIn() async {
        busy = true
        error = nil
        do {
            try await api.signIn(server: server, user: user, password: password, local: local)
        } catch {
            self.error = error.localizedDescription
        }
        busy = false
    }
}

// MARK: - lists

struct HomeView: View {
    @EnvironmentObject var api: Api

    struct Rows {
        var trending: [Item] = []
        var movies: [Item] = []
        var upcoming: [Item] = []
        var tv: [Item] = []
    }

    var body: some View {
        Loader(load: load) { rows in
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    Shelf(title: "Tendances", items: rows.trending)
                    Shelf(title: "Films populaires", items: rows.movies)
                    Shelf(title: "Bientôt au cinéma", items: rows.upcoming)
                    Shelf(title: "Séries populaires", items: rows.tv)
                }
                .padding(.vertical, 20)
            }
        }
    }

    private func load() async throws -> Rows {
        async let t = api.trending()
        async let m = api.popularMovies()
        async let u = api.upcomingMovies()
        async let s = api.popularTv()
        return Rows(trending: try await t.results, movies: try await m.results,
                    upcoming: try await u.results, tv: try await s.results)
    }
}

struct BrowseView: View {
    enum Kind { case movies, upcoming, tv }
    let kind: Kind
    @EnvironmentObject var api: Api
    @State private var items: [Item] = []
    @State private var page = 0
    @State private var total = 1
    @State private var loading = false
    @State private var error: String?

    var body: some View {
        ScrollView {
            if let error, items.isEmpty {
                VStack(spacing: 30) {
                    Text(error).foregroundStyle(.secondary)
                    Button("Réessayer") { Task { await more() } }
                }
                .padding(.top, 200)
            }
            PosterGrid(items: items) { Task { await more() } }
            if loading { ProgressView().padding() }
        }
        .task { if items.isEmpty { await more() } }
    }

    private func more() async {
        guard !loading, page < total else { return }
        loading = true
        error = nil
        do {
            let p: Page<Item>
            switch kind {
            case .movies: p = try await api.popularMovies(page: page + 1)
            case .upcoming: p = try await api.upcomingMovies(page: page + 1)
            case .tv: p = try await api.popularTv(page: page + 1)
            }
            let known = Set(items.map(\.id))
            items += p.results.filter { !known.contains($0.id) }
            page = p.page ?? page + 1
            total = p.totalPages ?? page
        } catch is CancellationError {
        } catch {
            self.error = error.localizedDescription
        }
        loading = false
    }
}

struct SearchView: View {
    @EnvironmentObject var api: Api
    @State private var query = ""
    @State private var items: [Item] = []
    @State private var searched = false

    var body: some View {
        ScrollView {
            if searched && items.isEmpty {
                Text("Aucun résultat").foregroundStyle(.secondary).padding(.top, 100)
            }
            PosterGrid(items: items)
        }
        .searchable(text: $query, prompt: "Titre d'un film ou d'une série")
        .task(id: query) {
            let q = query.trimmingCharacters(in: .whitespaces)
            guard q.count >= 2 else { items = []; searched = false; return }
            try? await Task.sleep(nanoseconds: 400_000_000)
            if Task.isCancelled { return }
            if let p = try? await api.search(q) {
                items = p.results
                searched = true
            }
        }
    }
}

// MARK: - film / series page

struct DetailView: View {
    @EnvironmentObject var api: Api
    let item: Item
    @State private var reload = 0
    @State private var sent: String?

    var body: some View {
        Loader(load: { try await api.details(item) }) { d in
            DetailContent(item: item, d: d) { text in
                sent = text
                reload += 1
            }
        }
        .id(reload)
        .alert("Films", isPresented: Binding(get: { sent != nil }, set: { if !$0 { sent = nil } })) {
            Button("OK") { sent = nil }
        } message: {
            Text(sent ?? "")
        }
    }
}

struct DetailContent: View {
    @EnvironmentObject var api: Api
    let item: Item
    let d: Details
    let done: (String) -> Void
    @State private var chosen: Set<Int> = []
    @State private var busy = false
    @State private var message: String?
    @State private var trailer: String?
    @State private var choices: [FolderChoice] = []
    @State private var pending: [Int]?

    private var status: Int? { d.mediaInfo?.status }

    var body: some View {
        ZStack {
            AsyncImage(url: api.backdrop(d.backdropPath)) { phase in
                if case .success(let img) = phase { img.resizable().aspectRatio(contentMode: .fill) } else { Color.black }
            }
            .ignoresSafeArea()
            .overlay(LinearGradient(colors: [.black.opacity(0.55), .black.opacity(0.95)], startPoint: .top, endPoint: .bottom))
            .ignoresSafeArea()

            ScrollView {
                VStack(alignment: .leading, spacing: 40) {
                    HStack(alignment: .top, spacing: 60) {
                        Poster(url: api.poster(d.posterPath, width: 500), width: 360, height: 540)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        VStack(alignment: .leading, spacing: 18) {
                            Text(d.displayTitle).font(.title2.bold()).lineLimit(2)
                            if let t = d.tagline, !t.isEmpty { Text(t).font(.callout).italic().foregroundStyle(.secondary) }
                            HStack(spacing: 18) {
                                Text(infoLine).font(.callout).foregroundStyle(.secondary)
                                StatusBadge(status: status)
                            }
                            if let o = d.overview, !o.isEmpty {
                                Text(o).font(.callout).lineLimit(8)
                            }
                            HStack(spacing: 30) {
                                actions
                                if let key = trailer { TrailerButton(key: key) }
                            }
                            .padding(.top, 16)
                            LiveProgress(item: item, first: d.downloads)
                        }
                        Spacer(minLength: 0)
                    }
                    .focusSection()
                    if item.isTv { seasons }
                }
                .padding(60)
            }
        }
        .alert("Films", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK") { message = nil }
        } message: {
            Text(message ?? "")
        }
        .task { trailer = await api.trailerKey(item, french: d) }
        .confirmationDialog(item.isTv ? "Où ranger cette série ?" : "Où ranger ce film ?",
                            isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } }),
                            titleVisibility: .visible) {
            ForEach(choices) { c in
                Button(c.label + (c.id == recommended?.id ? "  (conseillé)" : "")) {
                    let seasons = pending ?? []
                    pending = nil
                    Task { await send(seasons, c) }
                }
            }
            Button("Annuler", role: .cancel) { pending = nil }
        }
    }

    private var infoLine: String {
        var parts: [String] = []
        if let y = d.year { parts.append(y) }
        if let r = d.runtime, r > 0 { parts.append(r >= 60 ? "\(r / 60) h \(String(format: "%02d", r % 60))" : "\(r) min") }
        if item.isTv { let n = d.realSeasons.count; parts.append("\(n) saison\(n > 1 ? "s" : "")") }
        if let g = d.genres?.prefix(3).map(\.name), !g.isEmpty { parts.append(g.joined(separator: ", ")) }
        if let v = d.voteAverage, v > 0 { parts.append(String(format: "★ %.1f", v)) }
        return parts.joined(separator: " · ")
    }

    @ViewBuilder private var actions: some View {
        if item.isTv {
            let missing = d.realSeasons.map(\.seasonNumber).filter { (d.seasonStatus($0) ?? 1) <= 1 }
            HStack(spacing: 30) {
                Button { Task { await ask(Array(chosen).sorted()) } } label: {
                    Label(chosen.isEmpty ? "Choisis des saisons" : "Demander \(chosen.count) saison\(chosen.count > 1 ? "s" : "")",
                          systemImage: "arrow.down.circle.fill")
                }
                .disabled(chosen.isEmpty || busy)
                if !missing.isEmpty {
                    Button { Task { await ask(missing) } } label: {
                        Label("Toutes les saisons", systemImage: "square.stack.3d.down.right.fill")
                    }
                    .disabled(busy)
                }
            }
        } else if status == 5 {
            Label("Déjà dans Jellyfin", systemImage: "checkmark.circle.fill").foregroundStyle(Theme.green)
        } else if status == 2 || status == 3 || status == 4 {
            Label("Déjà demandé : il arrive bientôt", systemImage: "clock.fill").foregroundStyle(Theme.orange)
        } else {
            Button { Task { await ask([]) } } label: {
                if busy { ProgressView() } else { Label("Demander", systemImage: "arrow.down.circle.fill") }
            }
            .disabled(busy)
        }
    }

    private var seasons: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text("Saisons").font(.title3.bold())
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 380), spacing: 30)], alignment: .leading, spacing: 30) {
                ForEach(d.realSeasons) { s in
                    let st = d.seasonStatus(s.seasonNumber)
                    let taken = (st ?? 1) > 1
                    Button {
                        if chosen.contains(s.seasonNumber) { chosen.remove(s.seasonNumber) } else { chosen.insert(s.seasonNumber) }
                    } label: {
                        HStack(spacing: 16) {
                            Image(systemName: taken ? "checkmark.circle.fill"
                                  : chosen.contains(s.seasonNumber) ? "checkmark.square.fill" : "square")
                            VStack(alignment: .leading, spacing: 4) {
                                Text(s.name ?? "Saison \(s.seasonNumber)").lineLimit(1)
                                Text(Status.label(st) ?? "\(s.episodeCount ?? 0) épisodes")
                                    .font(.caption).foregroundStyle(.secondary)
                            }
                            Spacer(minLength: 0)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .disabled(taken)
                }
            }
        }
        .focusSection()
    }

    private var isAnimation: Bool { (d.genres ?? []).contains { $0.name.lowercased().hasPrefix("anim") } }

    /// The Animation folder for a cartoon, the other one otherwise.
    private var recommended: FolderChoice? {
        choices.first { $0.isAnimation == isAnimation }
    }

    /// Several folders (Films / Animation...): ask where it goes, the advised one first.
    private func ask(_ seasons: [Int]) async {
        busy = true
        let list = await api.folders(tv: item.isTv)
        busy = false
        if list.count <= 1 {
            await send(seasons, list.first)
            return
        }
        choices = list.sorted { a, b in (a.isAnimation == isAnimation ? 0 : 1) < (b.isAnimation == isAnimation ? 0 : 1) }
        pending = seasons
    }

    private func send(_ seasons: [Int], _ folder: FolderChoice?) async {
        busy = true
        do {
            try await api.request(item, seasons: seasons, folder: folder)
            busy = false
            let place = folder.map { " dans « \($0.label) »" } ?? ""
            done(item.isTv ? "Demande envoyée ! Les épisodes vont être téléchargés\(place)."
                           : "Demande envoyée ! Le film va être téléchargé\(place).")
        } catch {
            message = error.localizedDescription
            busy = false
        }
    }
}

// MARK: - trailer

/// Opens the trailer in the YouTube app.
struct TrailerButton: View {
    let key: String
    @State private var missing = false

    var body: some View {
        Button { open(0) } label: { Label("Bande-annonce", systemImage: "play.rectangle.fill") }
            .alert("YouTube", isPresented: $missing) {
                Button("OK") {}
            } message: {
                Text("Installe l'appli YouTube sur l'Apple TV pour voir les bandes-annonces.")
            }
    }

    private var urls: [URL] {
        ["youtube://watch/\(key)", "youtube://www.youtube.com/watch?v=\(key)", "https://www.youtube.com/watch?v=\(key)"]
            .compactMap(URL.init(string:))
    }

    private func open(_ i: Int) {
        guard i < urls.count else { missing = true; return }
        UIApplication.shared.open(urls[i], options: [:]) { ok in
            if !ok { open(i + 1) }
        }
    }
}

// MARK: - downloads

struct ProgressRow: View {
    let download: Download
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let e = download.episodeLabel { Text(e).font(.caption.bold()) }
            ProgressView(value: download.fraction).tint(Theme.accent)
            HStack {
                Text("\(Int(download.fraction * 100)) %").font(.caption.bold()).monospacedDigit()
                Text(download.detail).font(.caption).foregroundStyle(.secondary)
            }
        }
    }
}

/// The download bars of a film page, refreshed every 15 seconds.
struct LiveProgress: View {
    @EnvironmentObject var api: Api
    let item: Item
    let first: [Download]
    @State private var list: [Download]?

    var body: some View {
        let shown = list ?? first
        VStack(alignment: .leading, spacing: 18) {
            if !shown.isEmpty {
                Label("Téléchargement en cours", systemImage: "arrow.down.circle").font(.callout.bold())
                ForEach(shown.prefix(4)) { ProgressRow(download: $0) }
                if shown.count > 4 { Text("+ \(shown.count - 4) autres épisodes").font(.caption).foregroundStyle(.secondary) }
            }
        }
        .frame(maxWidth: 900, alignment: .leading)
        .padding(.top, shown.isEmpty ? 0 : 20)
        .task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 15_000_000_000)
                if Task.isCancelled { return }
                if let d = try? await api.details(item) { list = d.downloads }
            }
        }
    }
}

/// Everything being downloaded, refreshed every 15 seconds.
struct DownloadsView: View {
    @EnvironmentObject var api: Api
    @State private var rows: [DownloadEntry] = []
    @State private var loaded = false
    @State private var error: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 40) {
                Text("Téléchargements").font(.title2.bold())
                if let error, rows.isEmpty {
                    Text(error).foregroundStyle(.secondary)
                } else if !loaded {
                    ProgressView()
                } else if rows.isEmpty {
                    Text("Rien en cours. Les films et séries demandés apparaissent ici pendant leur téléchargement.")
                        .foregroundStyle(.secondary)
                }
                ForEach(rows) { row in
                    NavigationLink(value: row.item) {
                        HStack(alignment: .top, spacing: 36) {
                            Poster(url: api.poster(row.item.posterPath), width: 140, height: 210)
                                .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                            VStack(alignment: .leading, spacing: 14) {
                                Text(row.item.displayTitle).font(.headline).lineLimit(1)
                                if row.downloads.isEmpty {
                                    Text("Demandé : en attente de Radarr / Sonarr").font(.caption).foregroundStyle(.secondary)
                                } else {
                                    ForEach(row.downloads.prefix(3)) { ProgressRow(download: $0) }
                                    if row.downloads.count > 3 {
                                        Text("+ \(row.downloads.count - 3) autres").font(.caption).foregroundStyle(.secondary)
                                    }
                                }
                            }
                            Spacer(minLength: 0)
                        }
                        .padding(24)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .buttonStyle(.card)
                }
            }
            .padding(60)
        }
        .task {
            while !Task.isCancelled {
                do {
                    rows = try await api.downloads()
                    error = nil
                } catch is CancellationError {
                    return
                } catch {
                    self.error = error.localizedDescription
                }
                loaded = true
                try? await Task.sleep(nanoseconds: 15_000_000_000)
            }
        }
    }
}

// MARK: - settings

struct SettingsView: View {
    @EnvironmentObject var api: Api

    var body: some View {
        VStack(spacing: 30) {
            Image(systemName: "film.stack").font(.system(size: 90)).foregroundStyle(Theme.accent)
            Text("Serveur : \(api.server)").font(.callout)
            Text("Compte : \(api.user)").font(.callout).foregroundStyle(.secondary)
            Button(role: .destructive) { api.signOut() } label: { Text("Se déconnecter").frame(width: 400) }
                .padding(.top, 30)
            Text("Films " + (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""))
                .font(.caption).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
