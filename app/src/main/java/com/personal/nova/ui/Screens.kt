package com.personal.nova.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.nova.NovaApp
import com.personal.nova.core.Answers
import com.personal.nova.core.AssistantState
import com.personal.nova.core.AssistantState.Phase
import com.personal.nova.core.Store
import com.personal.nova.net.Claude
import com.personal.nova.net.ClaudeModel
import com.personal.nova.nlu.Examples
import com.personal.nova.nlu.Power
import com.personal.nova.phone.Access
import com.personal.nova.voice.AssistantService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun TalkScreen(app: NovaApp, visit: Int, modifier: Modifier, openAccess: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val phase by AssistantState.phase.collectAsStateWithLifecycle()
    val hearing by AssistantState.hearing.collectAsStateWithLifecycle()
    val problem by AssistantState.problem.collectAsStateWithLifecycle()
    val log by AssistantState.log.collectAsStateWithLifecycle()
    val missing = remember(visit) { Access.entries.filter { it.essential && !it.granted(context) } }
    var wanted by remember(visit, phase) { mutableStateOf(app.store.listening) }

    fun switchOn() {
        app.store.listening = true
        wanted = true
        AssistantService.send(context, AssistantService.START)
    }
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (Access.MICROPHONE.granted(context)) switchOn() else openAccess()
    }

    Column(modifier.fillMaxSize().imePadding().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    when (phase) {
                        Phase.OFF -> "Not listening"
                        Phase.LOADING -> "Getting ready…"
                        Phase.WAITING -> "Say \"${Store.written(app.store.wakePhrase)}\""
                        Phase.LISTENING -> "Listening…"
                        Phase.THINKING -> "Working on it…"
                        Phase.SPEAKING -> "Speaking"
                        Phase.PAUSED -> "Paused"
                    },
                    style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() },
                )
                Text(
                    if (wanted) if (app.store.askClaude && app.store.claudeKey.exists) "Works with this app closed. Other questions go to Claude." else "Works with this app closed and with no internet." else "Switch on to talk hands-free.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(wanted, { on ->
                if (!on) {
                    app.store.listening = false
                    wanted = false
                    context.stopService(Intent(context, AssistantService::class.java))
                } else if (Access.MICROPHONE.granted(context)) switchOn()
                else askMicrophone.launch((Access.MICROPHONE.permissions + Access.ALERTS.permissions).toTypedArray())
            })
        }

        if (missing.isNotEmpty()) Notice(
            if (missing.size == 1) "One thing left to set up" else "${missing.size} things left to set up",
            missing.joinToString(", ") { it.title } + ".", "Set up", openAccess,
        )
        problem?.let { Notice("Something needs attention", it, "Dismiss") { AssistantState.problem.value = null } }

        val list = rememberLazyListState()
        LaunchedEffect(log.size, hearing) { if (log.isNotEmpty()) list.animateScrollToItem(log.size) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (log.isEmpty()) item { Examples() } else items(log) { Bubble(it.text, it.fromUser, it.sources) }
            item { if (hearing.isNotBlank()) Bubble("$hearing…", fromUser = true) }
        }

        var typed by rememberSaveable { mutableStateOf("") }
        fun submit() {
            val text = typed.trim()
            if (text.isEmpty()) return
            typed = ""
            if (!AssistantService.type(text)) scope.launch {
                app.assistant.speaker.prepare()
                app.assistant.respond(text)
                AssistantState.phase.value = Phase.OFF
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            OutlinedTextField(
                typed, { typed = it }, Modifier.weight(1f), placeholder = { Text("Or type a command") }, singleLine = true,
                shape = RoundedCornerShape(28.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { submit() }),
            )
            Button(::submit, enabled = typed.isNotBlank()) { Text("Send") }
        }
    }
}

