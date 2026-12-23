import ImageIO
import SwiftUI
import UIKit

/// The covers and thumbnails: decoded away from the screen at the size they are shown, and kept, so that long pages
/// scroll without a stutter. (AsyncImage decodes the whole file while scrolling and forgets it once off screen.)
@MainActor
final class Pictures {
    static let shared = Pictures()

    private let memory: NSCache<NSString, UIImage> = {
        let c = NSCache<NSString, UIImage>()
        c.totalCostLimit = 150 << 20
        return c
    }()

    private let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.urlCache = URLCache(memoryCapacity: 8 << 20, diskCapacity: 400 << 20, diskPath: "pictures")
        c.timeoutIntervalForRequest = 60
        return URLSession(configuration: c)
    }()

    private func key(_ url: URL, _ pixels: Int) -> NSString { "\(pixels) \(url.absoluteString)" as NSString }

    func ready(_ url: URL?, pixels: Int) -> UIImage? {
        url.flatMap { memory.object(forKey: key($0, pixels)) }
    }

    func load(_ url: URL, pixels: Int) async -> UIImage? {
        if let image = ready(url, pixels: pixels) { return image }
        guard let (data, res) = try? await session.data(from: url), (res as? HTTPURLResponse)?.statusCode ?? 200 == 200,
              !Task.isCancelled, let image = await Pictures.decode(data, pixels: pixels) else { return nil }
        memory.setObject(image, forKey: key(url, pixels), cost: (image.cgImage?.bytesPerRow ?? 0) * (image.cgImage?.height ?? 0))
        return image
    }

    private nonisolated static func decode(_ data: Data, pixels: Int) async -> UIImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true,
                  kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceShouldCacheImmediately: true,
                  kCGImageSourceThumbnailMaxPixelSize: pixels,
              ] as CFDictionary) else { return nil }
        return UIImage(cgImage: image)
    }
}

/// A picture of the server filling its frame. `size` is the longest side it is shown at, in points.
struct Picture<Placeholder: View>: View {
    let url: URL?
    let size: CGFloat
    @ViewBuilder let placeholder: Placeholder
    @Environment(\.displayScale) private var scale
    @State private var loaded: (url: URL, image: UIImage)?

    private var pixels: Int { Int(size * scale) }

    var body: some View {
        ZStack {
            if let image = loaded?.url == url ? loaded?.image : Pictures.shared.ready(url, pixels: pixels) {
                Image(uiImage: image).resizable().aspectRatio(contentMode: .fill)
            } else {
                placeholder
            }
        }
        .task(id: url) {
            guard let url, loaded?.url != url else { return }
            // a second try: the server may be busy making the thumbnail, or the network blinked
            for wait in [0, 3] {
                if wait > 0 { try? await Task.sleep(for: .seconds(wait)) }
                if Task.isCancelled { return }
                if let image = await Pictures.shared.load(url, pixels: pixels) {
                    loaded = (url, image)
                    return
                }
            }
        }
    }
}
