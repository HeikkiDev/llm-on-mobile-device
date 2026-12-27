package dev.heikki.translator

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.booleanResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay

/** A language's name in the UI language (res/values = Spanish, res/values-en = English). */
@Composable
private fun Language.uiName(): String = displayName(english = booleanResource(R.bool.english_ui))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslatorScreen(viewModel: TranslatorViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var picker by remember { mutableStateOf<List<Language>?>(null) } // non-null = open, with "Parecidos" first
    var micDenied by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.showHoldToTalk() else micDenied = true
    }
    // RECORD_AUDIO is requested on the first mic press, never at launch (SPEC §7.1).
    val mic: (Side, Boolean) -> Unit = { side, detecting ->
        val current = viewModel.state.value
        if (!current.activity.startsRecording(side, current.speakingSide, detecting) ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            viewModel.pressMic(side, detecting)
        } else {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.messageShown()
        }
    }
    val conversation = state.modelStatus == ModelStatus.Ready && state.coworker != null
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val coworker = state.coworker
                    if (conversation && coworker != null) {
                        LanguageChip(coworker, voiceless = coworker.code in state.voiceless, enabled = state.canChangeLanguage) { picker = emptyList() }
                    } else {
                        Text(stringResource(R.string.app_name))
                    }
                },
                actions = {
                    val english = booleanResource(R.bool.english_ui)
                    val switchLanguage = stringResource(R.string.switch_ui_language)
                    TextButton(
                        enabled = state.canChangeLanguage,
                        onClick = { (context as? android.app.Activity)?.let { UiLanguage.set(it, english = !english) } },
                        modifier = Modifier.semantics { contentDescription = switchLanguage },
                    ) { Text(stringResource(R.string.switch_ui_language_short), fontWeight = FontWeight.Bold) }
                    if (conversation) {
                        val detect = stringResource(R.string.detect_language)
                        IconButton(
                            enabled = state.canChangeLanguage,
                            onClick = viewModel::openDetection,
                            modifier = Modifier.semantics { contentDescription = detect },
                        ) { Text("🎤?", style = MaterialTheme.typography.titleMedium) }
                    }
                },
            )
        },
        snackbarHost = {
            SnackbarHost(snackbar) { ShortNotice(it.visuals.message, Modifier.padding(12.dp)) }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            when {
                state.modelStatus == ModelStatus.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Busy(stringResource(R.string.loading_model))
                }
                state.modelStatus != ModelStatus.Ready -> DownloadContent(state, viewModel)
                state.coworker == null -> ChooseLanguage(state, onDetect = viewModel::openDetection, onSearch = { picker = emptyList() })
                else -> ConversationContent(state, viewModel, mic, onChange = { picker = it })
            }
        }
    }

    picker?.let { related ->
        LanguageSheet(
            state = state,
            related = related,
            onSelect = {
                viewModel.setCoworker(it)
                picker = null
            },
            onRemoveRecent = viewModel::removeRecent,
            onDismiss = { picker = null },
        )
    }
    state.detectSheet?.let { sheet ->
        DetectionSheet(
            sheet = sheet,
            activity = state.activity,
            message = state.message,
            onPress = { mic(Side.Coworker, true) },
            onRelease = { viewModel.releaseMic(Side.Coworker) },
            onRetry = viewModel::openDetection,
            onSearch = {
                viewModel.closeDetection()
                picker = emptyList()
            },
            onDismiss = viewModel::closeDetection,
        )
    }
    if (micDenied) {
        AlertDialog(
            onDismissRequest = { micDenied = false },
            title = { Text(stringResource(R.string.mic_permission_title)) },
            text = { Text(stringResource(R.string.mic_permission_text)) },
            confirmButton = {
                TextButton(onClick = {
                    micDenied = false
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    )
                }) { Text(stringResource(R.string.open_settings)) }
            },
            dismissButton = { TextButton(onClick = { micDenied = false }) { Text(stringResource(R.string.close)) } },
        )
    }
}

