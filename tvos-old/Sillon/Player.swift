import AVFoundation
import Combine
import MediaPlayer
import UIKit

/// Where the song is. Apart from the player, because it changes twice a second: only what shows the time is drawn again.
@MainActor
final class Playhead: ObservableObject {
    @Published fileprivate(set) var position: Double = 0
    @Published fileprivate(set) var duration: Double = 0
}

/// The play queue. AVQueuePlayer always holds the current song and the next one, so songs follow each other
/// without a gap. Dolby Atmos files are passed as they are: the Apple TV sends Atmos to the amplifier.
@MainActor
final class Player: ObservableObject {
    static let shared = Player()

    @Published private(set) var queue: [Track] = []
    @Published private(set) var index = 0
    @Published private(set) var isPlaying = false
    let head = Playhead()
    private(set) var position: Double { get { head.position } set { head.position = newValue } }
    private(set) var duration: Double { get { head.duration } set { if head.duration != newValue { head.duration = newValue } } }
    @Published var message: String?

    var current: Track? { queue.indices.contains(index) ? queue[index] : nil }

    let player = AVQueuePlayer()
    private var itemIndex: [ObjectIdentifier: Int] = [:]
    private var itemWatch: [ObjectIdentifier: AnyCancellable] = [:]
    private var useFallback: Set<String> = []
    private var bag = Set<AnyCancellable>()
    private var timeObserver: Any?
    private var artworkFor: URL?
    private var artwork: MPMediaItemArtwork?