@Composable
private fun Examples() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Everything you can say", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        (Examples.groups + ("With a Claude key" to listOf("How tall is Mount Everest?", "What's the weather in London?", "Write a birthday poem for Sam", "It's too dark in here"))).forEach { (title, lines) ->
            Text(title, Modifier.padding(top = 10.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            lines.forEach { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun Bubble(text: String, fromUser: Boolean, sources: List<Answers.Source> = emptyList()) {
    val colors = MaterialTheme.colorScheme
    val links = LocalUriHandler.current
    Box(Modifier.fillMaxWidth(), if (fromUser) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(20.dp)).background(if (fromUser) colors.primaryContainer else colors.surfaceContainerHigh)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(text, color = if (fromUser) colors.onPrimaryContainer else colors.onSurface)
            sources.forEach { source ->
                Text(
                    source.title, Modifier.clickable(role = Role.Button, onClickLabel = "Open source") { runCatching { links.openUri(source.url) } }.padding(vertical = 8.dp),
                    colors.primary, style = MaterialTheme.typography.bodyMedium, textDecoration = TextDecoration.Underline, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Notice(title: String, detail: String, action: String, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.secondaryContainer)) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick) { Text(action) }
        }
    }
}

@Composable
fun AccessScreen(store: Store, visit: Int, modifier: Modifier, refresh: () -> Unit) {
    val context = LocalContext.current
    var last by remember { mutableStateOf<Access?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // Android stops showing its question after two refusals, so go to the settings page instead.
        val access = last
        if (access != null && result.isNotEmpty() && result.values.none { it } && access.permissions.none { shouldExplain(context, it) }) open(context, access.settings(context))
        refresh()
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Title("What Nova may do", "Switch off anything you don't want. Nova will refuse those commands.")
        Power.entries.forEach { power ->
            var on by remember { mutableStateOf(store.isOn(power)) }
            Toggle(power.title, power.detail, on) { on = it; store.setOn(power, it) }
        }

        Title("What Android allows", "You stay in control of each one, and can take it back here at any time.")
        val granted = remember(visit) { Access.entries.associateWith { it.granted(context) } }
        Access.entries.forEach { access ->
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(access.title, style = MaterialTheme.typography.titleMedium)
                    Text(access.why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (granted[access] == true) TextButton({ open(context, access.settings(context)) }) { Text("On") }
                else FilledTonalButton({
                    last = access
                    if (access.permissions.isNotEmpty()) ask.launch(access.permissions.toTypedArray()) else open(context, access.settings(context))
                }) { Text("Turn on") }
            }
            HorizontalDivider()
        }
        Text(
            "If Screen control or Read notifications is greyed out, open App info, tap the three dots at the top, and choose Allow restricted settings. " +
                "Android asks for this extra step with apps installed outside the Play Store.",
            Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton({ open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }) { Text("Open App info") }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun OptionsScreen(store: Store, claude: Claude, modifier: Modifier) {
    val context = LocalContext.current
    Column(modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        ClaudeOptions(store, claude)

        Title("Wake phrase", "What you say to get Nova's attention.")
        var phrase by remember { mutableStateOf(store.wakePhrase) }
        Store.WAKE_PHRASES.forEach { option ->
            Row(
                Modifier.fillMaxWidth().selectable(option == phrase, role = Role.RadioButton) {
                    phrase = option
                    store.wakePhrase = option
                    if (AssistantService.running) AssistantService.send(context, AssistantService.RELOAD)
                }.padding(vertical = 12.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                RadioButton(option == phrase, null)
                Text(Store.written(option), style = MaterialTheme.typography.bodyLarge)
            }
        }

        Title("Safety", null)
        var confirms by remember { mutableStateOf(store.confirmsFirst) }
        Toggle("Ask before calls and texts", "Nova repeats it back and waits for a yes.", confirms) { confirms = it; store.confirmsFirst = it }
        var locked by remember { mutableStateOf(store.allowWhenLocked) }
        Toggle(
            "Allow private things on the lock screen",
            "Calls, texts, notifications, notes and reminders without unlocking. Anyone near your phone could use them, because Nova doesn't recognise voices.", locked,
        ) { locked = it; store.allowWhenLocked = it }

        Title("Battery", null)
        var pause by remember { mutableStateOf(store.pauseWhenScreenOff) }
        Toggle("Only listen while the screen is on", "Uses less battery, but Nova won't hear you with the screen off.", pause) { pause = it; store.pauseWhenScreenOff = it }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ClaudeOptions(store: Store, claude: Claude) {
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Title("Claude", "Answers the questions Nova can't. Nova sends Claude the words you said, never the sound. Your own Claude account pays for each answer.")

    var saved by remember { mutableStateOf(store.claudeKey.exists) }
    // Deliberately not saved with the screen's state, which Android may write to disk.
    var typed by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    if (saved) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(result ?: "Your Claude key is saved.", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        TextButton({ store.claudeKey.save(null); saved = false; result = null }) { Text("Remove") }
    } else {
        OutlinedTextField(
            typed, { typed = it; result = null }, Modifier.fillMaxWidth().padding(top = 4.dp), label = { Text("Claude API key") }, singleLine = true, enabled = !checking,
            supportingText = { Text(result ?: "It starts with sk-ant. It's kept encrypted on this phone.") }, isError = result != null,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        )
        Row(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
            Button({
                checking = true
                scope.launch {
                    val key = typed.trim()
                    result = withContext(Dispatchers.IO) { claude.check(key, store.claudeModel) }
                    if (result == null) {
                        store.claudeKey.save(key)
                        typed = ""
                        saved = true
                        result = "Your key works and is saved."
                    }
                    checking = false
                }
            }, enabled = typed.isNotBlank() && !checking) { Text(if (checking) "Checking…" else "Save key") }
            TextButton({ runCatching { links.openUri("https://platform.claude.com/settings/keys") } }) { Text("Get a key") }
        }
    }

    var ask by remember { mutableStateOf(store.askClaude) }
    Toggle("Ask Claude", "When Nova doesn't know, and you're on Wi-Fi or mobile data.", ask) { ask = it; store.askClaude = it }
    var search by remember { mutableStateOf(store.searchWeb) }
    Toggle("Let Claude search the web", "For weather, news and other things that change. Searches cost extra.", search) { search = it; store.searchWeb = it }
    var model by remember { mutableStateOf(store.claudeModel) }
    ClaudeModel.entries.forEach { option ->
        Row(
            Modifier.fillMaxWidth().selectable(option == model, role = Role.RadioButton) { model = option; store.claudeModel = option }.padding(vertical = 10.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            RadioButton(option == model, null)
            Column {
                Text(option.title, style = MaterialTheme.typography.bodyLarge)
                Text(option.detail, style = MaterialTheme.typography.bodyMedium, color = quiet)
            }
        }
    }
}

@Composable
private fun Title(text: String, detail: String?) {
    Column(Modifier.padding(top = 24.dp, bottom = 8.dp)) {
        Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).padding(vertical = 10.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, null)
    }
}

private fun open(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }.onFailure { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
}

private fun shouldExplain(context: Context, permission: String) = (context as? MainActivity)?.shouldShowRequestPermissionRationale(permission) ?: true
