package app.notulist.android

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeetingScreen(id: String, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val version by Store.version.collectAsState()
    val rec by RecorderService.state.collectAsState()
    val proc by ProcessingService.state.collectAsState()
    val live by LiveTranscriber.state.collectAsState()
    val m = remember(version) { Store.load(id) } ?: run {
        androidx.compose.runtime.LaunchedEffect(Unit) { back() }
        return
    }

    var title by remember { mutableStateOf(m.title) }
    var participants by remember { mutableStateOf(m.participants) }
    var glossary by remember { mutableStateOf(m.glossary) }
    var notes by remember { mutableStateOf(m.notes) }
    fun saveFields() {
        Store.update(id) { it.copy(title = title.trim().ifEmpty { it.title }, participants = participants, glossary = glossary, notes = notes) }
        Settings.lastParticipants = participants
        Settings.lastGlossary = glossary
    }
    DisposableEffect(id) { onDispose { if (Store.dir(id).exists()) saveFields() } }

    val recordingHere = rec.running && rec.meetingId == id
    val recordingElsewhere = rec.running && rec.meetingId != id
    val processingHere = proc.meetingId == id
    val hasAudio = remember(version, rec.running) { Store.segments(id).isNotEmpty() }
    val summary = remember(version) { Store.text(id, "samenvatting.md") }
    val transcript = remember(version) { Store.text(id, "transcriptie.md") }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmRedo by remember { mutableStateOf(false) }
    var outdated by remember { mutableIntStateOf(0) }
    var liveOn by remember { mutableStateOf(Settings.liveTranscribe) }
    var bigPhoto by remember { mutableStateOf<Photo?>(null) }
    var tab by remember { mutableIntStateOf(0) }

    // tijdens de opname: gewijzigde namen meteen bewaren, zodat het volgende stuk ze gebruikt
    if (recordingHere) androidx.compose.runtime.LaunchedEffect(participants, glossary) {
        delay(1500)
        if (participants != m.participants || glossary != m.glossary) saveFields()
    }

    // toestemmingen
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.RECORD_AUDIO] == true) { saveFields(); RecorderService.start(ctx, id) }
        else Toast.makeText(ctx, "Zonder toestemming voor de microfoon kan Notulist niet opnemen.", Toast.LENGTH_LONG).show()
    }
    fun startRecording() {
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        ) { saveFields(); RecorderService.start(ctx, id) } else permLauncher.launch(perms.toTypedArray())
    }

    // foto's
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    var cameraAt by remember { mutableStateOf<Int?>(null) }
    fun addPhotos(uris: List<Uri>, at: Int?) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { uris.count { Photos.add(ctx, id, it, at) } }
            if (ok < uris.size) Toast.makeText(ctx, "${uris.size - ok} foto('s) konden niet toegevoegd worden.", Toast.LENGTH_LONG).show()
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) cameraUri?.let { addPhotos(listOf(it), cameraAt) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(30)) { uris ->
        if (uris.isNotEmpty()) addPhotos(uris, RecorderService.position(id))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(m.title, maxLines = 1) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Terug") } },
                actions = {
                    if (summary.isNotBlank()) ShareMenu(m, summary, "samenvatting") { open -> IconButton(onClick = open) { Icon(Icons.Default.Share, "Delen") } }
                    IconButton(enabled = !recordingHere && !processingHere, onClick = { confirmDelete = true }) {
                        Icon(Icons.Default.Delete, "Verwijderen")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // --- gegevens
            OutlinedTextField(title, { title = it }, label = { Text("Titel") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                participants, { participants = it }, label = { Text("Deelnemers (met komma's)") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                glossary, { glossary = it }, label = { Text("Woordenlijst: namen en vaktermen (met komma's)") },
                modifier = Modifier.fillMaxWidth(),
            )

            // --- opname
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            Prompts.fmt(if (recordingHere) rec.seconds else m.seconds),
                            style = MaterialTheme.typography.displaySmall,
                            modifier = Modifier.weight(1f),
                        )
                        if (recordingHere) Text(if (rec.paused) "gepauzeerd" else "● opname", color = MaterialTheme.colorScheme.error)
                    }
                    if (recordingHere) LinearProgressIndicator(
                        progress = { if (rec.paused) 0f else rec.level }, modifier = Modifier.fillMaxWidth().height(8.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!recordingHere) {
                            Button(
                                enabled = !recordingElsewhere && !processingHere,
                                onClick = { startRecording() },
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            ) {
                                Icon(Icons.Default.Mic, null); Gap()
                                Text(if (hasAudio) "Verder opnemen" else "Opname starten")
                            }
                        } else {
                            FilledTonalButton(onClick = { RecorderService.setPaused(!rec.paused) }) {
                                Icon(if (rec.paused) Icons.Default.PlayArrow else Icons.Default.Pause, null); Gap()
                                Text(if (rec.paused) "Hervatten" else "Pauze")
                            }
                            Button(onClick = { RecorderService.stop(ctx) }) {
                                Icon(Icons.Default.Stop, null); Gap(); Text("Stoppen")
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Al transcriberen tijdens de opname", Modifier.weight(1f))
                        Switch(checked = liveOn, enabled = Settings.hasKey, onCheckedChange = {
                            liveOn = it; Settings.liveTranscribe = it; Log.write("transcriberen tijdens de opname: $it")
                        })
                    }
                    if (liveOn) Text(
                        if (recordingHere && live.meetingId == id && live.message != "") "⚠ ${live.message}"
                        else if (recordingHere && live.meetingId == id && live.done > 0)
                            if (live.done == 1) "1 stuk van 3 minuten is al uitgeschreven." else "${live.done} stukken van 3 minuten zijn al uitgeschreven."
                        else "Elk stuk van 3 minuten gaat al tijdens de vergadering naar Google Gemini (ongeveer 150 MB per uur). Vul de deelnemers vooraf in.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (recordingElsewhere) Text("Er loopt al een opname in een andere vergadering.", style = MaterialTheme.typography.bodySmall)
                    if (rec.error != "" && !rec.running) Text("⚠ ${rec.error}", color = MaterialTheme.colorScheme.error)
                    if (recordingHere && rec.warning != "") Text("⚠ ${rec.warning}", color = MaterialTheme.colorScheme.error)
                    if (recordingHere) Text(
                        "De opname loopt door met het scherm uit. Foto's die je nu toevoegt, krijgen het tijdstip in de opname mee.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            // --- foto's
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Foto's (bv. dia's van een presentatie)", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            val f = Photos.cameraTarget(ctx)
                            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                            cameraUri = uri
                            cameraAt = RecorderService.position(id)
                            try { camera.launch(uri) } catch (e: Exception) {
                                Toast.makeText(ctx, "Geen camera-app gevonden.", Toast.LENGTH_LONG).show()
                            }
                        }) { Icon(Icons.Default.PhotoCamera, null); Gap(); Text("Foto nemen") }
                        OutlinedButton(onClick = {
                            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }) { Icon(Icons.Default.AddPhotoAlternate, null); Gap(); Text("Kiezen") }
                    }
                    if (m.photos.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(m.photos, key = { it.file }) { p ->
                            Box {
                                Thumb(File(Store.dir(id), p.file), Modifier.size(96.dp).clickable { bigPhoto = p })
                                IconButton(onClick = { Photos.remove(id, p) }, modifier = Modifier.align(Alignment.TopEnd).size(28.dp)) {
                                    Icon(Icons.Default.Close, "Weghalen", tint = MaterialTheme.colorScheme.error)
                                }
                                p.atSec?.let {
                                    Text(Prompts.fmt(it), style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.BottomStart).padding(4.dp))
                                }
                            }
                        }
                    }
                    if (summary.isNotBlank() && m.photos.isNotEmpty())
                        Text("Foto's achteraf toegevoegd? Kies \"Opnieuw samenvatten\".", style = MaterialTheme.typography.bodySmall)
                }
            }

            OutlinedTextField(
                notes, { notes = it }, label = { Text("Eigen notities (gaan mee naar de samenvatting)") },
                minLines = 3, modifier = Modifier.fillMaxWidth(),
            )

            // --- verwerken
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (processingHere) {
                        Text(proc.step)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Je mag de app verlaten; je krijgt een melding als het klaar is.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        val canProcess = hasAudio && !recordingHere && proc.meetingId == null
                        if (summary.isBlank()) {
                            Button(enabled = canProcess && Settings.hasKey, onClick = {
                                saveFields()
                                // al uitgeschreven tijdens de opname, met andere deelnemers of een andere woordenlijst?
                                outdated = Store.load(id)?.let { Processor.outdated(Store.dir(id), it) } ?: 0
                                if (outdated == 0) ProcessingService.start(ctx, id)
                            }) {

                                Text("Transcriberen en samenvatten")
                            }
                        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = canProcess, onClick = { saveFields(); ProcessingService.start(ctx, id, summaryOnly = true) }) {
                                Text("Opnieuw samenvatten")
                            }
                            OutlinedButton(enabled = canProcess, onClick = { confirmRedo = true }) { Text("Alles opnieuw") }
                        }
                        if (!Settings.hasKey) Text("Vul eerst je Gemini-sleutel in bij Instellingen.", style = MaterialTheme.typography.bodySmall)
                        if (!hasAudio) Text("Neem eerst iets op.", style = MaterialTheme.typography.bodySmall)
                        if (proc.meetingId != null && !processingHere) Text("Er wordt al een andere vergadering verwerkt.", style = MaterialTheme.typography.bodySmall)
                        if (m.status == Meeting.STATUS_FAILED && m.error != "") Text("⚠ ${m.error}", color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            // --- resultaat
            if (summary.isNotBlank() || transcript.isNotBlank()) {
                TabRow(selectedTabIndex = tab) {
                    Tab(tab == 0, { tab = 0 }, text = { Text("Samenvatting") })
                    Tab(tab == 1, { tab = 1 }, text = { Text("Transcriptie") })
                }
                val shown = if (tab == 0) summary else transcript
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { copy(ctx, shown) }) { Icon(Icons.Default.ContentCopy, null); Gap(); Text("Kopiëren") }
                    if (shown.isNotBlank()) ShareMenu(m, shown, if (tab == 0) "samenvatting" else "transcriptie") { open ->
                        TextButton(onClick = open) { Icon(Icons.Default.Share, null); Gap(); Text("Delen") }
                    }
                }
                MarkdownView(shown.ifBlank { "(nog niet beschikbaar)" }, Modifier.padding(bottom = 32.dp))
            }
        }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Vergadering verwijderen?") },
        text = { Text("De opname, de foto's, de transcriptie en de samenvatting worden definitief verwijderd van dit toestel.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; Store.delete(id); File(ctx.cacheDir, NotulistApp.SHARE_DIR).deleteRecursively(); back() }) { Text("Verwijderen") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Annuleren") } },
    )
    if (confirmRedo) AlertDialog(
        onDismissRequest = { confirmRedo = false },
        title = { Text("Alles opnieuw?") },
        text = { Text("De transcriptie wordt opnieuw gemaakt (bv. na het aanpassen van de deelnemers of de woordenlijst), daarna de samenvatting.") },
        confirmButton = {
            TextButton(onClick = {
                confirmRedo = false
                saveFields()
                ProcessingService.start(ctx, id, redo = true)
            }) { Text("Opnieuw") }
        },
        dismissButton = { TextButton(onClick = { confirmRedo = false }) { Text("Annuleren") } },
    )
    if (outdated > 0) AlertDialog(
        onDismissRequest = { outdated = 0 },
        title = { Text("Deelnemers of woordenlijst gewijzigd") },
        text = {
            Text(
                (if (outdated == 1) "1 stuk is al uitgeschreven" else "$outdated stukken zijn al uitgeschreven") +
                    " met de vorige namen. Alles opnieuw uitschrijven is nauwkeuriger, maar duurt langer en wordt opnieuw aangerekend.",
            )
        },
        confirmButton = { TextButton(onClick = { outdated = 0; ProcessingService.start(ctx, id, redo = true) }) { Text("Alles opnieuw") } },
        dismissButton = { TextButton(onClick = { outdated = 0; ProcessingService.start(ctx, id) }) { Text("Zo laten") } },
    )
    bigPhoto?.let { p ->
        AlertDialog(
            onDismissRequest = { bigPhoto = null },
            confirmButton = { TextButton(onClick = { bigPhoto = null }) { Text("Sluiten") } },
            text = { Thumb(File(Store.dir(id), p.file), Modifier.fillMaxWidth(), max = 1600, crop = false) },
        )
    }
}

