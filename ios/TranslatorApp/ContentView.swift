import SwiftUI
import UIKit

// UI text: Spanish is the source language; Localizable.xcstrings holds the English translation.
// Text("literal") is looked up automatically; text kept in a String uses String(localized:).
var aboutText: String { String(localized: "Funciona con Gemma 4 E2B de Google (licencia Apache-2.0), dentro de este móvil. El audio se procesa en el teléfono. Si falla la traducción, se conserva en memoria para reintentar hasta la siguiente traducción o hasta borrar la conversación.", bundle: .ui) }
private var installVoicesHint: String { String(localized: "Las voces se instalan en Ajustes › Accesibilidad › Contenido leído › Voces.", bundle: .ui) }

struct ContentView: View {
    @Environment(TranslatorModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL
    /// Non-nil = picker open; its languages are shown first as "Parecidos".
    @State private var picker: [Language]?

    var body: some View {
        @Bindable var model = model
        NavigationStack {
            Group {
                switch model.status {
                case .ready:
                    if model.coworker == nil {
                        ChooseLanguageView(onSearch: { picker = [] })
                    } else {
                        ConversationView(onChangeLanguage: { picker = $0 })
                    }
                case .loading:
                    ProgressView("Cargando el modelo…").frame(maxWidth: .infinity, maxHeight: .infinity)
                default:
                    DownloadView()
                }
            }
            .navigationTitle("Traductor Offline")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    // Shows the language it switches to.
                    Button { UserDefaults.standard.set(UILanguage.english ? "es" : "en", forKey: UILanguage.key) } label: {
                        Text("EN").fontWeight(.bold)
                    }
                    .disabled(!model.canChangeLanguage)
                    .accessibilityLabel("Cambiar la app a inglés")
                }
            }
        }
        .sheet(isPresented: Binding(get: { picker != nil }, set: { if !$0 { picker = nil } })) {
            LanguagePicker(related: picker ?? []) { language in
                model.setCoworker(language)
                picker = nil
            }
        }
        .sheet(isPresented: Binding(get: { model.detectSheet != nil }, set: { if !$0 { model.closeDetection() } })) {
            DetectionSheet(onSearch: {
                model.closeDetection()
                picker = []
            })
        }
        .alert("Falta permiso de micrófono", isPresented: $model.micDenied) {
            Button("Abrir ajustes") {
                if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
            }
            Button("Cerrar", role: .cancel) {}
        } message: {
            Text("Para traducir lo que se dice, la app necesita el micrófono. El audio nunca sale del teléfono.")
        }
        .overlay { if model.detectSheet == nil { MessageToast() } }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didReceiveMemoryWarningNotification)) { _ in
            model.releaseIfIdle()
        }
        .onChange(of: scenePhase, initial: true) { _, phase in
            switch phase {
            // Foreground-only download: pause (keeping resume data) so it survives the app being killed.
            case .background: model.enteredBackground()
            // Voices may have been installed in Settings, and the volume may have changed.
            case .active: model.refreshDevice()
            default: break
            }
        }
    }
}

// MARK: - Download

private struct DownloadView: View {
    @Environment(TranslatorModel.self) private var model

