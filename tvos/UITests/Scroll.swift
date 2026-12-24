import XCTest
final class Scroll: XCTestCase {
    func testClips() throws {
        let app = XCUIApplication(), env = ProcessInfo.processInfo.environment, r = XCUIRemote.shared
        func snap(_ n: String) { let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot()); a.name = n; a.lifetime = .keepAlways; add(a) }
        func pair(_ n: String) { snap(n + "-x"); usleep(350_000); snap(n + "-y") }
        app.launchArguments = ["-server", "http://localhost:4799", "-user", "test", "-apiKey", env["KEY"] ?? "", "-shot", "album", "-theme", "classic"]
        app.launch(); sleep(9); r.press(.down); sleep(1); snap("0-album"); r.press(.select); sleep(5); pair("1-lecture")
        r.press(.up); sleep(1); r.press(.up); sleep(1); r.press(.left); sleep(3); snap("2-autre-onglet"); r.press(.right); sleep(3); pair("3-retour-onglet")
        r.press(.playPause); sleep(2); pair("4-pause"); r.press(.playPause); sleep(2); pair("5-reprise")
        r.press(.home); sleep(4); app.activate(); sleep(4); pair("6-retour-accueil-tv")
        for q in ["hires", "lossy", "atmos"] {
            app.launchArguments = ["-server", "http://localhost:4799", "-user", "test", "-apiKey", env["KEY"] ?? "", "-shot", "play-x", "-theme", "classic", "-q", q]
            app.launch(); sleep(8)
            if !app.staticTexts["À suivre"].exists { r.press(.left); sleep(2); r.press(.right); sleep(3) }
            pair("7-" + q); print("MESURE debut", q); sleep(9); print("MESURE fin", q)
        }
    }
}
