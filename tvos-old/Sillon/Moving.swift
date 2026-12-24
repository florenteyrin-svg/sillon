import SwiftUI
import UIKit

/// A drawing that moves by itself: the movement is given once to Core Animation, which plays it on the graphics
/// chip. It stays smooth whatever the app is doing (loading the next song, drawing the list…).
struct Moving: UIViewRepresentable {
    enum Motion: Equatable {
        /// Turns without end; a negative speed turns the other way. In degrees a second.
        case turn(Double)
        /// Goes to this angle and stays there (the tonearm).
        case swing(Double)
        /// Dances like the needle of a level meter; 0 or 1 for the left or the right one.
        case dance(Int)
    }

    let image: UIImage?
    let size: CGSize
    let motion: Motion
    let playing: Bool
    /// The point it turns around, from 0 to 1.
    var pivot = CGPoint(x: 0.5, y: 0.5)

    func makeUIView(context: Context) -> Stage { Stage(size: size, pivot: pivot) }

    func updateUIView(_ v: Stage, context: Context) {
        v.show(image)
        v.move(motion, playing: playing)
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: Stage, context: Context) -> CGSize? { size }

    final class Stage: UIView {
        private let picture = CALayer()
        private var shown: UIImage?
        private var motion: Motion?
        private var playing = false

        init(size: CGSize, pivot: CGPoint) {
            super.init(frame: CGRect(origin: .zero, size: size))
            isUserInteractionEnabled = false
            picture.anchorPoint = pivot
            picture.bounds = CGRect(origin: .zero, size: size)
            picture.position = CGPoint(x: size.width * pivot.x, y: size.height * pivot.y)
            layer.addSublayer(picture)
        }

        required init?(coder: NSCoder) { fatalError() }

        func show(_ image: UIImage?) {
            guard shown !== image else { return }
            shown = image
            quietly { picture.contents = image?.cgImage }
        }

        func move(_ m: Motion, playing on: Bool) {
            guard m != motion || on != playing else { return }
            let first = motion == nil
            motion = m
            playing = on
            switch m {
            case .turn(let speed): turn(speed)
            case .swing(let angle): swing(to: angle, animated: !first)
            case .dance(let side): dance(side)
            }
        }

        private func turn(_ speed: Double) {
            if picture.animation(forKey: "turn") == nil {
                let a = CABasicAnimation(keyPath: "transform.rotation.z")
                a.fromValue = 0
                a.toValue = speed < 0 ? -2 * Double.pi : 2 * Double.pi
                a.duration = 360 / abs(speed)
                a.repeatCount = .infinity
                a.isRemovedOnCompletion = false // it must survive a visit to the home screen
                picture.speed = 0
                picture.timeOffset = 0
                picture.add(a, forKey: "turn")
            }
            if playing, picture.speed == 0 { // goes on from where it stopped
                let stopped = picture.timeOffset
                picture.speed = 1
                picture.timeOffset = 0
                picture.beginTime = 0
                picture.beginTime = picture.convertTime(CACurrentMediaTime(), from: nil) - stopped
            } else if !playing, picture.speed != 0 {
                let now = picture.convertTime(CACurrentMediaTime(), from: nil)
                picture.speed = 0
                picture.timeOffset = now
            }
        }

        private func swing(to degrees: Double, animated: Bool) {
            let t = CATransform3DMakeRotation(degrees * .pi / 180, 0, 0, 1)
            guard animated else { return quietly { picture.transform = t } }
            CATransaction.begin()
            CATransaction.setAnimationDuration(0.9)
            CATransaction.setAnimationTimingFunction(CAMediaTimingFunction(name: .easeOut))
            picture.transform = t
            CATransaction.commit()
        }

        private func dance(_ side: Int) {
            clipsToBounds = true
            let rest = -45 * Double.pi / 180
            let from = (picture.presentation()?.value(forKeyPath: "transform.rotation.z") as? Double) ?? rest
            picture.removeAnimation(forKey: "dance")
            quietly { picture.transform = CATransform3DMakeRotation(rest, 0, 0, 1) }
            if playing {
                // 9 seconds that end where they began: three waves with a whole number of turns
                let seed = side == 0 ? 0.4 : 2.2, n = 180
                let a = CAKeyframeAnimation(keyPath: "transform.rotation.z")
                a.values = (0...n).map { i -> Double in
                    let t = Double(i) / Double(n) * 2 * .pi
                    let level = 0.55 + 0.25 * sin(10 * t + seed) + 0.15 * sin(19 * t + seed * 2.3) + 0.08 * sin(3 * t + seed)
                    return (-45 + 90 * min(max(level, 0), 1)) * .pi / 180
                }
                a.duration = 9
                a.repeatCount = .infinity
                a.isRemovedOnCompletion = false
                picture.add(a, forKey: "dance")
            } else {
                let a = CABasicAnimation(keyPath: "transform.rotation.z")
                a.fromValue = from
                a.toValue = rest
                a.duration = 0.4
                a.timingFunction = CAMediaTimingFunction(name: .easeOut)
                picture.add(a, forKey: "dance")
            }
        }

        private func quietly(_ change: () -> Void) {
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            change()
            CATransaction.commit()
        }
    }
}