    /// What is already on disk does not need free space again.
    private var downloaded: Int64 {
        switch model.status {
        case .missing(let partialBytes): partialBytes
        case .downloading(let bytes): bytes
        case .verifying: Model.sizeBytes
        default: 0
        }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("Descarga el modelo de idiomas").font(.title2.bold())
                    .accessibilityAddTraits(.isHeader)
                Text(String(localized: "Para traducir sin internet, la app necesita descargar un modelo de idiomas una sola vez (\(formatGB(Model.sizeBytes))). Después funciona sin conexión.", bundle: .ui))
                Text(String(localized: "Mejor con wifi. Espacio libre necesario: unos \(formatGB(requiredFreeBytes(downloaded: downloaded))). Se descarga de Hugging Face.", bundle: .ui))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                if model.lowRam {
                    Text(lowRamWarning).foregroundStyle(.red)
                }
                actions
                AboutText()
            }
            .padding(24)
            .glassEffect(.regular, in: .rect(cornerRadius: 24))
            .padding()
        }
        .alert("¿Usar datos móviles?", isPresented: .constant(model.status == .needsCellularConsent)) {
            Button("Descargar igualmente") { model.acceptCellular() }
            Button("Esperar al wifi", role: .cancel) { model.waitForWifi() }
        } message: {
            Text(String(localized: "Son \(formatGB(Model.sizeBytes)) de descarga. ¿Usar datos móviles?", bundle: .ui))
        }
    }

    @ViewBuilder private var actions: some View {
        switch model.status {
        case .downloading(let bytes):
            ProgressView(value: Double(bytes), total: Double(Model.sizeBytes)) {
                Text(String(localized: "\(formatGB(bytes)) de \(formatGB(Model.sizeBytes))", bundle: .ui))
            }
            Text("Deja la app abierta hasta que termine la descarga.").font(.footnote)
            Button("Cancelar") { model.cancelDownload() }
                .buttonStyle(.glass)
                .frame(maxWidth: .infinity)
        case .verifying:
            ProgressView("Comprobando la descarga…").frame(maxWidth: .infinity)
        case .error(let message, let loadFailed):
            Text(message).foregroundStyle(.red)
            if loadFailed {
                primaryButton(String(localized: "Reintentar", bundle: .ui)) { model.retryLoad() }
                Button("Borrar y descargar de nuevo", role: .destructive) { model.deleteModelAndDownloadAgain() }
                    .buttonStyle(.glass)
                    .controlSize(.large)
            } else {
                primaryButton(String(localized: "Reintentar", bundle: .ui)) { model.download() }
            }
        case .missing(let partial):
            primaryButton(partial == 0 ? String(localized: "Descargar", bundle: .ui) : String(localized: "Continuar (\(formatGB(partial)) de \(formatGB(Model.sizeBytes)))", bundle: .ui)) {
                model.download()
            }
        default:
            EmptyView()
        }
    }

    private func primaryButton(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).frame(maxWidth: .infinity)
        }
        .buttonStyle(.glassProminent)
        .controlSize(.large)
    }
}

// MARK: - Choose language (first launch)

private struct ChooseLanguageView: View {
    @Environment(TranslatorModel.self) private var model
    let onSearch: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                Text("¿Qué idioma habla tu compañero?")
                    .font(.largeTitle.bold())
                    .accessibilityAddTraits(.isHeader)
                GlassEffectContainer {
                    VStack(spacing: 16) {
                        Button { model.openDetection() } label: {
                            Text("🎤 Que hable él").font(.title.bold()).frame(maxWidth: .infinity, minHeight: 96)
                        }
                        .buttonStyle(.glassProminent)
                        .tint(.orange)
                        Button(action: onSearch) {
                            Text("🔍 Buscar en la lista").font(.title2).frame(maxWidth: .infinity, minHeight: 72)
                        }
                        .buttonStyle(.glass)
                    }
                    .buttonBorderShape(.roundedRectangle(radius: 28))
                }
                if model.lowRam {
                    Text(lowRamWarning).font(.footnote).foregroundStyle(.red)
                }
                AboutText()
            }
            .padding(24)
        }
    }
}

// MARK: - Conversation

private struct ConversationView: View {
    @Environment(TranslatorModel.self) private var model
    let onChangeLanguage: ([Language]) -> Void
    @State private var writing = false
    @State private var confirmNew = false
    @State private var shown: ShownText?

