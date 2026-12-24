import CoreImage
import ImageIO
import SwiftUI
import UIKit

/// The covers and thumbnails: decoded away from the screen at the size they are shown, and kept, so that long pages
/// scroll without a stutter. (AsyncImage decodes the whole file while scrolling and forgets it once off screen.)
@MainActor
final class Pictures {
    static let shared = Pictures()

    /// round: cut in a circle, once and for all; blurred: the soft background of the player.
    enum Form: String { case whole, round, blurred }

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

    private func key(_ url: URL, _ pixels: Int, _ form: Form) -> NSString { "\(form.rawValue) \(pixels) \(url.absoluteString)" as NSString }

    func ready(_ url: URL?, pixels: Int, as form: Form = .whole) -> UIImage? {
        url.flatMap { memory.object(forKey: key($0, pixels, form)) }
    }

    func load(_ url: URL, pixels: Int, as form: Form = .whole) async -> UIImage? {
        if let image = ready(url, pixels: pixels, as: form) { return image }
        guard let (data, res) = try? await session.data(from: url), (res as? HTTPURLResponse)?.statusCode ?? 200 == 200,
              !Task.isCancelled, let image = await Pictures.decode(data, pixels: pixels, form) else { return nil }
        memory.setObject(image, forKey: key(url, pixels, form), cost: (image.cgImage?.bytesPerRow ?? 0) * (image.cgImage?.height ?? 0))
        return image
    }

    /// A second try: the server may be busy making the picture, or the network blinked.
    func insist(_ url: URL, pixels: Int, as form: Form = .whole) async -> UIImage? {
        for wait in [0, 3] {
            if wait > 0 { try? await Task.sleep(for: .seconds(wait)) }
            if Task.isCancelled { return nil }
            if let image = await load(url, pixels: pixels, as: form) { return image }
        }
        return nil
    }

    private nonisolated static func decode(_ data: Data, pixels: Int, _ form: Form) async -> UIImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true,
                  kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceShouldCacheImmediately: true,
                  kCGImageSourceThumbnailMaxPixelSize: pixels,
              ] as CFDictionary) else { return nil }
        switch form {
        case .whole: return UIImage(cgImage: image)
        case .round: return round(image) ?? UIImage(cgImage: image)
        case .blurred: return blurred(image)
        }
    }

    private nonisolated static func round(_ image: CGImage) -> UIImage? {
        let side = min(image.width, image.height), w = CGFloat(image.width), h = CGFloat(image.height), s = CGFloat(side)
        guard let c = CGContext(data: nil, width: side, height: side, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                                bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) else { return nil }
        c.addEllipse(in: CGRect(x: 0, y: 0, width: s, height: s))
        c.clip()
        c.draw(image, in: CGRect(x: (s - w) / 2, y: (s - h) / 2, width: w, height: h))
        return c.makeImage().map { UIImage(cgImage: $0) }
    }

    private nonisolated static let filters = CIContext()

    private nonisolated static func blurred(_ image: CGImage) -> UIImage? {
        let i = CIImage(cgImage: image)
        let soft = i.clampedToExtent().applyingGaussianBlur(sigma: Double(image.width) * 90 / 1920)
        return filters.createCGImage(soft, from: i.extent).map { UIImage(cgImage: $0) }
    }
}

/// The colours of the cover behind the player. The blur is made once, on a small picture: a live one over the whole
/// screen is worked out again at each frame while something moves in front of it.
struct SoftCover: View {
    let url: URL?
    @State private var image: UIImage?

    var body: some View {
        Color.black
            .overlay { if let image { Image(uiImage: image).resizable().interpolation(.high).aspectRatio(contentMode: .fill) } }
            .clipped()
            .overlay(Color.black.opacity(0.5))
            .task(id: url) {
                guard let url else { image = nil; return }
                let new = await Pictures.shared.insist(url, pixels: 240, as: .blurred)
                if !Task.isCancelled { image = new }
            }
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
            if let image = await Pictures.shared.insist(url, pixels: pixels) { loaded = (url, image) }
        }
    }
}
