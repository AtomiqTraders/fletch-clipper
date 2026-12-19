package studio.fletch.clipper.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import studio.fletch.clipper.engine.*
import studio.fletch.clipper.network.ApiTester
import studio.fletch.clipper.render.CaptionStyle
import studio.fletch.clipper.render.ExportConfig
import studio.fletch.clipper.render.ExportedClip
import studio.fletch.clipper.render.FramingMode
import studio.fletch.clipper.render.GameplayAsset
import studio.fletch.clipper.render.MediaLibrary
import studio.fletch.clipper.render.ThumbnailHelper
import studio.fletch.clipper.render.WatermarkCorner
import studio.fletch.clipper.render.WatermarkMode
import studio.fletch.clipper.vault.KeyVault
import java.io.File
import java.util.Locale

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
    val jobState by ClipJobManager.state.collectAsState()

    var activeTab by remember { mutableIntStateOf(0) }
    var groqKey by remember { mutableStateOf(vault.getGroqKey()) }
    var geminiKey by remember { mutableStateOf(vault.getGeminiKey()) }
    var videoUrl by remember { mutableStateOf(sharedUrl) }
    var brief by remember { mutableStateOf("") }
    var clipCount by remember { mutableIntStateOf(3) }

    var exportConfig by remember {
        val existingLogo = File(MediaLibrary.sponsorDir(context), "sponsor_logo.png")
            .takeIf { it.exists() }?.absolutePath
        mutableStateOf(ExportConfig(sponsorLogoPath = existingLogo))
    }

    var gameplayAssets by remember { mutableStateOf(MediaLibrary.listGameplayAssets(context)) }
    var exportedClips by remember { mutableStateOf(MediaLibrary.listExportedClips(context)) }

    LaunchedEffect(jobState.gameplayRefreshTick) {
        val updated = MediaLibrary.listGameplayAssets(context)
        gameplayAssets = updated
        if (exportConfig.gameplayFilePath == null && updated.isNotEmpty()) {
            exportConfig = exportConfig.copy(gameplayFilePath = updated.first().file.absolutePath)
        }
    }

    LaunchedEffect(jobState.clipsRefreshTick) {
        exportedClips = MediaLibrary.listExportedClips(context)
    }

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
                        label = { Text(if (jobState.running) "Working" else "Clip", maxLines = 1) }
                    )
                    NavigationBarItem(
                        selected = activeTab == 1,
                        onClick = {
                            exportedClips = MediaLibrary.listExportedClips(context)
                            activeTab = 1
                        },
                        icon = { Icon(Icons.Rounded.CheckCircle, contentDescription = "Clips") },
                        label = { Text("Clips (${exportedClips.size})", maxLines = 1) }
                    )
                    NavigationBarItem(
                        selected = activeTab == 2,
                        onClick = {
                            gameplayAssets = MediaLibrary.listGameplayAssets(context)
                            activeTab = 2
                        },
                        icon = { Icon(Icons.Rounded.Star, contentDescription = "Gameplay") },
                        label = { Text("Gameplay", maxLines = 1) }
                    )
                    NavigationBarItem(
                        selected = activeTab == 3,
                        onClick = { activeTab = 3 },
                        icon = { Icon(Icons.Rounded.Lock, contentDescription = "Vault") },
                        label = { Text("Vault", maxLines = 1) }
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
                        brief = brief,
                        onBriefChange = { brief = it },
                        clipCount = clipCount,
                        onClipCountChange = { clipCount = it },
                        exportConfig = exportConfig,
                        onConfigChange = { exportConfig = it },
                        gameplayAssets = gameplayAssets,
                        keysReady = keysCount == 2,
                        keysCount = keysCount,
                        jobState = jobState,
                        onOpenVault = { activeTab = 3 },
                        onOpenGameplay = { activeTab = 2 },
                        onOpenClips = {
                            exportedClips = MediaLibrary.listExportedClips(context)
                            activeTab = 1
                        }
                    )
                    1 -> ClipsLibraryTab(
                        clips = exportedClips,
                        onRefresh = { exportedClips = MediaLibrary.listExportedClips(context) }
                    )
                    2 -> GameplayLibraryTab(
                        assets = gameplayAssets,
                        selectedPath = exportConfig.gameplayFilePath,
                        jobState = jobState,
                        onSelect = { path ->
                            exportConfig = exportConfig.copy(
                                framingMode = FramingMode.SPLIT_SCREEN,
                                gameplayFilePath = path
                            )
                        },
                        onDelete = { asset ->
                            MediaLibrary.deleteGameplayAsset(asset.file)
                            if (exportConfig.gameplayFilePath == asset.file.absolutePath) {
                                exportConfig = exportConfig.copy(gameplayFilePath = null)
                            }
                            ClipJobManager.bumpGameplayRefresh()
                        }
                    )
                    3 -> KeyVaultTab(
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
    brief: String,
    onBriefChange: (String) -> Unit,
    clipCount: Int,
    onClipCountChange: (Int) -> Unit,
    exportConfig: ExportConfig,
    onConfigChange: (ExportConfig) -> Unit,
    gameplayAssets: List<GameplayAsset>,
    keysReady: Boolean,
    keysCount: Int,
    jobState: ClipJobState,
    onOpenVault: () -> Unit,
    onOpenGameplay: () -> Unit,
    onOpenClips: () -> Unit
) {
    val context = LocalContext.current
    var copiedNotice by remember { mutableStateOf<String?>(null) }
    var trimOverrides by remember(jobState.analysisResult) {
        mutableStateOf>>(emptyMap())
    }

    val logoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            runCatching {
                val saved = MediaLibrary.copySponsorLogo(context, uri)
                onConfigChange(exportConfig.copy(sponsorLogoPath = saved.absolutePath))
            }.onFailure {
                ClipJobManager.setError("Could not load logo PNG: ${it.message}")
            }
        }
    }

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
                Text("FLETCH STUDIO · v0.4", color = Violet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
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

        // Source Video URL + Brief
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
                    onValueChange = onBriefChange,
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

        // Export Preset: Framing, Gameplay Scroller, Captions, Watermark, Resolution
        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("FRAMING & CLIPS", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FramingMode.entries.forEach { mode ->
                        FilterChip(
                            selected = exportConfig.framingMode == mode,
                            onClick = { onConfigChange(exportConfig.copy(framingMode = mode)) },
                            label = { Text(mode.label, fontSize = 12.sp) }
                        )
                    }
                }

                if (exportConfig.framingMode == FramingMode.SPLIT_SCREEN) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("BOTTOM GAMEPLAY CLIP", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        TextButton(
                            onClick = onOpenGameplay,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("+ Download New", color = Violet, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    if (gameplayAssets.isEmpty()) {
                        Surface(
                            color = FieldDark,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().clickable { onOpenGameplay() }
                        ) {
                            Text(
                                "No saved gameplay clips yet. Tap here to download a YouTube Short or long gameplay video once and reuse it forever.",
                                color = Muted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(gameplayAssets, key = { it.file.absolutePath }) { asset ->
                                val selected = exportConfig.gameplayFilePath == asset.file.absolutePath
                                GameplayPickerCard(
                                    asset = asset,
                                    selected = selected,
                                    onClick = {
                                        onConfigChange(exportConfig.copy(gameplayFilePath = asset.file.absolutePath))
                                    }
                                )
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = clipCount == 3, onClick = { onClipCountChange(3) }, label = { Text("Top 3", fontSize = 12.sp) })
                    FilterChip(selected = clipCount == 5, onClick = { onClipCountChange(5) }, label = { Text("Top 5", fontSize = 12.sp) })
                    FilterChip(
                        selected = !exportConfig.highRes1080p,
                        onClick = { onConfigChange(exportConfig.copy(highRes1080p = false)) },
                        label = { Text("720p Fast", fontSize = 12.sp) }
                    )
                    FilterChip(
                        selected = exportConfig.highRes1080p,
                        onClick = { onConfigChange(exportConfig.copy(highRes1080p = true)) },
                        label = { Text("1080p", fontSize = 12.sp) }
                    )
                }

                HorizontalDivider(color = FieldDark)

                Text("CAPTIONS (WORD-SYNCED)", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(CaptionStyle.entries) { style ->
                        FilterChip(
                            selected = exportConfig.captionStyle == style,
                            onClick = { onConfigChange(exportConfig.copy(captionStyle = style)) },
                            label = { Text(style.label, fontSize = 12.sp) }
                        )
                    }
                }

                HorizontalDivider(color = FieldDark)

                Text("WATERMARK (OFF BY DEFAULT)", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WatermarkMode.entries.forEach { wm ->
                        FilterChip(
                            selected = exportConfig.watermarkMode == wm,
                            onClick = { onConfigChange(exportConfig.copy(watermarkMode = wm)) },
                            label = { Text(wm.label, fontSize = 12.sp) }
                        )
                    }
                }

                if (exportConfig.watermarkMode == WatermarkMode.SPONSOR_PNG) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { logoPicker.launch("image/*") },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(
                                if (exportConfig.sponsorLogoPath != null) "Change PNG" else "Pick Sponsor PNG",
                                fontSize = 12.sp
                            )
                        }
                        if (exportConfig.sponsorLogoPath != null) {
                            Text("Logo ready", color = Emerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                if (exportConfig.watermarkMode == WatermarkMode.HANDLE) {
                    OutlinedTextField(
                        value = exportConfig.watermarkHandle,
                        onValueChange = { onConfigChange(exportConfig.copy(watermarkHandle = it)) },
                        placeholder = { Text("@yourhandle", color = Muted, fontSize = 13.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = FieldDark,
                            unfocusedContainerColor = FieldDark,
                            focusedBorderColor = Violet,
                            unfocusedBorderColor = Color.Transparent
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (exportConfig.watermarkMode != WatermarkMode.OFF) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WatermarkCorner.entries.forEach { corner ->
                            FilterChip(
                                selected = exportConfig.watermarkCorner == corner,
                                onClick = { onConfigChange(exportConfig.copy(watermarkCorner = corner)) },
                                label = { Text(corner.label, fontSize = 12.sp) }
                            )
                        }
                    }
                }
            }
        }

        // Primary CTA: Find Viral Hooks
        Button(
            enabled = !jobState.running,
            onClick = {
                copiedNotice = null
                ClipJobManager.clearNotices()
                when {
                    !keysReady -> ClipJobManager.setError("Add both Groq and Gemini keys in the Vault tab first.")
                    videoUrl.isBlank() -> ClipJobManager.setError("Paste a YouTube link (or use Share → Fletch from YouTube).")
                    else -> ClipForegroundService.startAnalyze(context, videoUrl, brief, clipCount)
                }
            },
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Violet),
            modifier = Modifier.fillMaxWidth().height(54.dp)
        ) {
            Text(
                if (jobState.running) "Working in Background..." else "Find Viral Hooks",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (jobState.running) {
            BackgroundProgressCard(jobState = jobState, onCancel = { ClipForegroundService.cancel(context) })
        }

        jobState.errorMsg?.let { err ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Rose.copy(alpha = 0.14f)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(err, color = Rose, fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.padding(14.dp))
            }
        }

        jobState.successMsg?.let { ok ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Emerald.copy(alpha = 0.14f)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().clickable { onOpenClips() }
            ) {
                Text(ok, color = Emerald, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(14.dp))
            }
        }

        copiedNotice?.let { notice ->
            Text(notice, color = Emerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }

        // Ranked Hooks with ±1s Trim Nudges + 1-Tap GPU Export
        jobState.analysisResult?.let { result ->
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
                val overridePair: Pair<Double, Double>? = trimOverrides[hook.rank]
                val startSec = overridePair?.first ?: hook.startSec
                val endSec = overridePair?.second ?: hook.endSec
                val clipLen = (endSec - startSec).toInt().coerceAtLeast(1)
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
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "#${hook.rank} · ${formatSec(startSec)} → ${formatSec(endSec)} (${clipLen}s)",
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

                        // ±1s Start/End trim nudges
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Start", color = Muted, fontSize = 11.sp)
                                SmallNudgeChip("-1s") {
                                    val ns = (startSec - 1.0).coerceAtLeast(0.0)
                                    trimOverrides = trimOverrides + (hook.rank to (ns to endSec))
                                }
                                SmallNudgeChip("+1s") {
                                    val ns = (startSec + 1.0).coerceAtMost(endSec - 3.0)
                                    trimOverrides = trimOverrides + (hook.rank to (ns to endSec))
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("End", color = Muted, fontSize = 11.sp)
                                SmallNudgeChip("-1s") {
                                    val ne = (endSec - 1.0).coerceAtLeast(startSec + 3.0)
                                    trimOverrides = trimOverrides + (hook.rank to (startSec to ne))
                                }
                                SmallNudgeChip("+1s") {
                                    val maxD = if (result.durationSec > 0) result.durationSec else endSec + 60.0
                                    val ne = (endSec + 1.0).coerceAtMost(maxD)
                                    trimOverrides = trimOverrides + (hook.rank to (startSec to ne))
                                }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !jobState.running,
                                onClick = {
                                    ClipJobManager.clearNotices()
                                    if (exportConfig.framingMode == FramingMode.SPLIT_SCREEN && exportConfig.gameplayFilePath == null) {
                                        ClipJobManager.setError("Select or download a Gameplay clip in the Gameplay tab for Split Screen.")
                                        return@Button
                                    }
                                    ClipForegroundService.startExport(
                                        context,
                                        ExportRequest(
                                            videoUrl = result.videoUrl,
                                            clipTitle = hook.title,
                                            startSec = startSec,
                                            endSec = endSec,
                                            words = result.transcript.words,
                                            config = exportConfig
                                        )
                                    )
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Violet),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Export 9:16 Clip", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }

                            OutlinedButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val text = "${hook.title} | ${formatSec(startSec)}-${formatSec(endSec)} | ${result.videoUrl}"
                                    cm.setPrimaryClip(ClipData.newPlainText("Fletch Hook", text))
                                    copiedNotice = "Copied #${hook.rank} timestamps."
                                },
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Copy", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallNudgeChip(label: String, onClick: () -> Unit) {
    Surface(
        color = FieldDark,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.clickable { onClick() }
    ) {
        Text(
            label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun BackgroundProgressCard(jobState: ClipJobState, onCancel: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = FieldDark),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Running in background · safe to switch apps",
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    color = Emerald,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                TextButton(
                    onClick = onCancel,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                ) {
                    Text("Cancel", color = Rose, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                }
            }
            Text(jobState.stageLabel, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            LinearProgressIndicator(
                progress = { jobState.stageProgress },
                color = Violet,
                trackColor = CardDark,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun GameplayPickerCard(
    asset: GameplayAsset,
    selected: Boolean,
    onClick: () -> Unit
) {
    var thumb by remember(asset.file.absolutePath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(asset.file.absolutePath) {
        thumb = ThumbnailHelper.loadFileThumbnail(asset.file)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = FieldDark),
        border = if (selected) BorderStroke(2.dp, Violet) else null,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.width(126.dp).clickable { onClick() }
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(74.dp)
                    .background(BgDark),
                contentAlignment = Alignment.Center
            ) {
                if (thumb != null) {
                    Image(
                        bitmap = thumb!!.asImageBitmap(),
                        contentDescription = asset.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text("MP4", color = Muted, fontSize = 11.sp)
                }
                if (selected) {
                    Surface(
                        color = Violet,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
                    ) {
                        Text("ACTIVE", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                    }
                }
            }
            Column(modifier = Modifier.padding(8.dp)) {
                Text(asset.title, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(formatSec(asset.durationSec), color = Muted, fontSize = 10.sp)
            }
        }
    }
}

@Composable
private fun ClipsLibraryTab(
    clips: List<ExportedClip>,
    onRefresh: () -> Unit
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("MOVIES/FLETCH · COVERS IN PICTURES/FLETCH", color = Violet, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Text("Exported Clips", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = Violet)
            }
        }

        if (clips.isEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = CardDark),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("No exported clips yet", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Tap Export 9:16 Clip on any viral hook. Each export saves the vertical MP4 to Movies/Fletch/ and a 9:16 cover thumbnail JPG to Pictures/Fletch/.",
                        color = Muted,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                }
            }
        } else {
            clips.forEach { clip ->
                ExportedClipCard(clip = clip, context = context)
            }
        }
    }
}

@Composable
private fun ExportedClipCard(clip: ExportedClip, context: Context) {
    var thumb by remember(clip.uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(clip.uri) {
        thumb = ThumbnailHelper.loadUriThumbnail(context, clip.uri)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = CardDark),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(68.dp)
                    .height(112.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(FieldDark)
                    .clickable {
                        val play = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(clip.uri, "video/mp4")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching { context.startActivity(play) }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (thumb != null) {
                    Image(
                        bitmap = thumb!!.asImageBitmap(),
                        contentDescription = clip.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Violet)
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    clip.displayName.removeSuffix(".mp4").replace('_', ' '),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val mb = String.format(Locale.US, "%.1f", clip.sizeMb)
                Text("${mb} MB · 9:16 MP4 + Cover JPG", color = Muted, fontSize = 11.sp)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val play = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(clip.uri, "video/mp4")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            runCatching { context.startActivity(play) }
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Play", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "video/mp4"
                                putExtra(Intent.EXTRA_STREAM, clip.uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            runCatching { context.startActivity(Intent.createChooser(share, "Share Clip")) }
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Share", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun GameplayLibraryTab(
    assets: List<GameplayAsset>,
    selectedPath: String?,
    jobState: ClipJobState,
    onSelect: (String) -> Unit,
    onDelete: (GameplayAsset) -> Unit
) {
    val context = LocalContext.current
    var gameplayUrl by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column {
            Text("PERMANENT SPLIT-SCREEN LIBRARY", color = Violet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text("Gameplay B-Roll", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Download any YouTube Short or long gameplay video once. Kept forever on your phone and selectable from the Clip tab.",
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
                    Text("YOUTUBE GAMEPLAY URL", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    TextButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            val found = Regex("https?://\\S+").find(clip)?.value ?: clip.trim()
                            if (found.isNotBlank()) gameplayUrl = found
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text("Paste Link", color = Violet, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                OutlinedTextField(
                    value = gameplayUrl,
                    onValueChange = { gameplayUrl = it },
                    placeholder = { Text("Minecraft parkour, GTA ramp, Subway Surfers URL...", color = Muted, fontSize = 13.sp) },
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

                Button(
                    enabled = !jobState.running,
                    onClick = {
                        ClipJobManager.clearNotices()
                        if (gameplayUrl.isBlank()) {
                            ClipJobManager.setError("Paste a YouTube Shorts or long gameplay video URL first.")
                        } else {
                            ClipForegroundService.startGameplayDownload(context, gameplayUrl)
                            gameplayUrl = ""
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Violet),
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Text(if (jobState.running) "Downloading..." else "Download & Save Forever", fontWeight = FontWeight.Bold)
                }
            }
        }

        if (jobState.running) {
            BackgroundProgressCard(jobState = jobState, onCancel = { ClipForegroundService.cancel(context) })
        }

        jobState.errorMsg?.let { err ->
            Card(colors = CardDefaults.cardColors(containerColor = Rose.copy(alpha = 0.14f)), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Text(err, color = Rose, fontSize = 13.sp, modifier = Modifier.padding(12.dp))
            }
        }

        jobState.successMsg?.let { ok ->
            Card(colors = CardDefaults.cardColors(containerColor = Emerald.copy(alpha = 0.14f)), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Text(ok, color = Emerald, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(12.dp))
            }
        }

        if (assets.isEmpty()) {
            Text("No saved gameplay clips yet.", color = Muted, fontSize = 13.sp)
        } else {
            assets.forEach { asset ->
                val isSelected = selectedPath == asset.file.absolutePath
                var thumb by remember(asset.file.absolutePath) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(asset.file.absolutePath) {
                    thumb = ThumbnailHelper.loadFileThumbnail(asset.file)
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = CardDark),
                    border = if (isSelected) BorderStroke(1.5.dp, Violet) else null,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().clickable { onSelect(asset.file.absolutePath) }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.width(84.dp).height(60.dp).clip(RoundedCornerShape(10.dp)).background(FieldDark),
                            contentAlignment = Alignment.Center
                        ) {
                            if (thumb != null) {
                                Image(
                                    bitmap = thumb!!.asImageBitmap(),
                                    contentDescription = asset.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Text("MP4", color = Muted, fontSize = 11.sp)
                            }
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(asset.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val mb = String.format(Locale.US, "%.1f", asset.sizeMb)
                            Text("${formatSec(asset.durationSec)} · ${mb} MB", color = Muted, fontSize = 11.sp)
                            if (isSelected) {
                                Text("Selected for Split Screen", color = Emerald, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        IconButton(onClick = { onDelete(asset) }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = Rose)
                        }
                    }
                }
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
            Text("Encrypted on this phone only. Never synced to GitHub or external servers.", color = Muted, fontSize = 13.sp)
        }

        Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("GROQ API KEY (WHISPER)", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { showKeys = !showKeys }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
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

        Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("EXTRACTOR ENGINE (YT-DLP)", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text("Pull the latest yt-dlp nightly binary directly on your phone if YouTube changes extraction.", color = Muted, fontSize = 12.sp)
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