    var body: some View {
        let coworker = model.coworker ?? Languages.spanish
        GeometryReader { geometry in
            let wideLayout = geometry.size.width > geometry.size.height
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(spacing: 12) {
                        if let detected = model.confirmLanguage {
                            ConfirmBanner(language: detected, onChange: { onChangeLanguage(Languages.related(detected)) })
                        }
                        if model.voiceless.contains(Languages.user.code) {
                            Notice(text: String(localized: "Falta la voz española en el teléfono.", bundle: .ui) + " " + installVoicesHint)
                        }
                        if model.lowVolumeNotice {
                            Notice(text: String(localized: "Sube el volumen 🔊", bundle: .ui), action: String(localized: "Vale", bundle: .ui)) { model.dismissLowVolume() }
                                // Polled: observing `outputVolume` gave no changes on the simulator (iOS 27).
                                .task {
                                    while !Task.isCancelled {
                                        try? await Task.sleep(for: .milliseconds(500))
                                        model.refreshVolume()
                                    }
                                }
                        }
                        if model.turns.isEmpty {
                            Text("Mantén pulsado un botón mientras hablas. La traducción se dice en voz alta.")
                                .font(.title3)
                                .foregroundStyle(.secondary)
                                .multilineTextAlignment(.center)
                                .frame(maxWidth: .infinity)
                                .padding(.top, 32)
                        }
                        ForEach(model.turns) { turn in
                            Bubble(turn: turn, newest: turn.id == model.turns.last?.id) { shown = ShownText(text: turn.translation) }
                                .id(turn.id)
                        }
                    }
                    .padding()
                }
                .onChange(of: model.turns.last?.translation) {
                    if let last = model.turns.last { withAnimation { proxy.scrollTo(last.id, anchor: .bottom) } }
                }
            }
            .safeAreaInset(edge: .top) { header(coworker).disabled(!model.canChangeLanguage) }
            .safeAreaInset(edge: .bottom) { controls(wideLayout: wideLayout) }
        }
        .sheet(isPresented: $writing) {
            WritingSheet { text in
                model.translateText(text)
                writing = false
            }
        }
        .alert("¿Empezar una conversación nueva?", isPresented: $confirmNew) {
            Button("Nueva", role: .destructive) { model.newConversation() }
            Button("Cancelar", role: .cancel) {}
        } message: {
            Text("Se borra lo que hay en la pantalla.")
        }
        .fullScreenCover(item: $shown) { ShowFullScreen(text: $0.text) }
        .modifier(Haptics(listening: { if case .listening = model.activity { true } else { false } }()))
        .onChange(of: model.turns.last?.done) { _, done in
            // Announce once when finished, not per streamed token.
            if UIApplication.shared.applicationState != .background, done == true, let last = model.turns.last, last.error == nil {
                AccessibilityNotification.Announcement(last.translation).post()
            }
        }
        .onAppear { UIApplication.shared.isIdleTimerDisabled = true }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
    }

    private func header(_ coworker: Language) -> some View {
        GlassEffectContainer {
            HStack(spacing: 12) {
                Button { onChangeLanguage([]) } label: {
                    HStack {
                        Text(String(localized: "Compañero: \(coworker.nativeName) · \(coworker.uiName)", bundle: .ui)
                             + (model.voiceless.contains(coworker.code) ? " 🔇" : ""))
                            .lineLimit(1)
                        Image(systemName: "chevron.down")
                    }
                    .font(.headline)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
                .buttonStyle(.glass)
                .accessibilityLabel(String(localized: "Idioma del compañero: \(coworker.uiName). Cambiar", bundle: .ui))
                Button { model.openDetection() } label: {
                    Text("🎤?").font(.headline).frame(minWidth: 44, minHeight: 44)
                }
                .buttonStyle(.glass)
                .accessibilityLabel("Detectar idioma")
            }
            .padding(.horizontal)
            .padding(.top, 4)
        }
    }

    private func controls(wideLayout: Bool) -> some View {
        let idle = model.activity == .idle || { if case .speaking = model.activity { true } else { false } }()
        return GlassEffectContainer {
            VStack(spacing: 8) {
                HStack(spacing: 12) {
                    MicButton(side: .me, label: String(localized: "HABLO YO", bundle: .ui), wideLayout: wideLayout)
                    MicButton(side: .coworker, label: String(localized: "HABLA ÉL", bundle: .ui), wideLayout: wideLayout)
                }
                HStack {
                    Button { writing = true } label: {
                        Label("Escribir", systemImage: "keyboard").font(.title3).frame(minHeight: 44)
                    }
                    .disabled(!idle)
                    Spacer()
                    Button { confirmNew = true } label: {
                        Label("Nueva", systemImage: "trash").font(.title3).frame(minHeight: 44)
                    }
                    .disabled(!idle || model.turns.isEmpty)
                }
                .buttonStyle(.glass)
            }
            .padding(.horizontal)
            .padding(.bottom, 8)
        }
    }
}

private struct ShownText: Identifiable {
    let id = UUID()
    let text: String
}

