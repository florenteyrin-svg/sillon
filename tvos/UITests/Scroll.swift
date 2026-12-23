import XCTest
final class Scroll: XCTestCase {
    func testClips() throws {
        let app = XCUIApplication(), env = ProcessInfo.processInfo.environment, r = XCUIRemote.shared
        func snap(_ n: String) { let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot()); a.name = n; a.lifetime = .keepAlways; add(a) }
        func open() { app.launchArguments = ["-server", "http://localhost:4799", "-user", "test", "-apiKey", env["KEY"] ?? "", "-shot", "clips", "-theme", "classic"]; app.launch(); sleep(8) }
        open(); r.press(.down); sleep(2); snap("a-page")
        print("MESURE boutons", app.buttons.allElementsBoundByIndex.prefix(8).map { $0.label + ($0.hasFocus ? "*" : "") })
        r.press(.select); sleep(5); snap("b-lire-1"); sleep(11); snap("c-lire-suivant")
        r.press(.select); sleep(2); snap("d-commandes")
        print("MESURE commandes", app.buttons.allElementsBoundByIndex.map(\.label))
        open(); r.press(.down); sleep(1); r.press(.right); sleep(1); r.press(.select); sleep(5); snap("e-aleatoire")
    }
}
