import SwiftUI

@main
struct TranslatorApp: App {
    /// Unit tests run hosted in the app. There the real UI is skipped, so its launch-time audio
    /// session and voice setup can't block the main thread before the test runner connects.
    private let isHostingTests = ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil

    var body: some Scene {
        WindowGroup {
            if !isHostingTests { RootView() }
        }
    }
}

private struct RootView: View {
    @State private var model = TranslatorModel()
    /// In-app UI language override ("en"/"es"; "" = system). Rebuilds the views so every string is looked up again.
    @AppStorage(UILanguage.key) private var uiLanguage = ""

    var body: some View {
        ContentView()
            .environment(model)
            .environment(\.locale, uiLanguage.isEmpty ? .current : Locale(identifier: uiLanguage))
            .id(uiLanguage)
    }
}