/// One of the two big buttons: idle → Escuchando… → Traduciendo… → Hablando… (§8.2).
private struct MicButton: View {
    @Environment(TranslatorModel.self) private var model
    let side: Side
    let label: String
    let wideLayout: Bool

    var body: some View {
        let activity = model.activity
        var listening = false, translating = false, speaking = false, enabled = true
        var level: Float = 0, elapsedMs = 0
        switch activity {
        case .idle:
            break
        case .listening(let s, let l, let ms, let detecting):
            listening = s == side && !detecting
            enabled = listening
            level = l
            elapsedMs = ms
        case .translating(let s):
            translating = s == side
            enabled = translating
        case .detecting:
            enabled = false
        case .speaking(let turnId):
            speaking = model.turns.first { $0.id == turnId }?.side == side
        }
        let (title, subtitle): (String, String?) =
            if listening {
                (String(localized: "Escuchando…", bundle: .ui),
                 elapsedMs >= warnRecordingMs ? String(localized: "Termina la frase…", bundle: .ui) : String(localized: "suelta al acabar", bundle: .ui))
            }
            else if translating { (String(localized: "Traduciendo…", bundle: .ui), String(localized: "toca para parar", bundle: .ui)) }
            else if speaking { (String(localized: "Hablando…", bundle: .ui), String(localized: "toca para parar", bundle: .ui)) }
            else { (label, String(localized: "mantén pulsado", bundle: .ui)) }
        let pulse = model.hint == side && activity == .idle
        return Button {} label: {
            VStack(spacing: 6) {
                if translating {
                    ProgressView().controlSize(wideLayout ? .regular : .large).tint(.white)
                } else {
                    Image(systemName: speaking ? "stop.fill" : "mic.fill")
                        .font(.system(size: wideLayout ? 28 : 36))
                }
                Text(title)
                    .font(wideLayout ? .headline.bold() : .title2.bold())
                    .multilineTextAlignment(.center)
                if listening {
                    ProgressView(value: Double(level)).tint(.white).frame(maxWidth: 120)
                }
                if let subtitle {
                    Text(subtitle)
                        .font(wideLayout ? .caption : .headline)
                        .multilineTextAlignment(.center)
                        .lineLimit(2)
                }
            }
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity, minHeight: wideLayout ? 96 : 140)
        }
        .buttonStyle(.glassProminent)
        .buttonBorderShape(.roundedRectangle(radius: 28))
        .tint(side == .me ? .blue : .orange)
        .modifier(HoldToTalk(side: side, label: title, hint: subtitle ?? ""))
        .disabled(!enabled)
        .phaseAnimator(pulse ? [1.0, 1.05] : [1.0]) { content, scale in
            content.scaleEffect(scale)
        } animation: { _ in .easeInOut(duration: 0.7) }
    }
}

/// Records while the finger is down (§7.1), also if it slides off the button.
private struct HoldToTalk: ViewModifier {
    @Environment(TranslatorModel.self) private var model
    let side: Side
    var detecting = false
    let label: String
    let hint: String

    func body(content: Content) -> some View {
        content
            .gesture(Press { pressed in
                if pressed { model.pressMic(side, detecting: detecting) } else { model.releaseMic(side) }
            })
            .accessibilityRepresentation {
                Button(label) { model.toggleMic(side, detecting: detecting) }
                    .accessibilityHint(hint)
            }
    }
}

/// Finger down (true) and up (false). UIKit's recognizer reports the touch at once; SwiftUI's own gestures wait first to
/// see if it is a scroll or a tap, and the start of the sentence was lost. A touch cancelled by the system also ends in
/// false, so a recording can't be left running.
private struct Press: UIGestureRecognizerRepresentable {
    let onChange: (Bool) -> Void

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

    func makeUIGestureRecognizer(context: Context) -> UILongPressGestureRecognizer {
        let recognizer = UILongPressGestureRecognizer()
        recognizer.minimumPressDuration = 0
        recognizer.allowableMovement = .infinity
        recognizer.cancelsTouchesInView = false
        recognizer.delegate = context.coordinator
        return recognizer
    }

    func handleUIGestureRecognizerAction(_ recognizer: UILongPressGestureRecognizer, context: Context) {
        switch recognizer.state {
        case .began: onChange(true)
        case .ended, .cancelled, .failed: onChange(false)
        default: break
        }
    }

