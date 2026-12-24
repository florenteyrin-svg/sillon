import SwiftUI
import UIKit

enum Motion: Equatable {
    /// Turns without end; a negative speed turns the other way. In degrees a second.
    case turn(Double)
    /// Goes to this angle and stays there (the tonearm).
    case swing(Double)
    /// Dances like the needle of a level meter; 0 or 1 for the left or the right one.
    case dance(Int)
}

/// A drawing that moves. It is drawn once; at each frame of the screen only its angle changes, and nothing of the
/// page around it is worked out again.
/// (Version 0.1.9 left the movement to Core Animation: it turned in the simulator, but not on a real Apple TV.)
struct Moving<Drawing: View>: UIViewRepresentable {
    let size: CGSize
    let motion: Motion
    let playing: Bool
    /// The point it turns around, from 0 to 1.
    var pivot = CGPoint(x: 0.5, y: 0.5)
    @ViewBuilder let drawing: Drawing

    func makeUIView(context: Context) -> Stage<Drawing> { Stage(drawing, size: size, pivot: pivot) }

    func updateUIView(_ v: Stage<Drawing>, context: Context) {
        v.host.rootView = drawing
        v.move(motion, playing: playing)
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: Stage<Drawing>, context: Context) -> CGSize? { size }

    static func dismantleUIView(_ v: Stage<Drawing>, coordinator: ()) { v.stop() }
}

final class Stage<Drawing: View>: UIView {
    let host: UIHostingController<Drawing>
    private var motion: Motion?
    private var playing = false
    private var link: CADisplayLink?
    private var last: CFTimeInterval = 0
    private var angle = 0.0 // degrees
    private var time = 0.0

    init(_ drawing: Drawing, size: CGSize, pivot: CGPoint) {
        host = UIHostingController(rootView: drawing)
        super.init(frame: CGRect(origin: .zero, size: size))
        isUserInteractionEnabled = false
        host.safeAreaRegions = []
        let v = host.view!
        v.backgroundColor = .clear
        v.layer.anchorPoint = pivot
        v.bounds = CGRect(origin: .zero, size: size)
        v.center = CGPoint(x: size.width * pivot.x, y: size.height * pivot.y)
        addSubview(v)
    }

    required init?(coder: NSCoder) { fatalError() }

    func move(_ m: Motion, playing on: Bool) {
        guard m != motion || on != playing else { return }
        let first = motion == nil
        motion = m
        playing = on
        switch m {
        case .turn: break
        case .swing(let to):
            angle = to
            if first { turn() } else { UIView.animate(withDuration: 0.9, delay: 0, options: .curveEaseOut) { self.turn() } }
        case .dance:
            clipsToBounds = true
            if !on {
                angle = -45
                if first { turn() } else { UIView.animate(withDuration: 0.4, delay: 0, options: .curveEaseOut) { self.turn() } }
            }
        }
        run()
    }

    func stop() {
        link?.invalidate()
        link = nil
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        run()
    }

    /// Follows the screen while there is something to move, and only then.
    private func run() {
        var moves = playing && window != nil
        if case .swing = motion { moves = false }
        if !moves { return stop() }
        guard link == nil else { return }
        last = 0
        let l = CADisplayLink(target: self, selector: #selector(step))
        l.add(to: .main, forMode: .common)
        link = l
    }

    @objc private func step(_ l: CADisplayLink) {
        let dt = last == 0 ? 0 : min(max(l.targetTimestamp - last, 0), 0.1)
        last = l.targetTimestamp
        time += dt
        switch motion {
        case .turn(let speed): angle = (angle + speed * dt).truncatingRemainder(dividingBy: 360)
        case .dance(let side):
            let seed = side == 0 ? 0.4 : 2.2
            let level = 0.55 + 0.25 * sin(time * 7.1 + seed) + 0.15 * sin(time * 13.3 + seed * 2.3) + 0.08 * sin(time * 2.1 + seed)
            angle = -45 + 90 * min(max(level, 0), 1)
        default: return
        }
        turn()
    }

    private func turn() { host.view.transform = CGAffineTransform(rotationAngle: angle * .pi / 180) }
}
