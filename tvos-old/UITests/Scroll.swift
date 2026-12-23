import XCTest
final class Scroll: XCTestCase {
    func testClips() throws {
        let app = XCUIApplication(), env = ProcessInfo.processInfo.environment, r = XCUIRemote.shared
        func snap(_ n: String) { let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot()); a.name = n; a.lifetime = .keepAlways; add(a) }
        func open(_ shot: String, _ q: String) { app.launchArguments = ["-server", "http://localhost:4799", "-user", "test", "-apiKey", env["KEY"] ?? "", "-shot", shot, "-theme", "classic", "-q", q]; app.launch(); sleep(9) }
        open("clips", "cd"); r.press(.down); sleep(2); r.press(.select); sleep(14); snap("1-apres-casse")
        for (i, q) in ["atmos", "hires"].enumerated() {
            open("play-x", q)
            if !app.staticTexts["À suivre"].exists { r.press(.left); sleep(2); r.press(.right); sleep(3); print("MESURE onglet repris") }
            snap("\(i + 2)a-joue"); r.press(.playPause); sleep(3); snap("\(i + 2)b-pause"); sleep(2); snap("\(i + 2)c-pause"); r.press(.playPause); sleep(2); snap("\(i + 2)d-reprise")
        }
    }
}