    /// Never waits for the button's or the scroll view's gestures.
    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        func gestureRecognizer(_: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith _: UIGestureRecognizer) -> Bool { true }
    }
}

/// Light tick when listening starts, double tick when it stops (§7.2).
private struct Haptics: ViewModifier {
    let listening: Bool
    @State private var start = 0
    @State private var stop = 0

    func body(content: Content) -> some View {
        content
            .sensoryFeedback(.impact(weight: .light), trigger: start)
            .sensoryFeedback(.impact(weight: .medium), trigger: stop)
            .onChange(of: listening) { _, listening in
                if listening {
                    start += 1
                } else {
                    stop += 1
                    Task {
                        try? await Task.sleep(for: .milliseconds(120))
                        stop += 1
                    }
                }
            }
    }
}

private struct Bubble: View {
    @Environment(TranslatorModel.self) private var model
    let turn: Turn
    let newest: Bool
    let onShow: () -> Void

    var body: some View {
        let mine = turn.side == .me
        let voiceless = model.voiceless.contains(turn.target.code)
        let speaking = model.activity == .speaking(turnId: turn.id)
        let canAct = model.activity == .idle || { if case .speaking = model.activity { true } else { false } }()
        HStack {
            if mine { Spacer(minLength: 40) }
            VStack(alignment: .leading, spacing: 6) {
                Text((mine ? String(localized: "Yo", bundle: .ui) : String(localized: "Compañero", bundle: .ui)) + (turn.typed ? " ⌨" : ""))
                    .font(.subheadline.weight(.semibold))
                    .accessibilityHidden(true)
                if !turn.translation.isEmpty {
                    Text(turn.translation)
                        .font(newest || voiceless ? .title.weight(.semibold) : .title3)
                        .textSelection(.enabled)
                        .accessibilityLabel(turn.done ? turn.translation : String(localized: "Traduciendo", bundle: .ui))
                }
                if !turn.transcript.isEmpty {
                    Text(turn.transcript).font(.body).foregroundStyle(.secondary)
                }
                if !turn.done && turn.translation.isEmpty {
                    ProgressView().accessibilityLabel("Traduciendo")
                }
                if let error = turn.error {
                    Text(error).font(.headline).foregroundStyle(.red)
                    if turn.canRetry(retryID: model.retryID, user: Languages.user, coworker: model.coworker) {
                        Button("Reintentar") { model.retry(turn.id) }
                            .buttonStyle(.bordered)
                            .controlSize(.large)
                            .disabled(model.activity != .idle)
                    }
                }
                if turn.done && turn.error == nil && !turn.translation.isEmpty {
                    if voiceless {
                        Text("Enséñale la pantalla 👀").font(.headline)
                    }
                    HStack {
                        Spacer()
                        Button("Mostrar", action: onShow)
                            .font(.headline)
                            .frame(minHeight: 44)
                        if !voiceless {
                            Button {
                                if speaking { model.stopSpeaking() } else { model.repeatTurn(turn.id) }
                            } label: {
                                Label(speaking ? String(localized: "Parar la voz", bundle: .ui) : String(localized: "Repetir en voz alta", bundle: .ui),
                                      systemImage: speaking ? "stop.fill" : "speaker.wave.2.fill")
                                    .labelStyle(.iconOnly)
                                    .font(.title2)
                                    .frame(minWidth: 56, minHeight: 56)
                                    .contentShape(.rect)
                            }
                            .disabled(!canAct)
                        }
                    }
                    .buttonStyle(.borderless)
                }
            }
            .padding(16)
            .frame(maxWidth: 340, alignment: .leading)
            .background(mine ? Color.blue.opacity(0.16) : Color.orange.opacity(0.18), in: .rect(cornerRadius: 24))
            if !mine { Spacer(minLength: 40) }
        }
    }
}

