package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.security.UiState
import com.example.domain.model.StudioSection
import com.example.ui.theme.*
import com.example.ui.viewmodel.StudioDashboardState
import com.example.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.launch

private fun iconForSection(section: StudioSection): ImageVector = when (section) {
    StudioSection.GOALS -> Icons.Default.Flag
    StudioSection.PROJECTS -> Icons.Default.FolderSpecial
    StudioSection.WORKFORCE -> Icons.Default.Groups
    StudioSection.TASKS -> Icons.Default.Assignment
    StudioSection.CHANGES -> Icons.Default.CompareArrows
    StudioSection.DEV_WORKSPACE -> Icons.Default.Code
    StudioSection.TERMINAL -> Icons.Default.Terminal
    StudioSection.MCP_STUDIO -> Icons.Default.Extension
    StudioSection.AI_CHAT -> Icons.Default.Chat
    StudioSection.KNOWLEDGE -> Icons.Default.MenuBook
    StudioSection.LIVE_PREVIEW -> Icons.Default.Web
    StudioSection.DEPLOYMENTS -> Icons.Default.CloudUpload
    StudioSection.ACTIVITY -> Icons.Default.Timeline
    StudioSection.CONNECTIONS -> Icons.Default.Settings
}

private enum class StudioHub(val label: String, val icon: ImageVector, val sections: List<StudioSection>) {
    GOALS_HUB("Goals", Icons.Default.Flag, listOf(StudioSection.GOALS, StudioSection.PROJECTS)),
    WORKFORCE_HUB("Workforce", Icons.Default.Groups, listOf(StudioSection.WORKFORCE, StudioSection.TASKS, StudioSection.ACTIVITY)),
    DEV_HUB("Code", Icons.Default.Code, listOf(StudioSection.DEV_WORKSPACE, StudioSection.TERMINAL, StudioSection.CHANGES)),
    MCP_CHAT_HUB("MCP & AI", Icons.Default.Extension, listOf(StudioSection.MCP_STUDIO, StudioSection.AI_CHAT, StudioSection.KNOWLEDGE)),
    LIVE_HUB("Live", Icons.Default.Web, listOf(StudioSection.LIVE_PREVIEW, StudioSection.DEPLOYMENTS, StudioSection.CONNECTIONS))
}