    private init() {
        let s = AVAudioSession.sharedInstance()
        try? s.setCategory(.playback, mode: .default, policy: .longFormAudio)
        try? s.setSupportsMultichannelContent(false)
        try? s.setActive(true)
        player.actionAtItemEnd = .advance

        player.publisher(for: \.currentItem)
            .receive(on: RunLoop.main)
            .sink { [weak self] item in self?.currentItemChanged(item) }
            .store(in: &bag)
        player.publisher(for: \.timeControlStatus)
            .receive(on: RunLoop.main)
            .sink { [weak self] st in
                self?.isPlaying = st != .paused
                self?.updateNowPlaying()
            }
            .store(in: &bag)
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main) { [weak self] t in
            MainActor.assumeIsolated { self?.tick(t) }
        }
        setUpRemote()
    }

    // ---- commands ----

    func play(_ tracks: [Track], from i: Int = 0) {
        guard !tracks.isEmpty else { return }
        queue = tracks
        start(at: max(0, min(i, tracks.count - 1)))
    }

    func playShuffled(_ tracks: [Track]) {
        play(tracks.shuffled())
    }

    /// Plays after the current song.
    func playNext(_ tracks: [Track]) {
        guard current != nil else { return play(tracks) }
        queue.insert(contentsOf: tracks, at: index + 1)
        reloadNext()
    }

    /// A clip is on screen: the remote's keys are for it, not for the music.
    private var clipOpen = false

    /// Pauses the music for a clip; says whether it was playing.
    func beginClip() -> Bool {
        let was = player.timeControlStatus != .paused
        clipOpen = true
        player.pause()
        return was
    }

    func endClip(resume: Bool) {
        clipOpen = false
        if resume { player.play() }
        updateNowPlaying()
    }

    func toggle() {
        guard current != nil, !clipOpen else { return }
        if player.timeControlStatus == .paused {
            if player.currentItem == nil { start(at: index) } else { player.play() }
        } else {
            player.pause()
        }
    }

    func next() {
        guard index + 1 < queue.count else { return }
        start(at: index + 1)
    }

    func previous() {
        if position > 3 || index == 0 {
            seek(to: 0)
        } else {
            start(at: index - 1)
        }
    }

    func jump(to i: Int) {
        guard queue.indices.contains(i) else { return }
        start(at: i)
    }

    func seek(to seconds: Double) {
        position = seconds
        player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600))
        updateNowPlaying()
    }

    func skip(by seconds: Double) {
        seek(to: max(0, min(position + seconds, max(duration - 1, 0))))
    }

    func stop() {
        player.removeAllItems()
        queue = []
        index = 0
        position = 0
        duration = 0
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
    }

    // ---- queue ----

    private func start(at i: Int) {
        clearItems()
        configureOutput(atmos: queue[i].atmos)
        index = i
        position = 0
        duration = queue[i].duration
        enqueue(i)
        enqueue(i + 1)
        player.play()
        updateNowPlaying()
    }

    /// The song after the current one changed: the preloaded item is replaced.
    private func reloadNext() {
        let items = player.items()
        for item in items.dropFirst() {
            forget(item)
            player.remove(item)
        }
        enqueue(index + 1)
    }

    private func clearItems() {
        for item in player.items() { forget(item) }
        player.removeAllItems()
    }

    private func forget(_ item: AVPlayerItem) {
        itemIndex[ObjectIdentifier(item)] = nil
        itemWatch[ObjectIdentifier(item)] = nil
    }

    private func enqueue(_ i: Int) {
        guard queue.indices.contains(i) else { return }
        let t = queue[i]
        let url = useFallback.contains(t.id) ? (t.fallback ?? t.url) : t.url
        let item = AVPlayerItem(url: url)
        // A stereo song stays stereo: no spatial rendering / upmix by the Apple TV
        item.allowedAudioSpatializationFormats = t.atmos ? .multichannel : []
        item.preferredForwardBufferDuration = 30
        let key = ObjectIdentifier(item)
        itemIndex[key] = i
        itemWatch[key] = item.publisher(for: \.status)
            .receive(on: RunLoop.main)
            .sink { [weak self, weak item] st in
                guard st == .failed, let self, let item else { return }
                self.failed(item, track: t)
            }
        player.insert(item, after: player.items().last)
    }

    /// The Apple TV could not read the file: once more converted by the server, else the next song.
    private func failed(_ item: AVPlayerItem, track t: Track) {
        guard let i = itemIndex[ObjectIdentifier(item)] else { return }
        let reason = item.error?.localizedDescription ?? "lecture impossible"
        if t.fallback != nil && !useFallback.contains(t.id) {
            useFallback.insert(t.id)
            if i == index { start(at: i) } else { reloadNext() }
            return
        }
        message = "« \(t.title) » : \(reason)"
        if i == index {
            if i + 1 < queue.count { start(at: i + 1) } else { clearItems() }
        } else {
            forget(item)
            player.remove(item)
        }
    }

    private func currentItemChanged(_ item: AVPlayerItem?) {
        guard let item else {
            // End of the queue
            if !queue.isEmpty && index == queue.count - 1 { position = 0 }
            updateNowPlaying()
            return
        }
        if let i = itemIndex[ObjectIdentifier(item)], i != index {
            index = i
            position = 0
            duration = queue[i].duration
        }
        // Forget the items already played
        for key in itemIndex.keys where itemIndex[key]! < index { itemIndex[key] = nil; itemWatch[key] = nil }
        if player.items().count < 2 { enqueue(index + 1) }
        if let t = current { configureOutput(atmos: t.atmos) }
        if let t = current, !t.songId.isEmpty {
            Task { await Api.shared.scrobble(t.songId) }
        }
        updateNowPlaying()
    }

    /// Atmos song: the Apple TV may send many channels (Dolby Atmos to the amplifier).
    /// Stereo song: it is asked to send 2 channels, so the amplifier sees stereo and not Atmos.
    @Published private(set) var outputChannels = AVAudioSession.sharedInstance().outputNumberOfChannels
    private var outputAtmos: Bool?

    private func configureOutput(atmos: Bool) {
        guard outputAtmos != atmos else { return }
        outputAtmos = atmos
        let s = AVAudioSession.sharedInstance()
        try? s.setSupportsMultichannelContent(atmos)
        let wanted = atmos ? s.maximumOutputNumberOfChannels : 2
        try? s.setPreferredOutputNumberOfChannels(wanted)
        outputChannels = s.outputNumberOfChannels
        Task {
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            self.outputChannels = AVAudioSession.sharedInstance().outputNumberOfChannels
        }
    }

    private func tick(_ t: CMTime) {
        let s = t.seconds
        if s.isFinite { position = s }
        if let d = player.currentItem?.duration.seconds, d.isFinite, d > 0 { duration = d }
    }

    // ---- Control Center / remote ----

    private func setUpRemote() {
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { if self?.clipOpen == false { self?.player.play() } }; return .success }
        c.pauseCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.player.pause() }; return .success }
        c.togglePlayPauseCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.toggle() }; return .success }
        c.nextTrackCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { if self?.clipOpen == false { self?.next() } }; return .success }
        c.previousTrackCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { if self?.clipOpen == false { self?.previous() } }; return .success }
        c.changePlaybackPositionCommand.addTarget { [weak self] e in
            guard let e = e as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            MainActor.assumeIsolated { self?.seek(to: e.positionTime) }
            return .success
        }
    }

    private func updateNowPlaying() {
        guard let t = current else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: t.title,
            MPMediaItemPropertyArtist: t.artist,
            MPMediaItemPropertyAlbumTitle: t.album,
            MPMediaItemPropertyPlaybackDuration: duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: position,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0,
        ]
        if let artwork, artworkFor == t.cover { info[MPMediaItemPropertyArtwork] = artwork }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        if artworkFor != t.cover, let url = t.cover {
            artworkFor = url
            artwork = nil
            Task {
                guard let (data, _) = try? await URLSession.shared.data(from: url), let img = UIImage(data: data) else { return }
                self.artwork = MPMediaItemArtwork(boundsSize: img.size) { _ in img }
                self.updateNowPlaying()
            }
        }
    }
}
