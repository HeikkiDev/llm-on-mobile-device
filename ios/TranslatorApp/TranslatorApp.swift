import SwiftUI

@main
struct TranslatorApp: App {
    @State private var model = TranslatorModel()
    /// In-app UI language override ("en"/"es"; "" = system). Rebuilds the views so every string is looked up again.
    @AppStorage(UILanguage.key) private var uiLanguage = ""

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environment(model)
                .environment(\.locale, uiLanguage.isEmpty ? .current : Locale(identifier: uiLanguage))
                .id(uiLanguage)
        }
    }
}
