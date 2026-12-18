package app.notulist.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface Screen {
    data object Home : Screen
    data object Settings : Screen
    data object Guide : Screen
    data class Meeting(val id: String) : Screen
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Store.recoverStale(RecorderService.state.value.meetingId, ProcessingService.state.value.meetingId)
        val startId = RecorderService.state.value.meetingId ?: ProcessingService.state.value.meetingId
        // eerste start (nog geen vergaderingen): de gids "Eerste stappen"; wie al vergaderingen heeft, krijgt hem niet ongevraagd
        val firstStart = !Settings.guideShown && startId == null && Store.list().isEmpty()
        if (!Settings.guideShown) { Settings.guideShown = true; if (firstStart) Log.write("eerste start: gids getoond") }
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(
                colorScheme = if (dark) darkColorScheme(primary = Color(0xFF9FC5E8))
                else lightColorScheme(primary = Color(0xFF1F4E79), secondary = Color(0xFF3D6E9E)),
            ) {
                var screen by remember {
                    mutableStateOf<Screen>(if (startId != null) Screen.Meeting(startId) else if (firstStart) Screen.Guide else Screen.Home)
                }
                BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }
                when (val s = screen) {
                    Screen.Home -> HomeScreen(open = { screen = it })
                    Screen.Settings -> SettingsScreen(back = { screen = Screen.Home }, guide = { screen = Screen.Guide })
                    Screen.Guide -> GuideScreen(back = { screen = Screen.Home })
                    is Screen.Meeting -> MeetingScreen(s.id, back = { screen = Screen.Home })
                }
            }
        }
    }
}

