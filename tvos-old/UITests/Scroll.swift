import XCTest
final class Scroll: XCTestCase {
    func testClips() throws {
        let app = XCUIApplication(), env = ProcessInfo.processInfo.environment
        app.launchArguments = ["-server", "http://localhost:4800", "-user", "test", "-apiKey", env["KEY"] ?? "", "-shot", "clips", "-theme", "classic"]
        let t0 = Date(); app.launch(); sleep(12)
        print("MESURE ouverture \(Date().timeIntervalSince(t0))")
        let focused = { () -> String in app.descendants(matching: .any).matching(NSPredicate(format: "hasFocus == true")).allElementsBoundByIndex.map(\.label).joined(separator: "|") }
        let r = XCUIRemote.shared
        for (name, key, n) in [("bas", XCUIRemote.Button.down, 40), ("droite", .right, 1), ("haut", .up, 15)] {
            let t = Date(); for _ in 0..<n { r.press(key) }
            print("MESURE \(name) x\(n) \(Date().timeIntervalSince(t)) s")
            sleep(3); print("MESURE focus apres \(name): \(focused())")
        }
        sleep(3)
    }
}