@Composable
private fun LanguageChip(language: Language, voiceless: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val description = stringResource(R.string.coworker_chip_description, language.uiName())
    InputChip(
        enabled = enabled,
        selected = false,
        onClick = onClick,
        label = {
            Text(
                stringResource(R.string.coworker_chip, language.nativeName, language.uiName()) + if (voiceless) " 🔇" else "",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium,
            )
        },
        trailingIcon = { Icon(AppIcons.DropDown, contentDescription = null) },
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChooseLanguage(state: UiState, onDetect: () -> Unit, onSearch: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
        Text(
            stringResource(R.string.choose_language_title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.semantics { heading() },
        )
        Button(
            onClick = onDetect,
            colors = sideButtonColors(Side.Coworker),
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
        ) { Text(stringResource(R.string.let_coworker_speak), style = MaterialTheme.typography.headlineSmall) }
        OutlinedButton(
            onClick = onSearch,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
        ) { Text(stringResource(R.string.search_list_icon), style = MaterialTheme.typography.titleLarge) }
        if (state.lowRam) {
            Text(stringResource(R.string.low_ram_warning), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        Text(stringResource(R.string.about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ConversationContent(
    state: UiState,
    viewModel: TranslatorViewModel,
    mic: (Side, Boolean) -> Unit,
    onChange: (List<Language>) -> Unit,
) {
    val coworker = state.coworker ?: return
    val context = LocalContext.current
    var writing by rememberSaveable { mutableStateOf(false) }
    var confirmNew by rememberSaveable { mutableStateOf(false) }
    var shown by remember { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    KeepScreenOn()
    Haptics(state.activity)
    LaunchedEffect(state.turns.size, state.turns.lastOrNull()?.translation?.length) {
        if (state.turns.isNotEmpty()) list.animateScrollToItem(state.turns.lastIndex)
    }

    Column(Modifier.fillMaxSize()) {
        state.confirmLanguage?.let { detected ->
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${detected.nativeName} · ${detected.uiName()}", style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(R.string.correct_question), style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = viewModel::confirmDetected, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.yes)) }
                        OutlinedButton(
                            onClick = {
                                viewModel.confirmDetected()
                                onChange(Languages.related(detected))
                            },
                            enabled = state.canChangeLanguage,
                            modifier = Modifier.heightIn(min = 56.dp),
                        ) { Text(stringResource(R.string.change)) }
                    }
                }
            }
        }
        if (Languages.user(booleanResource(R.bool.english_ui)).code in state.voiceless) {
            Notice(stringResource(R.string.user_voice_missing), stringResource(R.string.install)) { context.installVoices(state.voiceEngine) }
        }
        state.coworker?.takeIf { it.code in state.installableVoices }?.let { coworker ->
            Notice(stringResource(R.string.voice_missing, coworker.uiName()), stringResource(R.string.install)) {
                context.installVoices(state.voiceEngine)
            }
        }
        if (state.lowVolume) {
            Notice(stringResource(R.string.raise_volume), stringResource(R.string.ok), viewModel::dismissLowVolume)
            // Polled, only while in use: Android has no public callback for the volume.
            val lifecycle = LocalLifecycleOwner.current
            LaunchedEffect(lifecycle) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    while (true) {
                        delay(500)
                        viewModel.refreshVolume()
                    }
                }
            }
        }
        val user = Languages.user(booleanResource(R.bool.english_ui))
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.turns.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.conversation_empty),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 32.dp),
                    )
                }
            }
            items(state.turns, key = { it.id }) { turn ->
                Bubble(
                    turn = turn,
                    newest = turn.id == state.turns.last().id,
                    voiceless = turn.target.code in state.voiceless,
                    speaking = state.activity == Activity.Speaking(turn.id),
                    canAct = state.activity is Activity.Idle || state.activity is Activity.Speaking,
                    onRepeat = { viewModel.repeat(turn.id) },
                    onStopSpeaking = viewModel::stopSpeaking,
                    onShow = { shown = turn.translation },
                    onRetry = if (turn.canRetry(state.retryId, user, coworker)) {
                        { viewModel.retry(turn.id) }
                    } else null,
                    retryEnabled = state.activity is Activity.Idle,
                )
            }
        }
        Surface(tonalElevation = 3.dp) {
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MicButton(
                        side = Side.Me, label = stringResource(R.string.i_speak), state = state,
                        modifier = Modifier.weight(1f),
                        onPress = { mic(Side.Me, false) }, onRelease = { viewModel.releaseMic(Side.Me) },
                    )
                    MicButton(
                        side = Side.Coworker, label = stringResource(R.string.coworker_speaks), state = state,
                        modifier = Modifier.weight(1f),
                        onPress = { mic(Side.Coworker, false) }, onRelease = { viewModel.releaseMic(Side.Coworker) },
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val idle = state.activity is Activity.Idle || state.activity is Activity.Speaking
                    TextButton(onClick = { writing = true }, enabled = idle, modifier = Modifier.heightIn(min = 56.dp)) {
                        Icon(AppIcons.Keyboard, contentDescription = null)
                        Text("  " + stringResource(R.string.write), style = MaterialTheme.typography.titleMedium)
                    }
                    TextButton(
                        onClick = { confirmNew = true },
                        enabled = idle && state.turns.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 56.dp),
                    ) {
                        Icon(AppIcons.Delete, contentDescription = null)
                        Text("  " + stringResource(R.string.new_conversation), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }

    if (writing) {
        WritingSheet(
            onTranslate = {
                viewModel.translateText(it)
                writing = false
            },
            onDismiss = { writing = false },
        )
    }
    if (confirmNew) {
        AlertDialog(
            onDismissRequest = { confirmNew = false },
            title = { Text(stringResource(R.string.new_conversation_title)) },
            text = { Text(stringResource(R.string.new_conversation_text)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.newConversation()
                    confirmNew = false
                }) { Text(stringResource(R.string.new_conversation)) }
            },
            dismissButton = { TextButton(onClick = { confirmNew = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    shown?.let { text -> ShowFullScreen(text) { shown = null } }
}

/** "No he oído nada", …: larger than the default snackbar, to be seen at a glance in sunlight. */
@Composable
private fun ShortNotice(text: String, modifier: Modifier = Modifier) {
    Snackbar(modifier, shape = RoundedCornerShape(24.dp)) {
        Text(
            text,
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Notice(text: String, action: String, onAction: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) { Text(action) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MicButton(side: Side, label: String, state: UiState, modifier: Modifier, onPress: () -> Unit, onRelease: () -> Unit) {
    val activity = state.activity
    val speakingSide = state.speakingSide
    val listening = activity is Activity.Listening && activity.side == side && !activity.detecting
    val translating = activity is Activity.Translating && activity.side == side
    val speaking = speakingSide == side
    val enabled = when (activity) {
        Activity.Idle, is Activity.Speaking -> true
        is Activity.Listening -> listening
        is Activity.Translating -> translating
        Activity.Detecting -> false
    }
    val pulse = state.hint == side && activity is Activity.Idle
    val scale = if (pulse) {
        rememberInfiniteTransition(label = "pulse").animateFloat(
            initialValue = 1f, targetValue = 1.05f,
            animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "scale",
        ).value
    } else 1f
    val (title, subtitle) = when {
        listening -> stringResource(R.string.listening) to stringResource(
            if ((activity as Activity.Listening).elapsedMs >= WARN_RECORDING_MS) R.string.finish_sentence else R.string.release_when_done
        )
        translating -> stringResource(R.string.translating) to stringResource(R.string.tap_to_stop)
        speaking -> stringResource(R.string.speaking) to stringResource(R.string.tap_to_stop)
        else -> label to stringResource(R.string.hold_to_talk)
    }
    Button(
        onClick = if (listening) onRelease else onPress, // TalkBack and keyboard only; see holdToTalk.
        enabled = enabled,
        colors = sideButtonColors(side),
        shapes = ButtonDefaults.shapes(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
        modifier = modifier.heightIn(min = 140.dp).graphicsLayer { scaleX = scale; scaleY = scale }
            .holdToTalk(enabled, onPress, onRelease),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when {
                translating -> LoadingIndicator(Modifier.size(40.dp), color = Color.White)
                speaking -> Icon(AppIcons.Stop, contentDescription = null, modifier = Modifier.size(40.dp))
                else -> Icon(AppIcons.Mic, contentDescription = null, modifier = Modifier.size(40.dp))
            }
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            if (listening) {
                LinearProgressIndicator(
                    progress = { (activity as Activity.Listening).level },
                    modifier = Modifier.fillMaxWidth(0.8f).height(6.dp),
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.3f),
                )
            }
            Text(subtitle, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 2)
        }
    }
}

@Composable
private fun sideButtonColors(side: Side) = ButtonDefaults.buttonColors(containerColor = sideColor(side), contentColor = Color.White)

/**
 * Records while the finger is down (§7.1), also if it slides off the button. The touch is consumed, so a parent can't
 * scroll with it and the button's own onClick is left for TalkBack and keyboards, which can't hold.
 */
@Composable
private fun Modifier.holdToTalk(enabled: Boolean, onPress: () -> Unit, onRelease: () -> Unit): Modifier {
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    return pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            press()
            try {
                do {
                    val finger = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                    finger?.consume()
                } while (finger?.pressed == true)
            } finally {
                release()
            }
        }
    }
}

/** Light tick when listening starts, double tick when it stops (§7.2). No VIBRATE permission needed. */
@Composable
private fun Haptics(activity: Activity) {
    val view = LocalView.current
    val listening = activity is Activity.Listening
    var wasListening by remember { mutableStateOf(false) }
    LaunchedEffect(listening) {
        if (listening && !wasListening) {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        } else if (!listening && wasListening) {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            delay(120)
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }
        wasListening = listening
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Bubble(
    turn: Turn,
    newest: Boolean,
    voiceless: Boolean,
    speaking: Boolean,
    canAct: Boolean,
    onRepeat: () -> Unit,
    onStopSpeaking: () -> Unit,
    onShow: () -> Unit,
    onRetry: (() -> Unit)?,
    retryEnabled: Boolean,
) {
    val mine = turn.side == Side.Me
    val translatingLabel = stringResource(R.string.translating_description)
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Card(
            modifier = Modifier.widthIn(max = 340.dp).fillMaxWidth(0.88f),
            colors = CardDefaults.cardColors(
                containerColor = sideBubbleColor(turn.side),
                contentColor = MaterialTheme.colorScheme.onBackground,
            ),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(if (mine) R.string.me else R.string.coworker) + (if (turn.typed) " ⌨" else ""),
                    style = MaterialTheme.typography.labelLarge,
                )
                if (turn.translation.isNotEmpty()) {
                    Text(
                        turn.translation,
                        style = if (newest || voiceless) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                        // Announce once when finished, not per streamed token.
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = if (turn.done) turn.translation else translatingLabel
                        },
                    )
                }
                if (turn.transcript.isNotEmpty()) {
                    Text(turn.transcript, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!turn.done && turn.translation.isEmpty()) {
                    LoadingIndicator(Modifier.size(40.dp).semantics { contentDescription = translatingLabel })
                }
                turn.error?.let { error ->
                    Text(error, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                    if (onRetry != null) {
                        FilledTonalButton(onClick = onRetry, enabled = retryEnabled, modifier = Modifier.heightIn(min = 56.dp)) {
                            Text(stringResource(R.string.retry))
                        }
                    }
                }
                if (turn.done && turn.error == null && turn.translation.isNotEmpty()) {
                    if (voiceless) {
                        Text(stringResource(R.string.show_screen), style = MaterialTheme.typography.titleMedium)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onShow, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.show)) }
                        if (!voiceless) {
                            IconButton(
                                onClick = if (speaking) onStopSpeaking else onRepeat,
                                enabled = canAct,
                                modifier = Modifier.size(56.dp),
                            ) {
                                Icon(
                                    if (speaking) AppIcons.Stop else AppIcons.VolumeUp,
                                    contentDescription = stringResource(if (speaking) R.string.stop_voice else R.string.repeat_aloud),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Full screen, white on black, the largest font that fits: for the coworker to read (§7.2). */
@Composable
private fun ShowFullScreen(text: String, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black).clickable(onClickLabel = stringResource(R.string.close), onClick = onClose).padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text,
                style = TextStyle(color = Color.White, textAlign = TextAlign.Center),
                autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = 160.sp),
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WritingSheet(onTranslate: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val tooLong = text.length > MAX_INPUT_CHARS
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.write), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.write_field_label)) },
                minLines = 3,
                maxLines = 5,
                isError = tooLong,
                shape = MaterialTheme.shapes.large,
                supportingText = { Text("${text.length} / $MAX_INPUT_CHARS") },
            )
            Button(
                onClick = { onTranslate(text) },
                enabled = text.isNotBlank() && !tooLong,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
            ) { Text(stringResource(R.string.translate), style = MaterialTheme.typography.titleLarge) }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DetectionSheet(
    sheet: DetectSheet,
    activity: Activity,
    message: String?,
    onPress: () -> Unit,
    onRelease: () -> Unit,
    onRetry: () -> Unit,
    onSearch: () -> Unit,
    onDismiss: () -> Unit,
) {
    val listening = activity as? Activity.Listening
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when {
                activity == Activity.Detecting -> Busy(stringResource(R.string.detecting_language))
                sheet == DetectSheet.Failed -> {
                    Text(stringResource(R.string.not_recognized), style = MaterialTheme.typography.headlineSmall)
                    Button(onClick = onRetry, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                        Text(stringResource(R.string.try_again), style = MaterialTheme.typography.titleLarge)
                    }
                    OutlinedButton(onClick = onSearch, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                        Text(stringResource(R.string.search_list_icon), style = MaterialTheme.typography.titleLarge)
                    }
                }
                else -> {
                    Text(
                        stringResource(R.string.ask_for_sentence),
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                    )
                    val enabled = activity is Activity.Idle || listening?.detecting == true
                    Button(
                        onClick = if (listening != null) onRelease else onPress, // TalkBack and keyboard only; see holdToTalk.
                        enabled = enabled,
                        modifier = Modifier.size(160.dp).holdToTalk(enabled, onPress, onRelease),
                        colors = sideButtonColors(Side.Coworker),
                    ) {
                        Icon(
                            AppIcons.Mic,
                            contentDescription = stringResource(if (listening != null) R.string.finish else R.string.listen),
                            modifier = Modifier.size(64.dp),
                        )
                    }
                    Text(
                        stringResource(if (listening != null) R.string.listening_release_to_finish else R.string.hold_while_speaking),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    // Fixed height: the button must not move under the finger.
                    Box(Modifier.heightIn(min = 64.dp), contentAlignment = Alignment.Center) {
                        if (listening != null) {
                            LinearProgressIndicator(progress = { listening.level }, modifier = Modifier.fillMaxWidth(0.6f).height(6.dp))
                        } else {
                            message?.let { ShortNotice(it) } // The snackbar is behind the sheet.
                        }
                    }
                    TextButton(onClick = onSearch, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.search_list)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageSheet(
    state: UiState,
    related: List<Language>,
    onSelect: (Language) -> Unit,
    onRemoveRecent: (Language) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val english = booleanResource(R.bool.english_ui)
    val results = remember(query, english) { Languages.search(query, english) }
    // The user's own language is never the coworker's (it may sit in recents from before an ES/EN switch).
    val own = Languages.user(english)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text(
            stringResource(R.string.coworker_language),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 24.dp).semantics { heading() },
        )
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            placeholder = { Text(stringResource(R.string.search_language)) },
            leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
            singleLine = true,
            shape = MaterialTheme.shapes.extraLarge,
        )
        LazyColumn {
            @Composable
            fun Row(language: Language, onRemove: ((Language) -> Unit)? = null) = LanguageRow(
                language,
                selected = language == state.coworker,
                voiceless = language.code in state.voiceless,
                onSelect = onSelect,
                onRemove = onRemove,
            )
            if (query.isBlank()) {
                val relatedOthers = related.filter { it != own }
                val recentOthers = state.recents.filter { it != own }
                if (relatedOthers.isNotEmpty()) {
                    item { Section(stringResource(R.string.section_related)) }
                    items(relatedOthers, key = { "rel-" + it.code }) { Row(it) }
                }
                if (recentOthers.isNotEmpty()) {
                    item { Section(stringResource(R.string.section_recent)) }
                    items(recentOthers, key = { "rec-" + it.code }) { Row(it, onRemoveRecent) }
                }
                item { Section(stringResource(R.string.section_all)) }
            }
            items(results, key = { it.code }) { Row(it) }
            if (results.isEmpty()) {
                item { Text(stringResource(R.string.no_language_found), Modifier.padding(24.dp)) }
            }
            item {
                TextButton(onClick = { context.installVoices(state.voiceEngine) }, modifier = Modifier.padding(16.dp).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.install_voices_hint))
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
private fun LanguageRow(
    language: Language,
    selected: Boolean,
    voiceless: Boolean,
    onSelect: (Language) -> Unit,
    onRemove: ((Language) -> Unit)?,
) {
    val name = language.uiName()
    val description = name + if (voiceless) stringResource(R.string.no_voice_suffix) else ""
    ListItem(
        headlineContent = { Text(language.nativeName, style = MaterialTheme.typography.titleLarge) },
        supportingContent = { Text(name + if (voiceless) "  🔇" else "") },
        trailingContent = when {
            selected -> { { Icon(AppIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) } }
            onRemove != null -> {
                {
                    IconButton(onClick = { onRemove(language) }) {
                        Icon(AppIcons.Close, contentDescription = stringResource(R.string.remove_recent, name))
                    }
                }
            }
            else -> null
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .selectable(selected = selected, role = Role.RadioButton) { onSelect(language) }
            .semantics { contentDescription = description },
    )
}

/**
 * Opens the voice installer of [engine] (the one Speaker uses), so phones with two engines don't show a
 * chooser or the wrong one; the system does the download, not this app. Falls back to the TTS settings.
 */
private fun android.content.Context.installVoices(engine: String?) {
    val install = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(if (engine != null) Intent(install).setPackage(engine) else install) }
        .recoverCatching { startActivity(install) }
        .recoverCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DownloadContent(state: UiState, viewModel: TranslatorViewModel) {
    val status = state.modelStatus
    if (status is ModelStatus.Downloading || status is ModelStatus.Verifying) KeepScreenOn()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.download_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.download_text, formatGb(MODEL_SIZE_BYTES)),
            style = MaterialTheme.typography.bodyLarge,
        )
        val downloaded = when (status) {
            is ModelStatus.Missing -> status.partialBytes
            is ModelStatus.Downloading -> status.bytes
            ModelStatus.Verifying -> MODEL_SIZE_BYTES
            else -> 0L
        }
        Text(
            stringResource(R.string.download_hint, formatGb(requiredFreeBytes(downloaded))),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.lowRam) {
            Text(stringResource(R.string.low_ram_warning), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }

        when (status) {
            is ModelStatus.Missing, ModelStatus.NeedsCellularConsent -> {
                val partial = (status as? ModelStatus.Missing)?.partialBytes ?: 0L
                val label = if (partial > 0) {
                    stringResource(R.string.resume_download, formatGb(partial), formatGb(MODEL_SIZE_BYTES))
                } else {
                    stringResource(R.string.download)
                }
                Button(onClick = viewModel::download, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) { Text(label) }
            }
            is ModelStatus.Downloading -> {
                LinearWavyProgressIndicator(
                    progress = { status.bytes.toFloat() / status.total },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.download_progress, formatGb(status.bytes), formatGb(status.total)))
                Text(stringResource(R.string.keep_app_open), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = viewModel::cancelDownload, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
            }
            ModelStatus.Verifying -> Busy(stringResource(R.string.verifying_download))
            is ModelStatus.Error -> {
                Text(status.message, color = MaterialTheme.colorScheme.error)
                if (status.loadFailed) {
                    Button(onClick = viewModel::retryLoad, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                        Text(stringResource(R.string.retry))
                    }
                    OutlinedButton(onClick = viewModel::deleteModelAndDownloadAgain, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.delete_and_download))
                    }
                } else {
                    Button(onClick = viewModel::download, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.retry)) }
                }
            }
            ModelStatus.Loading, ModelStatus.Ready -> Unit
        }
        Text(stringResource(R.string.about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    if (status == ModelStatus.NeedsCellularConsent) {
        AlertDialog(
            onDismissRequest = viewModel::waitForWifi,
            title = { Text(stringResource(R.string.cellular_title)) },
            text = { Text(stringResource(R.string.cellular_text, formatGb(MODEL_SIZE_BYTES))) },
            confirmButton = { TextButton(onClick = viewModel::acceptCellular) { Text(stringResource(R.string.download_anyway)) } },
            dismissButton = { TextButton(onClick = viewModel::waitForWifi) { Text(stringResource(R.string.wait_for_wifi)) } },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Busy(label: String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        LoadingIndicator()
        Text(label)
    }
}

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}
