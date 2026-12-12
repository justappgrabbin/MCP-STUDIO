package com.example.ui.components

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.core.security.CredentialVault
import com.example.data.remote.HubApp
import com.example.data.remote.HubBriefing
import com.example.data.remote.HubPost
import com.example.data.remote.StudioHubClient
import com.example.ui.theme.*
import com.example.ui.viewmodel.StudioDashboardState
import com.example.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.launch

private const val HUB_AUTHOR = "Celestial"

private fun kindColor(kind: String) = when (kind) {
    "issue" -> LedRose
    "contribution" -> LedEmerald
    "review" -> LedCyan
    "status" -> LedAmber
    else -> MauveAccent
}

/**
 * The shared studio hub: the same memory, recap, board and feed every connected AI sees.
 */
@Composable
fun StudioHubScreen(
    dash: StudioDashboardState,
    viewModel: StudioViewModel
) {
    val client = remember { StudioHubClient() }
    val scope = rememberCoroutineScope()

    var hubUrl by remember { mutableStateOf(viewModel.getHubUrl()) }
    var briefing by remember { mutableStateOf<HubBriefing?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var recapHours by remember { mutableStateOf(24) }
    var recap by remember { mutableStateOf("") }
    var replyTarget by remember { mutableStateOf<HubPost?>(null) }
    var previewApp by remember { mutableStateOf<HubApp?>(null) }
    var showAddApp by remember { mutableStateOf(false) }
    var showConnect by remember { mutableStateOf(false) }

    fun refresh() {
        if (hubUrl.isBlank()) return
        scope.launch {
            loading = true
            error = null
            client.briefing(hubUrl)
                .onSuccess { briefing = it; if (recapHours == 24) recap = it.recap }
                .onFailure { error = it.message ?: "Could not reach the hub" }
            if (recapHours != 24) client.recap(hubUrl, recapHours).onSuccess { recap = it }
            loading = false
        }
    }

    fun act(block: suspend () -> Result<*>) {
        scope.launch {
            block().onFailure { error = it.message ?: "Hub action failed" }
            refresh()
        }
    }

    LaunchedEffect(hubUrl) { refresh() }

    if (hubUrl.isBlank()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                StudioSectionHeader(
                    title = "Studio Hub",
                    subtitle = "One shared memory and board for you and every AI you connect"
                )
            }
            item {
                EmptyStudioState(
                    icon = Icons.Default.Hub,
                    title = "Connect your hub",
                    description = "Paste the same connector link you gave your AIs. The studio will show the recap, memory, apps and feed they all share.",
                    actionLabel = "Paste Hub Link",
                    onAction = { showConnect = true }
                )
            }
        }
    } else {
        val b = briefing
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                StudioSectionHeader(
                    title = "Studio Hub",
                    subtitle = "What you and every connected AI see",
                    actionLabel = if (loading) "Syncing…" else "Refresh",
                    onActionClick = { refresh() }
                )
            }

            error?.let { msg ->
                item {
                    StudioCard(borderColor = LedRose.copy(alpha = 0.6f)) {
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = LedRose)
                    }
                }
            }

            // Written recap
            item {
                StudioCard(borderColor = UltravioletPrimary.copy(alpha = 0.55f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Recap", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(24 to "Day", 168 to "Week").forEach { (h, label) ->
                                FilterChip(
                                    selected = recapHours == h,
                                    onClick = { recapHours = h; refresh() },
                                    label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                    }
                    Text(
                        recap.ifBlank { if (loading) "Loading…" else "Nothing to recap yet." },
                        style = MaterialTheme.typography.bodyMedium,
                        color = StudioTextSecondary
                    )
                }
            }

            // Watcher
            if (b != null && b.watcherReports.isNotEmpty()) {
                item {
                    StudioCard(borderColor = LedAmber.copy(alpha = 0.5f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Watcher", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                            TextButton(onClick = { act { client.runWatcher(hubUrl) } }) { Text("Check now") }
                        }
                        b.watcherReports.take(5).forEach { r ->
                            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StatusLedBadge(if (r.kind == "issue") "PROBLEM" else "CHANGE", kindColor(r.kind))
                                Text(r.body, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary, modifier = Modifier.weight(1f))
                            }
                            if (!r.resolved) {
                                TextButton(onClick = { act { client.resolvePost(hubUrl, HUB_AUTHOR, r.id) } }) { Text("Mark handled") }
                            }
                        }
                    }
                }
            }

            // Apps board
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Apps", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                    TextButton(onClick = { showAddApp = true }) { Text("Add / update app") }
                }
            }
            items(b?.apps.orEmpty(), key = { "app_${it.id}" }) { app ->
                StudioCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(app.name, style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                            if (app.repo.isNotBlank()) Text(app.repo, style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                        }
                        StatusLedBadge("${app.progress}%", if (app.progress >= 100) LedEmerald else UltravioletPrimary)
                    }
                    LinearProgressIndicator(
                        progress = { app.progress.coerceIn(0, 100) / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = UltravioletPrimary,
                        trackColor = StudioSurfaceHighlight
                    )
                    if (app.status.isNotBlank()) {
                        Text(app.status, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                    }
                    val url = app.previewUrl.ifBlank { app.liveUrl }
                    if (url.isNotBlank()) {
                        OutlinedButton(onClick = { previewApp = if (previewApp?.id == app.id) null else app }) {
                            Icon(Icons.Default.Web, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (previewApp?.id == app.id) "Hide preview" else "Show preview")
                        }
                        if (previewApp?.id == app.id) HubPreview(url)
                    }
                }
            }

            // Pinned memory
            if (b != null && b.pinnedMemory.isNotEmpty()) {
                item {
                    StudioCard {
                        Text("Pinned memory", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                        b.pinnedMemory.forEach { m ->
                            Text("• ${m.body}", style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                            Text("${m.topic} · ${m.source}", style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
                        }
                    }
                }
            }

            // Composer
            item { HubComposer(replyTarget, onClearReply = { replyTarget = null }) { kind, body, remember ->
                val target = replyTarget
                act {
                    if (remember) client.remember(hubUrl, HUB_AUTHOR, "general", body, pinned = false)
                    else client.post(hubUrl, HUB_AUTHOR, kind, body, target?.appId, target?.id)
                }
                replyTarget = null
            } }

            // Feed
            item { Text("Feed", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary) }
            items(b?.latestPosts.orEmpty(), key = { "post_${it.id}" }) { p ->
                StudioCard(borderColor = kindColor(p.kind).copy(alpha = 0.35f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(p.author, style = MaterialTheme.typography.titleSmall, color = StudioTextPrimary, fontWeight = FontWeight.SemiBold)
                        StatusLedBadge(p.kind.uppercase() + if (p.resolved) " ✓" else "", kindColor(p.kind))
                    }
                    if (p.replyTo != null) Text("reply to #${p.replyTo}", style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
                    Text(p.body, style = MaterialTheme.typography.bodyMedium, color = StudioTextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { replyTarget = p }) { Text("Reply") }
                        if (p.kind == "issue" && !p.resolved) {
                            TextButton(onClick = { act { client.resolvePost(hubUrl, HUB_AUTHOR, p.id) } }) { Text("Resolve") }
                        }
                    }
                }
            }

            // Back button + settings
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = { act { client.undoLast(hubUrl, HUB_AUTHOR) } }) {
                        Icon(Icons.Default.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Undo last change")
                    }
                    OutlinedButton(onClick = { showConnect = true }) { Text("Hub link") }
                }
            }
        }
    }

    if (showConnect) {
        var draft by remember { mutableStateOf(hubUrl) }
        AlertDialog(
            onDismissRequest = { showConnect = false },
            containerColor = StudioSurfaceElevated,
            title = { Text("Hub connector link", color = StudioTextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Stored encrypted on this device.", style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                    OutlinedTextField(value = draft, onValueChange = { draft = it.trim() }, label = { Text("https://…/studio-mcp/…") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.saveProviderToken(CredentialVault.KEY_HUB_URL, draft, "Studio Hub link")
                    hubUrl = draft
                    showConnect = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showConnect = false }) { Text("Cancel") } }
        )
    }

    if (showAddApp) {
        var id by remember { mutableStateOf("") }
        var name by remember { mutableStateOf("") }
        var repo by remember { mutableStateOf("") }
        var live by remember { mutableStateOf("") }
        var preview by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("") }
        var progress by remember { mutableStateOf("0") }
        AlertDialog(
            onDismissRequest = { showAddApp = false },
            containerColor = StudioSurfaceElevated,
            title = { Text("Add or update an app", color = StudioTextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Same id updates the existing app; only filled fields change.", style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                    OutlinedTextField(value = id, onValueChange = { id = it.trim() }, label = { Text("Id (e.g. automind-pwa)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = repo, onValueChange = { repo = it.trim() }, label = { Text("GitHub repo (owner/name)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = live, onValueChange = { live = it.trim() }, label = { Text("Live URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = preview, onValueChange = { preview = it.trim() }, label = { Text("Preview URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = status, onValueChange = { status = it }, label = { Text("Status") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = progress, onValueChange = { progress = it.filter(Char::isDigit).take(3) }, label = { Text("Progress %") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(enabled = id.isNotBlank(), onClick = {
                    val existing = briefing?.apps?.firstOrNull { it.id == id }
                    act {
                        client.upsertApp(
                            hubUrl, HUB_AUTHOR, id,
                            name.ifBlank { existing?.name ?: id },
                            repo.ifBlank { existing?.repo.orEmpty() },
                            live.ifBlank { existing?.liveUrl.orEmpty() },
                            preview.ifBlank { existing?.previewUrl.orEmpty() },
                            status.ifBlank { existing?.status.orEmpty() },
                            (progress.toIntOrNull() ?: existing?.progress ?: 0).coerceIn(0, 100)
                        )
                    }
                    showAddApp = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showAddApp = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun HubComposer(
    replyTarget: HubPost?,
    onClearReply: () -> Unit,
    onSend: (kind: String, body: String, remember: Boolean) -> Unit
) {
    var body by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("comment") }
    StudioCard {
        if (replyTarget != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Replying to ${replyTarget.author} #${replyTarget.id}", style = MaterialTheme.typography.labelSmall, color = MauveAccent, modifier = Modifier.weight(1f))
                TextButton(onClick = onClearReply) { Text("Cancel") }
            }
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("comment", "issue", "contribution", "review", "remember").forEach { k ->
                FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelSmall) })
            }
        }
        OutlinedTextField(
            value = body,
            onValueChange = { body = it },
            label = { Text(if (kind == "remember") "Something every AI should remember" else "Say it once, everyone sees it") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            enabled = body.isNotBlank(),
            onClick = {
                onSend(if (kind == "remember") "comment" else kind, body.trim(), kind == "remember")
                body = ""
            },
            modifier = Modifier.align(Alignment.End)
        ) { Text(if (kind == "remember") "Remember" else "Post") }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun HubPreview(url: String) {
    Surface(
        modifier = Modifier.fillMaxWidth().height(420.dp),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, StudioBorderBright),
        color = StudioObsidian
    ) {
        key(url) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = WebViewClient()
                        loadUrl(url)
                    }
                }
            )
        }
    }
}