private fun hubForSection(section: StudioSection): StudioHub =
    StudioHub.entries.first { section in it.sections }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioMainScreen(
    viewModel: StudioViewModel,
    onSignedOut: () -> Unit
) {
    val dashState by viewModel.dashboardState.collectAsStateWithLifecycle()
    val githubState by viewModel.githubState.collectAsStateWithLifecycle()
    val mcpState by viewModel.mcpState.collectAsStateWithLifecycle()
    val chatState by viewModel.chatState.collectAsStateWithLifecycle()
    val terminalState by viewModel.terminalState.collectAsStateWithLifecycle()
    val deploymentsState by viewModel.deploymentsState.collectAsStateWithLifecycle()
    val isTerminalRunning by viewModel.isTerminalRunning.collectAsStateWithLifecycle()

    var currentSection by remember { mutableStateOf(StudioSection.GOALS) }
    var desktopCockpitMode by remember { mutableStateOf(false) }
    var cockpitSplitFraction by remember { mutableStateOf(0.52f) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    BackHandler(enabled = currentSection != StudioSection.GOALS || desktopCockpitMode) {
        if (desktopCockpitMode) {
            desktopCockpitMode = false
        } else {
            currentSection = StudioSection.GOALS
        }
    }

    when (val state = dashState) {
        is UiState.Loading -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(StudioObsidian),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(color = UltravioletPrimary)
                    Text("Initializing MCP Studio...", color = StudioTextSecondary)
                }
            }
        }
        is UiState.Error -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(StudioObsidian)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                EmptyStudioState(
                    icon = Icons.Default.ErrorOutline,
                    title = "Studio Data Stream Error",
                    description = state.message,
                    actionLabel = "Retry Sync",
                    onAction = { viewModel.syncProjectNow() }
                )
            }
        }
        is UiState.Success -> {
            val dash = state.data
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(StudioObsidian)
            ) {
                val isWide = maxWidth >= 840.dp

                val contentScaffold: @Composable (Boolean) -> Unit = { showMenuIcon ->
                    Scaffold(
                        containerColor = StudioObsidian,
                        contentWindowInsets = WindowInsets.safeDrawing,
                        topBar = {
                            StudioTopBar(
                                currentSection = currentSection,
                                dash = dash,
                                showMenuIcon = showMenuIcon,
                                isWide = isWide,
                                desktopCockpitMode = desktopCockpitMode,
                                onToggleCockpit = { desktopCockpitMode = !desktopCockpitMode },
                                onOpenDrawer = { scope.launch { drawerState.open() } },
                                onSelectProject = { viewModel.selectProject(it) },
                                onSyncNow = { viewModel.syncProjectNow() }
                            )
                        },
                        bottomBar = {
                            if (!isWide) {
                                val activeHub = hubForSection(currentSection)
                                NavigationBar(
                                    containerColor = StudioSurface,
                                    tonalElevation = 0.dp
                                ) {
                                    StudioHub.entries.forEach { hub ->
                                        val selected = hub == activeHub
                                        NavigationBarItem(
                                            selected = selected,
                                            onClick = { currentSection = hub.sections.first() },
                                            icon = { Icon(hub.icon, contentDescription = hub.label) },
                                            label = { Text(hub.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                            colors = NavigationBarItemDefaults.colors(
                                                selectedIconColor = UltravioletPrimary,
                                                selectedTextColor = UltravioletPrimary,
                                                indicatorColor = UltravioletPrimary.copy(alpha = 0.16f),
                                                unselectedIconColor = StudioTextMuted,
                                                unselectedTextColor = StudioTextMuted
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    ) { innerPadding ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                        ) {
                            // Sub-navigation strip for the active hub
                            val activeHub = hubForSection(currentSection)
                            if (activeHub.sections.size > 1 && !(isWide && desktopCockpitMode)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(StudioSurface.copy(alpha = 0.7f))
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    activeHub.sections.forEach { sec ->
                                        FilterChip(
                                            selected = sec == currentSection,
                                            onClick = { currentSection = sec },
                                            leadingIcon = {
                                                Icon(iconForSection(sec), contentDescription = null, modifier = Modifier.size(15.dp))
                                            },
                                            label = { Text(sec.label, style = MaterialTheme.typography.labelMedium) }
                                        )
                                    }
                                }
                            }

                            // Status / Error Banner
                            if (dash.errorBanner != null || dash.statusBanner != null) {
                                val isErr = dash.errorBanner != null
                                val msg = dash.errorBanner ?: dash.statusBanner.orEmpty()
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 4.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isErr) LedRose.copy(alpha = 0.14f) else UltravioletPrimary.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, if (isErr) LedRose else UltravioletPrimary)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = msg,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isErr) LedRose else StudioTextPrimary,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { viewModel.clearBanners() },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }

                            if (isWide && desktopCockpitMode) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(StudioSurface.copy(alpha = 0.65f))
                                        .padding(horizontal = 16.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    StatusLedBadge(label = "DESKTOP 4-PANE COCKPIT", color = UltravioletPrimary)
                                    Text("Split ${(cockpitSplitFraction * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                                    Slider(
                                        value = cockpitSplitFraction,
                                        onValueChange = { cockpitSplitFraction = it.coerceIn(0.32f, 0.68f) },
                                        valueRange = 0.32f..0.68f,
                                        modifier = Modifier.width(180.dp)
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                        .padding(8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(cockpitSplitFraction)
                                            .fillMaxHeight(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .weight(0.58f),
                                            shape = RoundedCornerShape(12.dp),
                                            border = BorderStroke(1.dp, StudioBorder),
                                            color = StudioSurface.copy(alpha = 0.4f)
                                        ) {
                                            DeveloperWorkspaceScreen(dash, githubState, terminalState, viewModel)
                                        }
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .weight(0.42f),
                                            shape = RoundedCornerShape(12.dp),
                                            border = BorderStroke(1.dp, StudioBorder),
                                            color = StudioSurface.copy(alpha = 0.4f)
                                        ) {
                                            TerminalScreen(dash, terminalState, isTerminalRunning, viewModel)
                                        }
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f - cockpitSplitFraction)
                                            .fillMaxHeight(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .weight(0.5f),
                                            shape = RoundedCornerShape(12.dp),
                                            border = BorderStroke(1.dp, StudioBorder),
                                            color = StudioSurface.copy(alpha = 0.4f)
                                        ) {
                                            AiChatScreen(dash, chatState, viewModel)
                                        }
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .weight(0.5f),
                                            shape = RoundedCornerShape(12.dp),
                                            border = BorderStroke(1.dp, StudioBorder),
                                            color = StudioSurface.copy(alpha = 0.4f)
                                        ) {
                                            LivePreviewScreen(dash, deploymentsState, terminalState, viewModel)
                                        }
                                    }
                                }
                            } else {
                                Box(modifier = Modifier.weight(1f)) {
                                    when (currentSection) {
                                        StudioSection.GOALS -> GoalsWorkspaceScreen(dash, viewModel) { currentSection = it }
                                        StudioSection.PROJECTS -> ProjectsScreen(dash, githubState, viewModel)
                                        StudioSection.WORKFORCE -> AiWorkforceScreen(dash, viewModel)
                                        StudioSection.TASKS -> TasksScreen(dash, viewModel)
                                        StudioSection.CHANGES -> ChangesInboxScreen(dash, githubState, viewModel)
                                        StudioSection.DEV_WORKSPACE -> DeveloperWorkspaceScreen(dash, githubState, terminalState, viewModel)
                                        StudioSection.TERMINAL -> TerminalScreen(dash, terminalState, isTerminalRunning, viewModel)
                                        StudioSection.MCP_STUDIO -> McpStudioScreen(dash, mcpState, viewModel)
                                        StudioSection.AI_CHAT -> AiChatScreen(dash, chatState, viewModel)
                                        StudioSection.LIVE_PREVIEW -> LivePreviewScreen(dash, deploymentsState, terminalState, viewModel)
                                        StudioSection.DEPLOYMENTS -> DeploymentsScreen(dash, githubState, deploymentsState, viewModel)
                                        StudioSection.KNOWLEDGE -> KnowledgeScreen(dash, viewModel)
                                        StudioSection.ACTIVITY -> ActivityCenterScreen(dash, viewModel)
                                        StudioSection.CONNECTIONS -> ConnectionsSettingsScreen(dash, viewModel, onSignedOut)
                                    }
                                }
                            }
                        }
                    }
                }

                if (isWide) {
                    PermanentNavigationDrawer(
                        drawerContent = {
                            StudioDrawerContent(
                                currentSection = currentSection,
                                dash = dash,
                                onSelectSection = {
                                    desktopCockpitMode = false
                                    currentSection = it
                                }
                            )
                        }
                    ) {
                        contentScaffold(false)
                    }
                } else {
                    ModalNavigationDrawer(
                        drawerState = drawerState,
                        drawerContent = {
                            StudioDrawerContent(
                                currentSection = currentSection,
                                dash = dash,
                                onSelectSection = {
                                    currentSection = it
                                    scope.launch { drawerState.close() }
                                }
                            )
                        }
                    ) {
                        contentScaffold(true)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StudioTopBar(
    currentSection: StudioSection,
    dash: StudioDashboardState,
    showMenuIcon: Boolean,
    isWide: Boolean,
    desktopCockpitMode: Boolean,
    onToggleCockpit: () -> Unit,
    onOpenDrawer: () -> Unit,
    onSelectProject: (String) -> Unit,
    onSyncNow: () -> Unit
) {
    var projectMenuExpanded by remember { mutableStateOf(false) }
    val activeProject = dash.selectedProject

    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = StudioSurface,
            titleContentColor = StudioTextPrimary
        ),
        navigationIcon = {
            if (showMenuIcon) {
                IconButton(
                    onClick = onOpenDrawer,
                    modifier = Modifier.testTag("studio_drawer_button")
                ) {
                    Icon(Icons.Default.Menu, contentDescription = "Open Studio Navigation")
                }
            }
        },
        title = {
            Column {
                Text(
                    text = if (isWide && desktopCockpitMode) "Desktop Cockpit" else currentSection.label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (activeProject != null) {
                    Box {
                        Text(
                            text = "${activeProject.name} • ${activeProject.activeBranch}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MauveAccent,
                            modifier = Modifier.clickable { projectMenuExpanded = true }
                        )
                        DropdownMenu(
                            expanded = projectMenuExpanded,
                            onDismissRequest = { projectMenuExpanded = false }
                        ) {
                            dash.projects.forEach { proj ->
                                DropdownMenuItem(
                                    text = { Text("${proj.name} (${proj.repoOwner}/${proj.repoName})") },
                                    onClick = {
                                        onSelectProject(proj.id)
                                        projectMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            }
        },
        actions = {
            if (isWide) {
                FilterChip(
                    selected = desktopCockpitMode,
                    onClick = onToggleCockpit,
                    leadingIcon = {
                        Icon(Icons.Default.ViewQuilt, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = { Text("Desktop Cockpit") },
                    modifier = Modifier.testTag("desktop_cockpit_toggle")
                )
                Spacer(Modifier.width(8.dp))
            }
            val attentionCount = dash.activity.count { it.requiresAttention }
            if (attentionCount > 0) {
                StatusLedBadge(label = "$attentionCount Alerts", color = LedAmber)
                Spacer(Modifier.width(6.dp))
            }
            IconButton(
                onClick = onSyncNow,
                modifier = Modifier.testTag("topbar_sync_button")
            ) {
                if (dash.isSyncing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = UltravioletPrimary)
                } else {
                    Icon(Icons.Default.Sync, contentDescription = "Synchronize workspace", tint = MauveAccent)
                }
            }
        }
    )
}

@Composable
private fun StudioDrawerContent(
    currentSection: StudioSection,
    dash: StudioDashboardState,
    onSelectSection: (StudioSection) -> Unit
) {
    ModalDrawerSheet(
        drawerContainerColor = StudioSurface,
        drawerContentColor = StudioTextPrimary,
        modifier = Modifier.width(280.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(14.dp)
        ) {
            Text("MCP Studio", style = MaterialTheme.typography.headlineSmall, color = UltravioletPrimary)
            Text(
                dash.selectedProject?.name ?: "No active project",
                style = MaterialTheme.typography.labelSmall,
                color = MauveAccent
            )
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = StudioBorder)
            Spacer(Modifier.height(8.dp))

            val grouped = StudioSection.entries.groupBy { it.group }
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                grouped.forEach { (groupName, sections) ->
                    item {
                        Text(
                            text = groupName.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextMuted,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp, start = 8.dp)
                        )
                    }
                    items(sections) { section ->
                        val selected = section == currentSection
                        NavigationDrawerItem(
                            selected = selected,
                            onClick = { onSelectSection(section) },
                            icon = { Icon(iconForSection(section), contentDescription = null) },
                            label = { Text(section.label) },
                            colors = NavigationDrawerItemDefaults.colors(
                                selectedContainerColor = UltravioletPrimary.copy(alpha = 0.18f),
                                selectedIconColor = UltravioletPrimary,
                                selectedTextColor = StudioTextPrimary,
                                unselectedIconColor = StudioTextSecondary,
                                unselectedTextColor = StudioTextSecondary
                            )
                        )
                    }
                }
            }
        }
    }
}