private struct ConfirmBanner: View {
    @Environment(TranslatorModel.self) private var model
    let language: Language
    let onChange: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(verbatim: "\(language.nativeName) · \(language.uiName)").font(.title2.bold())
            Text("¿Correcto?").font(.headline)
            HStack(spacing: 12) {
                Button("Sí") { model.confirmDetected() }
                    .buttonStyle(.borderedProminent)
                Button("Cambiar") {
                    model.confirmDetected()
                    onChange()
                }
                .buttonStyle(.bordered)
                .disabled(!model.canChangeLanguage)
            }
            .controlSize(.large)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.green.opacity(0.16), in: .rect(cornerRadius: 24))
    }
}

private struct Notice: View {
    let text: String
    var action: String?
    var onAction: () -> Void = {}

    var body: some View {
        HStack {
            Text(text).font(.headline)
            Spacer()
            if let action {
                Button(action, action: onAction).frame(minHeight: 44)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(.fill.tertiary, in: .rect(cornerRadius: 16))
    }
}

/// Short notices ("No he oído nada", …) shown for a few seconds in the middle of the screen. Solid and inverted,
/// not glass: they must be seen at a glance in sunlight.
private struct MessageToast: View {
    @Environment(TranslatorModel.self) private var model

    var body: some View {
        if let message = model.message {
            Text(message)
                .font(.title2.bold())
                .multilineTextAlignment(.center)
                .foregroundStyle(Color(.systemBackground))
                .padding(.horizontal, 28)
                .padding(.vertical, 20)
                .background(Color(.label), in: .rect(cornerRadius: 24))
                .shadow(radius: 12)
                .padding(24)
                .onTapGesture { model.message = nil }
                .task(id: message) {
                    AccessibilityNotification.Announcement(message).post()
                    try? await Task.sleep(for: .seconds(4))
                    if model.message == message { model.message = nil }
                }
        }
    }
}

/// Full screen, white on black, the largest font that fits: for the coworker to read (§7.2).
private struct ShowFullScreen: View {
    @Environment(\.dismiss) private var dismiss
    let text: String

    var body: some View {
        Text(text)
            .font(.system(size: 160, weight: .semibold))
            .minimumScaleFactor(0.05)
            .multilineTextAlignment(.center)
            .foregroundStyle(.white)
            .padding(24)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(.black)
            .contentShape(.rect)
            .onTapGesture { dismiss() }
            .accessibilityAction(named: "Cerrar") { dismiss() }
            .statusBarHidden()
    }
}

private struct WritingSheet: View {
    @Environment(\.dismiss) private var dismiss
    let onTranslate: (String) -> Void
    @State private var text = ""

    var body: some View {
        let tooLong = text.count > maxInputChars
        let title = String(localized: "Escribe en español", bundle: .ui)
        NavigationStack {
            VStack(alignment: .trailing, spacing: 12) {
                TextEditor(text: $text)
                    .frame(minHeight: 140)
                    .scrollContentBackground(.hidden)
                    .padding(12)
                    .background(.fill.tertiary, in: .rect(cornerRadius: 20))
                    .accessibilityLabel(title)
                Text(verbatim: "\(text.count) / \(maxInputChars)")
                    .font(.caption)
                    .foregroundStyle(tooLong ? .red : .secondary)
                Button { onTranslate(text) } label: {
                    Text("Traducir").font(.title3.bold()).frame(maxWidth: .infinity, minHeight: 52)
                }
                .buttonStyle(.glassProminent)
                .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || tooLong)
                Spacer()
            }
            .padding()
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cerrar") { dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

private struct DetectionSheet: View {
    @Environment(TranslatorModel.self) private var model
    let onSearch: () -> Void

    var body: some View {
        var listening = false
        var level: Float = 0
        if case .listening(_, let l, _, true) = model.activity {
            listening = true
            level = l
        }
        let canListen = model.activity == .idle || listening
        return VStack(spacing: 20) {
            if model.activity == .detecting {
                ProgressView("Detectando idioma…").controlSize(.large)
            } else if model.detectSheet == .failed {
                Text("No lo he reconocido").font(.title2.bold())
                Button { model.openDetection() } label: {
                    Text("Probar otra vez").font(.title3.bold()).frame(maxWidth: .infinity, minHeight: 56)
                }
                .buttonStyle(.glassProminent)
                Button(action: onSearch) {
                    Text("🔍 Buscar en la lista").font(.title3).frame(maxWidth: .infinity, minHeight: 56)
                }
                .buttonStyle(.glass)
            } else {
                Text("Pídele que diga una frase en su idioma")
                    .font(.title2.bold())
                    .multilineTextAlignment(.center)
                Button {} label: {
                    Image(systemName: "mic.fill")
                        .font(.system(size: 64))
                        .foregroundStyle(.white)
                        .frame(width: 160, height: 160)
                }
                .buttonStyle(.glassProminent)
                .buttonBorderShape(.circle)
                .tint(.orange)
                .modifier(HoldToTalk(
                    side: .coworker, detecting: true,
                    label: listening ? String(localized: "Terminar", bundle: .ui) : String(localized: "Escuchar", bundle: .ui),
                    hint: ""
                ))
                .disabled(!canListen)
                Text(listening ? String(localized: "Escuchando… suelta para terminar", bundle: .ui) : String(localized: "Mantén pulsado mientras habla", bundle: .ui))
                    .font(.headline)
                ProgressView(value: Double(level)).frame(maxWidth: 200).opacity(listening ? 1 : 0)
                Button("Buscar en la lista", action: onSearch).frame(minHeight: 44)
            }
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .overlay { MessageToast() } // The one behind the sheet would be hidden.
        .presentationDetents([.medium, .large])
    }
}

private struct LanguagePicker: View {
    @Environment(TranslatorModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let related: [Language]
    let onSelect: (Language) -> Void
    @State private var query = ""

    var body: some View {
        let results = Languages.search(query, english: Languages.englishUI)
        let browsing = query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        // The user's own language is never the coworker's (it may sit in recents from before an ES/EN switch).
        let relatedOthers = related.filter { $0 != Languages.user }
        let recents = model.recents.filter { $0 != Languages.user }
        NavigationStack {
            List {
                if browsing && !relatedOthers.isEmpty {
                    Section("Parecidos") { ForEach(relatedOthers) { row($0) } }
                }
                if browsing && !recents.isEmpty {
                    Section("Recientes") { ForEach(recents) { recentRow($0) } }
                }
                if browsing {
                    Section("Todos") { ForEach(results) { row($0) } }
                } else {
                    Section { ForEach(results) { row($0) } }
                }
                Section {
                    Text(String(localized: "🔇 = sin voz en este teléfono.", bundle: .ui) + " " + installVoicesHint)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            .overlay {
                if results.isEmpty { ContentUnavailableView("No hay ningún idioma con ese nombre", systemImage: "magnifyingglass") }
            }
            .searchable(text: $query, prompt: "Buscar idioma")
            .navigationTitle("Idioma del compañero")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cerrar") { dismiss() } }
            }
        }
    }

    /// The language in use can't be removed, so its row keeps the checkmark where the others have the ✕.
    private func recentRow(_ language: Language) -> some View {
        HStack {
            row(language)
            if language != model.coworker {
                Button { withAnimation { model.removeRecent(language) } } label: {
                    Image(systemName: "xmark").foregroundStyle(Color.secondary).frame(width: 44, height: 44).contentShape(.rect)
                }
                .accessibilityLabel(String(localized: "Quitar \(language.uiName) de recientes", bundle: .ui))
            }
        }
        // Without a style of their own, a tap anywhere in a list row presses every button in it.
        .buttonStyle(.borderless)
    }

    private func row(_ language: Language) -> some View {
        let selected = language == model.coworker
        let voiceless = model.voiceless.contains(language.code)
        return Button { onSelect(language) } label: {
            HStack {
                VStack(alignment: .leading) {
                    Text(language.nativeName).font(.title3)
                    Text(language.uiName + (voiceless ? "  🔇" : "")).font(.subheadline).foregroundStyle(.secondary)
                }
                Spacer()
                if selected { Image(systemName: "checkmark").foregroundStyle(.tint) }
            }
            .frame(minHeight: 44)
            .contentShape(.rect)
        }
        .tint(.primary)
        .accessibilityLabel(language.uiName + (voiceless ? String(localized: ", sin voz", bundle: .ui) : ""))
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// Model credit (§13). Plain text: the licence link lives in the README, so the app holds no URL but the model's.
private struct AboutText: View {
    var body: some View {
        Text(aboutText)
            .font(.footnote)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

#Preview {
    ContentView()
        .environment(TranslatorModel())
}
