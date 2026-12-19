package studio.fletch.clipper.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.launch
import studio.fletch.clipper.engine.*
import studio.fletch.clipper.network.ApiTester
import studio.fletch.clipper.vault.KeyVault

private val BgDark = Color(0xFF0D0D12)
private val CardDark = Color(0xFF171722)
private val FieldDark = Color(0xFF1F1F2E)
private val Violet = Color(0xFF8B5CF6)
private val Emerald = Color(0xFF10B981)
private val Amber = Color(0xFFF59E0B)
private val Rose = Color(0xFFF43F5E)
private val Muted = Color(0xFFA1A1B5)

@Composable
fun FletchApp(sharedUrl: String, onClearSharedUrl: () -> Unit) {
    val context = LocalContext.current
    val vault = remember { KeyVault(context) }

    var activeTab by remember { mutableIntStateOf(0) }
    var groqKey by remember { mutableStateOf(vault.getGroqKey()) }
    var geminiKey by remember { mutableStateOf(vault.getGeminiKey()) }
    var videoUrl by remember { mutableStateOf(sharedUrl) }
    var analysisResult by remember { mutableStateOf<AnalysisResult?>(null) }

    LaunchedEffect(sharedUrl) {
        if (sharedUrl.isNotBlank()) {
            videoUrl = sharedUrl
            activeTab = 0
            onClearSharedUrl()
        }
    }

    val keysCount = (if (groqKey.isNotBlank()) 1 else 0) + (if (geminiKey.isNotBlank()) 1 else 0)

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Violet,
            background = BgDark,
            surface = CardDark,
            onPrimary = Color.White,
            onBackground = Color.White,
            onSurface = Color.White
        )
    ) {
        Scaffold(
            containerColor = BgDark,
            bottomBar = {
                NavigationBar(containerColor = CardDark) {
                    NavigationBarItem(
                        selected = activeTab == 0,
                        onClick = { activeTab = 0 },
                        icon = { Icon(Icons.Rounded.PlayArrow, contentDescription = "Clip") },
                        label = { Text("Clip") }
                    )
                    NavigationBarItem(
                        selected = activeTab == 1,
                        onClick = { activeTab = 1 },
                        icon = { Icon(Icons.Rounded.CheckCircle, contentDescription = "Clips") },
                        label = { Text("Clips") }
                    )
                    NavigationBarItem(
                        selected = activeTab == 2,
                        onClick = { activeTab = 2 },
                        icon = { Icon(Icons.Rounded.Lock, contentDescription = "Vault") },
                        label = { Text("Vault ($keysCount/2)") }
                    )
                }
            }
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(BgDark)
                    .padding(padding)
            ) {
                when (activeTab) {
                    0 -> ClipStudioTab(
                        videoUrl = videoUrl,
                        onUrlChange = { videoUrl = it },
                        groqKey = groqKey,
                        geminiKey = geminiKey,
                        keysCount = keysCount,
                        analysisResult = analysisResult,
                        onAnalysisComplete = { analysisResult = it },
                        onOpenVault = { activeTab = 2 }
                    )
                    1 -> ClipsLibraryTab(analysisResult)
                    2 -> KeyVaultTab(
                        groqKey = groqKey,
                        geminiKey = geminiKey,
                        onSaveKeys = { g, m ->
                            vault.saveGroqKey(g)
                            vault.saveGeminiKey(m)
                            groqKey = vault.getGroqKey()
                            geminiKey = vault.getGeminiKey()
                        },
                        onClearAll = {
                            vault.clearAll()
                            groqKey = ""
                            geminiKey = ""
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ClipStudioTab(
    videoUrl: String,
    onUrlChange: (String) -> Unit,
    groqKey: String,
    geminiKey: String,
    keysCount: Int,
    analysisResult: AnalysisResult?,
    onAnalysisComplete: (AnalysisResult) -> Unit,
    onOpenVault: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var brief by remember { mutableStateOf("") }
    var formatMode by remember { mutableStateOf("center") }
    var clipCount by remember { mutableIntStateOf(3) }

    var running by remember { mutableStateOf(false) }
    var stageLabel by remember { mutableStateOf("") }
    var stageProgress by remember { mutableFloatStateOf(0f) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var copiedNotice by remember { mutableStateOf<String?>(null) }

    val keysReady = groqKey.isNotBlank() && geminiKey.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("FLETCH STUDIO · v0.3", color = Violet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text("Auto Clipper", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
            }
            Surface(
                color = if (keysReady) Emerald.copy(alpha = 0.16f) else Rose.copy(alpha = 0.16f),
                shape = RoundedCornerShape(99.dp),
                modifier = Modifier.clickable { onOpenVault() }
            ) {
                Text(
                    text = if (keysReady) "Vault 2/2 Ready" else "Vault $keysCount/2 →",
                    color = if (keysReady) Emerald else Rose,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("SOURCE VIDEO URL", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    TextButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            val found = Regex("https?://\\S+").find(clip)?.value ?: clip.trim()
                            if (found.isNotBlank()) onUrlChange(found)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text("Paste Link", color = Violet, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                OutlinedTextField(
                    value = videoUrl,
                    onValueChange = onUrlChange,
                    placeholder = { Text("https://youtube.com/watch?v=... (or Share from YouTube)", color = Muted, fontSize = 13.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = FieldDark,
                        unfocusedContainerColor = FieldDark,
                        focusedBorderColor = Violet,
                        unfocusedBorderColor = Color.Transparent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Text("CAMPAIGN BRIEF (OPTIONAL)", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = brief,
                    onValueChange = { brief = it },
                    placeholder = { Text("e.g. Funny rage moments, 25-45s, punchy hook in first 2s", color = Muted, fontSize = 13.sp) },
                    minLines = 2,
                    maxLines = 3,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = FieldDark,
                        unfocusedContainerColor = FieldDark,
                        focusedBorderColor = Violet,
                        unfocusedBorderColor = Color.Transparent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("OUTPUT PRESET", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = formatMode == "center", onClick = { formatMode = "center" }, label = { Text("9:16 Center") })
                    FilterChip(selected = formatMode == "split", onClick = { formatMode = "split" }, label = { Text("Split Screen") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = clipCount == 3, onClick = { clipCount = 3 }, label = { Text("Top 3 Clips") })
                    FilterChip(selected = clipCount == 5, onClick = { clipCount = 5 }, label = { Text("Top 5 Clips") })
                }
            }
        }

        Button(
            enabled = !running,
            onClick = {
                errorMsg = null
                copiedNotice = null
                when {
                    !keysReady -> {
                        errorMsg = "Add both Groq and Gemini keys in the Vault tab first."
                        return@Button
                    }
                    videoUrl.isBlank() -> {
                        errorMsg = "Paste a YouTube link (or use Share → Fletch from YouTube)."
                        return@Button
                    }
                }
                scope.launch {
                    running = true
                    try {
                        stageProgress = 0.15f
                        stageLabel = "1/4 Reading video metadata & YouTube replay heatmap..."
                        val meta = YtDlpService.fetchMetadata(context, videoUrl)

                        stageProgress = 0.40f
                        stageLabel = "2/4 Pulling lightweight audio track (${meta.title.take(28)})..."
                        val audioFile = YtDlpService.downloadAudio(context, videoUrl)

                        stageProgress = 0.68f
                        val mb = String.format(Locale.US, "%.1f", audioFile.length() / (1024.0 * 1024.0))
                        stageLabel = "3/4 Transcribing ${mb}MB audio via Groq Whisper..."
                        val transcript = GroqWhisperClient.transcribe(groqKey, audioFile)

                        stageProgress = 0.88f
                        stageLabel = "4/4 Scoring top $clipCount viral hooks via Gemini..."
                        val (modelUsed, hooks) = HookScorerClient.rankHooks(
                            geminiKey = geminiKey,
                            groqKey = groqKey,
                            meta = meta,
                            transcript = transcript,
                            brief = brief,
                            clipCount = clipCount
                        )

                        stageProgress = 1f
                        onAnalysisComplete(
                            AnalysisResult(
                                videoTitle = meta.title,
                                durationSec = meta.durationSec,
                                videoUrl = videoUrl.trim(),
                                heatmapPeaksCount = meta.heatmapPeaks.size,
                                wordCount = transcript.words.size,
                                modelUsed = modelUsed,
                                hooks = hooks,
                                transcript = transcript
                            )
                        )
                    } catch (t: Throwable) {
                        errorMsg = t.message ?: t.javaClass.simpleName
                    } finally {
                        running = false
                    }
                }
            },
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Violet),
            modifier = Modifier.fillMaxWidth().height(54.dp)
        ) {
            Text(if (running) "Analyzing Video..." else "Find Viral Hooks", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }

        if (running) {
            Card(
                colors = CardDefaults.cardColors(containerColor = FieldDark),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stageLabel, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    LinearProgressIndicator(
                        progress = { stageProgress },
                        color = Violet,
                        trackColor = CardDark,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        errorMsg?.let { err ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Rose.copy(alpha = 0.14f)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(err, color = Rose, fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.padding(14.dp))
            }
        }

        copiedNotice?.let { notice ->
            Text(notice, color = Emerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }

        analysisResult?.let { result ->
            Card(
                colors = CardDefaults.cardColors(containerColor = CardDark),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("SCANNED SOURCE", color = Emerald, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text(result.videoTitle, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "${formatSec(result.durationSec)} · ${result.wordCount} timed words · ${result.heatmapPeaksCount} replay spikes · ${result.modelUsed}",
                        color = Muted,
                        fontSize = 12.sp
                    )
                }
            }

            result.hooks.forEach { hook ->
                val clipLen = (hook.endSec - hook.startSec).toInt().coerceAtLeast(1)
                val badgeColor = when {
                    hook.viralScore >= 85 -> Emerald
                    hook.viralScore >= 70 -> Amber
                    else -> Muted
                }
                Card(
                    colors = CardDefaults.cardColors(containerColor = CardDark),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "#${hook.rank} · ${formatSec(hook.startSec)} → ${formatSec(hook.endSec)} (${clipLen}s)",
                                color = Violet,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Surface(color = badgeColor.copy(alpha = 0.16f), shape = RoundedCornerShape(99.dp)) {
                                Text(
                                    "${hook.viralScore}/100",
                                    color = badgeColor,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Text(hook.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)

                        if (hook.hookLine.isNotBlank()) {
                            Surface(color = FieldDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "\"${hook.hookLine}\"",
                                    color = Color(0xFFE2E2F0),
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        if (hook.reason.isNotBlank()) {
                            Text(hook.reason, color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val text = "${hook.title} | ${formatSec(hook.startSec)}-${formatSec(hook.endSec)} | ${result.videoUrl}"
                                cm.setPrimaryClip(ClipData.newPlainText("Fletch Hook", text))
                                copiedNotice = "Copied #${hook.rank} timestamps to clipboard."
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Copy Timestamps", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClipsLibraryTab(analysisResult: AnalysisResult?) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("EXPORTS · MOVIES/FLETCH", color = Violet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (analysisResult != null) "${analysisResult.hooks.size} hooks ready for v0.4 GPU Export"
                    else "No exported clips yet",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "v0.4 adds Media3 hardware rendering so each ranked hook exports directly into Movies/Fletch/ as a 9:16 vertical MP4 with burned-in captions.",
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            }
        }
    }
}

@Composable
private fun KeyVaultTab(
    groqKey: String,
    geminiKey: String,
    onSaveKeys: (String, String) -> Unit,
    onClearAll: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var groqInput by remember(groqKey) { mutableStateOf(groqKey) }
    var geminiInput by remember(geminiKey) { mutableStateOf(geminiKey) }
    var showKeys by remember { mutableStateOf(false) }

    var groqStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var geminiStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testingGroq by remember { mutableStateOf(false) }
    var testingGemini by remember { mutableStateOf(false) }
    var saveBanner by remember { mutableStateOf<String?>(null) }
    var updatingYtDlp by remember { mutableStateOf(false) }
    var ytDlpStatus by remember { mutableStateOf<String?>(null) }

    val visual = if (showKeys) VisualTransformation.None else PasswordVisualTransformation()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column {
            Text("LOCAL KEYSTORE · AES-256-GCM", color = Violet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text("API Key Vault", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Encrypted on this phone only. Never synced to GitHub or external servers.",
                color = Muted,
                fontSize = 13.sp
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("GROQ API KEY (WHISPER)", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    TextButton(
                        onClick = { showKeys = !showKeys },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text(if (showKeys) "Hide" else "Show", color = Violet, fontSize = 12.sp)
                    }
                }

                OutlinedTextField(
                    value = groqInput,
                    onValueChange = { groqInput = it; groqStatus = null },
                    placeholder = { Text("gsk_...", color = Muted) },
                    visualTransformation = visual,
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = FieldDark,
                        unfocusedContainerColor = FieldDark,
                        focusedBorderColor = Violet,
                        unfocusedBorderColor = Color.Transparent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                testingGroq = true
                                groqStatus = ApiTester.testGroqKey(groqInput)
                                testingGroq = false
                            }
                        },
                        enabled = !testingGroq,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(if (testingGroq) "Testing..." else "Test Groq")
                    }
                    groqStatus?.let { (ok, msg) ->
                        Text(msg, color = if (ok) Emerald else Rose, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                HorizontalDivider(color = FieldDark)

                Text("GEMINI API KEY (HOOK SCORING)", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = geminiInput,
                    onValueChange = { geminiInput = it; geminiStatus = null },
                    placeholder = { Text("AIza...", color = Muted) },
                    visualTransformation = visual,
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = FieldDark,
                        unfocusedContainerColor = FieldDark,
                        focusedBorderColor = Violet,
                        unfocusedBorderColor = Color.Transparent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                testingGemini = true
                                geminiStatus = ApiTester.testGeminiKey(geminiInput)
                                testingGemini = false
                            }
                        },
                        enabled = !testingGemini,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(if (testingGemini) "Testing..." else "Test Gemini")
                    }
                    geminiStatus?.let { (ok, msg) ->
                        Text(msg, color = if (ok) Emerald else Rose, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        Button(
            onClick = {
                onSaveKeys(groqInput, geminiInput)
                saveBanner = "Keys encrypted & saved in Android Keystore."
            },
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Violet),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            Text("Save Encrypted Keys", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }

        saveBanner?.let {
            Text(it, color = Emerald, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("EXTRACTOR ENGINE (YT-DLP)", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(
                    "If YouTube ever blocks a download, tap here to pull the latest yt-dlp binary directly on your phone.",
                    color = Muted,
                    fontSize = 12.sp
                )
                OutlinedButton(
                    enabled = !updatingYtDlp,
                    onClick = {
                        scope.launch {
                            updatingYtDlp = true
                            ytDlpStatus = try {
                                YtDlpService.updateBinary(context)
                            } catch (t: Throwable) {
                                "Update error: ${t.message}"
                            }
                            updatingYtDlp = false
                        }
                    },
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (updatingYtDlp) "Updating yt-dlp..." else "Update yt-dlp Binary")
                }
                ytDlpStatus?.let {
                    Text(it, color = Emerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        TextButton(
            onClick = {
                onClearAll()
                groqInput = ""
                geminiInput = ""
                groqStatus = null
                geminiStatus = null
                saveBanner = "Vault cleared."
            },
            modifier = Modifier.align(Alignment.CenterHorizontally)
        ) {
            Text("Clear Saved Keys", color = Rose, fontSize = 13.sp)
        }
    }
}