fun statusText(m: Meeting) = when (m.status) {
    Meeting.STATUS_NEW -> "nog niet opgenomen"
    Meeting.STATUS_RECORDING -> "opname loopt"
    Meeting.STATUS_RECORDED -> "opgenomen, nog niet verwerkt"
    Meeting.STATUS_PROCESSING -> "wordt verwerkt"
    Meeting.STATUS_DONE -> "samenvatting klaar"
    Meeting.STATUS_FAILED -> "verwerken mislukt"
    else -> m.status
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(open: (Screen) -> Unit) {
    val version by Store.version.collectAsState()
    val meetings = remember(version) { Store.list() }
    val scope = rememberCoroutineScope()
    // controle bij het opstarten (zoals Health in de Windows-versie): bestaan de gekozen modellen nog bij Google?
    var missing by remember { mutableStateOf(ModelCheck.result) }
    LaunchedEffect(Unit) {
        if (ModelCheck.result == null && Settings.hasKey) missing = withContext(Dispatchers.IO) { ModelCheck.run() }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Notulist") },
                actions = { IconButton(onClick = { open(Screen.Settings) }) { Icon(Icons.Default.Settings, "Instellingen") } },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    scope.launch {
                        val now = SimpleDateFormat("dd-MM-yyyy HH:mm", Locale.ROOT).format(Date())
                        val m = withContext(Dispatchers.IO) {
                            Store.create("Vergadering $now").let { m ->
                                m.copy(participants = Settings.lastParticipants, glossary = Settings.lastGlossary).also { Store.save(it) }
                            }
                        }
                        open(Screen.Meeting(m.id))
                    }
                },
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("Nieuwe vergadering") },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!Settings.hasKey) item {
                Card(
                    Modifier.fillMaxWidth().clickable { open(Screen.Settings) },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                ) {
                    Text(
                        "Vul eerst je Gemini API-sleutel in bij Instellingen (tik hier).",
                        Modifier.padding(16.dp),
                    )
                }
            }
            missing?.let { list ->
                items(list, key = { "model-" + it.role }) { p ->
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Het Gemini-model ${p.model} (${p.role}) bestaat niet meer bij Google." +
                                    (p.replacement?.let { " Voorstel: $it." } ?: " Kies een ander model bij Instellingen."),
                            )
                            p.replacement?.let { alt ->
                                Button(onClick = {
                                    if (p.role == "transcriptie") Settings.transcribeModel = alt else Settings.summaryModel = alt
                                    Log.write("model ${p.model} (${p.role}) vervangen door $alt")
                                    missing = list - p
                                }) { Text("$alt gebruiken") }
                            }
                        }
                    }
                }
            }
            if (meetings.isEmpty()) item {
                Text(
                    "Nog geen vergaderingen. Tik op \"Nieuwe vergadering\" om op te nemen. Achteraf maakt Notulist met " +
                        "Google Gemini een transcriptie en een samenvatting; foto's van dia's of een whiteboard worden mee verwerkt.",
                    Modifier.padding(vertical = 24.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            items(meetings, key = { it.id }) { m ->
                Card(Modifier.fillMaxWidth().clickable { open(Screen.Meeting(m.id)) }) {
                    Column(Modifier.padding(16.dp)) {
                        Text(m.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${m.dateText} · ${Prompts.fmt(m.seconds)} · ${statusText(m)}" +
                                if (m.photos.isNotEmpty()) " · ${m.photos.size} foto('s)" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item { Spacer(Modifier.padding(40.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPicker(label: String, value: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(
            value = value, onValueChange = {}, readOnly = true, label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Settings.MODELS.forEach { m ->
                DropdownMenuItem(text = { Text(m) }, onClick = { onChange(m); open = false })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(back: () -> Unit, guide: () -> Unit = {}) {
    val ctx = LocalContext.current
    var strict by remember { mutableStateOf(Settings.actionsStrict) }
    var key by remember { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(Settings.hasKey) }
    var check by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var tModel by remember { mutableStateOf(Settings.transcribeModel) }
    var sModel by remember { mutableStateOf(Settings.summaryModel) }
    var showLog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Instellingen") },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Terug") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Gemini API-sleutel", style = MaterialTheme.typography.titleMedium)
            Text(
                if (hasKey) "Er is een sleutel opgeslagen (versleuteld op dit toestel). Vul hieronder een nieuwe in om hem te vervangen."
                else "Maak een sleutel op aistudio.google.com/apikey en plak hem hieronder.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = key, onValueChange = { key = it }, singleLine = true,
                label = { Text(if (hasKey) "Nieuwe sleutel" else "Sleutel") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = !busy && (key.isNotBlank() || hasKey), onClick = {
                    busy = true; check = "Bezig met nakijken…"
                    scope.launch {
                        if (key.isNotBlank()) { Settings.geminiKey = key; key = ""; hasKey = true; Log.write("Gemini-sleutel opgeslagen") }
                        val k = Settings.geminiKey
                        check = if (k == null) "⚠ geen sleutel" else withContext(Dispatchers.IO) {
                            val sample = ctx.assets.open("proefzin.wav").use { it.readBytes() }
                            ModelCheck.full(k, sample).joinToString("\n")
                        }
                        busy = false
                    }
                }) { Text(if (key.isNotBlank()) "Opslaan en testen" else "Testen") }
                if (hasKey) OutlinedButton(onClick = { Settings.geminiKey = null; hasKey = false; check = "Sleutel verwijderd." }) {
                    Text("Verwijderen")
                }
            }
            if (check != "") Text(check)

            Text("Modellen", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
            ModelPicker("Transcriptie", tModel) { tModel = it; Settings.transcribeModel = it }
            ModelPicker("Samenvatting", sModel) { sModel = it; Settings.summaryModel = it }
            Text(
                "Standaard ${Settings.DEFAULT_MODEL}, zoals de Windows-versie. Testen kijkt ook na of de gekozen modellen nog bestaan " +
                    "en laat een kort proefzinnetje uitschrijven.",
                style = MaterialTheme.typography.bodySmall,
            )

            Text("Samenvatting", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Actiepunten alleen bij een concrete afspraak of opdracht", Modifier.weight(1f))
                Switch(checked = strict, onCheckedChange = { strict = it; Settings.actionsStrict = it; Log.write("actiepunten alleen bij een concrete afspraak: $it") })
            }
            Text(
                "Aan: alleen wat iemand echt op zich nam of toegewezen kreeg; ideeën, wensen en \"we zouden eens moeten\" worden geen " +
                    "actiepunt. Uit (standaard): alle toezeggingen en voorstellen tot actie, ook kleine.",
                style = MaterialTheme.typography.bodySmall,
            )

            Text("Over", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
            Text(
                "Beperkte Android-versie van Notulist: opnemen, transcriberen en samenvatten, met foto's. De opname blijft op dit " +
                    "toestel; voor de verwerking gaan de audio, de foto's en de tekst naar Google Gemini.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = guide) { Text("Eerste stappen") }
                OutlinedButton(onClick = { showLog = true }) { Text("Logboek tonen") }
            }
        }
    }
    if (showLog) {
        val text = remember { Log.read() }
        AlertDialog(
            onDismissRequest = { showLog = false },
            confirmButton = { TextButton(onClick = { showLog = false }) { Text("Sluiten") } },
            title = { Text("Logboek") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            },
        )
    }
}

@Composable
fun Gap() = Spacer(Modifier.width(8.dp))

/** Gids "Eerste stappen" (assets/starten.md): bij de eerste start en via Instellingen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideScreen(back: () -> Unit) {
    val ctx = LocalContext.current
    val md = remember { ctx.assets.open("starten.md").bufferedReader(Charsets.UTF_8).use { it.readText() } }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Eerste stappen") },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Terug") } },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState())) {
            MarkdownView(md)
            Button(onClick = back, modifier = Modifier.padding(top = 16.dp, bottom = 32.dp)) { Text("Aan de slag") }
        }
    }
}