@Composable
fun Thumb(file: File, modifier: Modifier, max: Int = 300, crop: Boolean = true) {
    val img by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            try {
                val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, b)
                var s = 1
                while (maxOf(b.outWidth, b.outHeight) / (s * 2) >= max) s *= 2
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
            } catch (_: Exception) { null }
        }
    }
    img?.let { Image(it, null, modifier, contentScale = if (crop) ContentScale.Crop else ContentScale.Fit) }
        ?: Box(modifier)
}

fun copy(ctx: Context, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Notulist", text))
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(ctx, "Gekopieerd", Toast.LENGTH_SHORT).show()
}

/** Delen als tekst of als Word-bestand; [button] krijgt de actie om het menu te openen. */
@Composable
fun ShareMenu(m: Meeting, text: String, kind: String, button: @Composable (() -> Unit) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    Box {
        button { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Als tekst") }, onClick = { open = false; share(ctx, m, text) })
            DropdownMenuItem(text = { Text("Als Word-bestand") }, onClick = {
                open = false
                scope.launch {
                    try { shareWord(ctx, m, text, kind) } catch (e: Exception) {
                        Log.crash("Word-bestand delen", e)
                        Toast.makeText(ctx, "Het Word-bestand kon niet gemaakt worden.", Toast.LENGTH_LONG).show()
                    }
                }
            })
        }
    }
}

/** Het bestand staat enkel in de cache en verdwijnt bij de volgende start van de app of als een vergadering verwijderd wordt. */
suspend fun shareWord(ctx: Context, m: Meeting, text: String, kind: String) {
    val f = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, NotulistApp.SHARE_DIR).apply { mkdirs() }
        val people = Prompts.names(m.participants)
        val sub = m.dateText + if (people.isEmpty()) "" else " · " + people.joinToString(", ")
        // de transcriptie begint zelf al met een titel en de datum
        val bytes = if (kind == "transcriptie") Docx.build(text) else Docx.build(text, m.title, sub)
        File(dir, "${Docx.fileName(m.title)} - $kind.docx").apply { writeBytes(bytes) }
    }
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
    val i = Intent(Intent.ACTION_SEND)
        .setType("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        .putExtra(Intent.EXTRA_SUBJECT, m.title)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = ClipData.newRawUri(f.name, uri)       // zo geldt de leestoestemming ook voor de gekozen app
    ctx.startActivity(Intent.createChooser(i, "Delen"))
}

fun share(ctx: Context, m: Meeting, text: String) {
    val i = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, m.title)
        .putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(i, "Delen"))
}
