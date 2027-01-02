package com.anonymousx97.rei.ui

import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.anonymousx97.rei.R
import com.anonymousx97.rei.ReiApp
import com.anonymousx97.rei.manager.CommandManager
import com.anonymousx97.rei.manager.DumpBuffer
import com.anonymousx97.rei.manager.DumpRecord
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.manager.SecurityGuard
import com.anonymousx97.rei.module.ModuleRuntime
import com.anonymousx97.rei.service.assistant.setClipboardText
import com.anonymousx97.rei.ui.components.LocalSlateRhythm
import com.anonymousx97.rei.ui.components.ScreenTitle
import com.anonymousx97.rei.ui.components.SlateCard
import com.anonymousx97.rei.ui.components.SlateDivider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LOG_FILTERS = listOf("All", "Errors", "Python", "Bridge", "Event", "Task", "Cmd", "Session", "Adapter", "Modules", "Notif", "Dump")
private val DUMP_DELAYS = listOf(0, 3, 5, 10)

private val ERROR_LINE_REGEX = Regex(
    """(?:\bERROR\b|\bERR:|\bREJECTED\b|\bTraceback\b|\bFAIL(?:ED)?\b|\bdenied\b|\bexc=|\berrors=[1-9]\d*|\bmissing bundled\b|\berror\b(?!\.py\b|=0\b)|\w+Error:)""",
    RegexOption.IGNORE_CASE
)

private val LOG_BADGE_REGEX = Regex(
    """\[(bundled|custom|user|diverged|disabled|rejected|fallback|shadowed)]|Trigger \[[^\]]+](?: \.\.\. \[[^\]]+])?:|\b(builtins|user):"""
)

private fun isErrorLogLine(line: String): Boolean = ERROR_LINE_REGEX.containsMatchIn(line)

private fun androidx.compose.ui.text.AnnotatedString.Builder.appendStyledLogLine(
    line: String,
    isError: Boolean,
    errorColor: androidx.compose.ui.graphics.Color,
    normalColor: androidx.compose.ui.graphics.Color,
    primaryColor: androidx.compose.ui.graphics.Color,
    tertiaryColor: androidx.compose.ui.graphics.Color,
    mutedColor: androidx.compose.ui.graphics.Color
) {
    if (isError) {
        withStyle(SpanStyle(color = errorColor)) { append(line) }
        return
    }
    var cursor = 0
    for (match in LOG_BADGE_REGEX.findAll(line)) {
        val start = match.range.first
        val end = match.range.last + 1
        if (start > cursor) {
            withStyle(SpanStyle(color = normalColor)) { append(line.substring(cursor, start)) }
        }
        val token = match.value
        val style = when (match.groupValues[1]) {
            "rejected" -> SpanStyle(color = errorColor, fontWeight = FontWeight.Bold)
            "diverged", "fallback", "shadowed" -> SpanStyle(color = tertiaryColor, fontWeight = FontWeight.Bold)
            "disabled" -> SpanStyle(color = mutedColor, fontWeight = FontWeight.Bold)
            "bundled", "custom", "user" -> SpanStyle(color = primaryColor, fontWeight = FontWeight.Bold)
            else -> SpanStyle(color = normalColor, fontWeight = FontWeight.Bold)
        }
        withStyle(style) { append(token) }
        cursor = end
    }
    if (cursor < line.length) {
        withStyle(SpanStyle(color = normalColor)) { append(line.substring(cursor)) }
    }
}

private fun filterLogLines(raw: String, activeFilters: Set<String>): List<String> {
    if (raw.isEmpty()) return emptyList()
    val lines = raw.split('\n').filter { it.isNotEmpty() }
    if (activeFilters.isEmpty()) return lines
    return lines.filter { line ->
        activeFilters.any { f ->
            if (f == "Errors") isErrorLogLine(line)
            else line.contains("[$f]") || line.contains("$f ") || line.contains("$f:")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConsoleScreen(
    app: ReiApp,
    commandManager: CommandManager,
    securityGuard: SecurityGuard,
    moduleRuntime: ModuleRuntime
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val rhythm = LocalSlateRhythm.current
    val logScrollState = rememberScrollState()

    val settingsPrefs = remember(context) { context.getSharedPreferences("settings", 0) }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var verboseLogs by remember { mutableStateOf(settingsPrefs.getBoolean(LogBuffer.PREF_VERBOSE, false)) }
    var logText by remember { mutableStateOf(LogBuffer.dump(includeVerbose = verboseLogs)) }
    var lastLogVersion by remember { mutableLongStateOf(LogBuffer.version()) }
    var scrollToBottomPending by remember { mutableStateOf(false) }
    var activeFiltersCsv by rememberSaveable { mutableStateOf("") }
    val activeFilters = remember(activeFiltersCsv) {
        activeFiltersCsv.split(',').filter { it.isNotEmpty() }.toSet()
    }
    var showFilters by rememberSaveable { mutableStateOf(false) }

    var dumpRecords by remember { mutableStateOf(DumpBuffer.listRecords()) }
    var lastDumpVersion by remember { mutableLongStateOf(DumpBuffer.version()) }
    var expandedDumpId by remember { mutableStateOf<Long?>(null) }
    var dumpDelaySec by rememberSaveable { mutableIntStateOf(3) }
    var dumpCountdown by remember { mutableIntStateOf(0) }

    var isPaused by remember { mutableStateOf(securityGuard.isPaused()) }
    var notice by remember { mutableStateOf<String?>(null) }
    var showRestartDialog by remember { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }

    val dumpSavedTemplate = stringResource(R.string.toast_dump_saved)
    val dumpFailedMsg = stringResource(R.string.toast_dump_failed)
    val restartSoftDone = stringResource(R.string.console_restart_soft_done)
    val restartSoftFailed = stringResource(R.string.console_restart_soft_failed)
    val restartHardDone = stringResource(R.string.console_restart_hard_done)

    val filteredLines = remember(logText, activeFilters) { filterLogLines(logText, activeFilters) }
    val errorColor = MaterialTheme.colorScheme.error
    val normalColor = MaterialTheme.colorScheme.onSurface
    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val coloredLogs = remember(filteredLines, errorColor, normalColor, primaryColor, tertiaryColor, mutedColor) {
        buildAnnotatedString {
            filteredLines.forEachIndexed { idx, line ->
                if (idx > 0) append('\n')
                appendStyledLogLine(
                    line = line,
                    isError = isErrorLogLine(line),
                    errorColor = errorColor,
                    normalColor = normalColor,
                    primaryColor = primaryColor,
                    tertiaryColor = tertiaryColor,
                    mutedColor = mutedColor
                )
            }
        }
    }

    fun copyToClipboard(label: String, text: String, sensitive: Boolean = false) {
        setClipboardText(context, label, text, sensitive = sensitive)
    }

    DisposableEffect(securityGuard) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SecurityGuard.PREF_GLOBAL_PAUSED) {
                isPaused = securityGuard.isPaused()
            }
        }
        securityGuard.registerListener(listener)
        onDispose { securityGuard.unregisterListener(listener) }
    }

    LaunchedEffect(lifecycleOwner, verboseLogs) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            isPaused = securityGuard.isPaused()
            logText = LogBuffer.dump(includeVerbose = verboseLogs)
            lastLogVersion = LogBuffer.version()
            while (true) {
                val lv = LogBuffer.version()
                if (lv != lastLogVersion) {
                    lastLogVersion = lv
                    logText = LogBuffer.dump(includeVerbose = verboseLogs)
                }
                val dv = DumpBuffer.version()
                if (dv != lastDumpVersion) {
                    lastDumpVersion = dv
                    dumpRecords = DumpBuffer.listRecords()
                }
                delay(400L)
            }
        }
    }

    LaunchedEffect(lastLogVersion, activeFiltersCsv, scrollToBottomPending) {
        if (selectedTab == 0 && filteredLines.isNotEmpty()) {
            val nearBottom = logScrollState.maxValue - logScrollState.value <= 120
            if (nearBottom || scrollToBottomPending) {
                scrollToBottomPending = false
                logScrollState.scrollTo(logScrollState.maxValue)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { }
            .padding(horizontal = rhythm.screenPaddingH, vertical = rhythm.screenPaddingV)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = rhythm.titleGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ScreenTitle(
                stringResource(R.string.console_title),
                modifier = Modifier.weight(1f),
                bottomPadding = 0.dp
            )
            OutlinedButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showRestartDialog = true
                },
                enabled = !restarting,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.heightIn(min = 36.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    stringResource(R.string.console_restart),
                    fontSize = rhythm.captionSize,
                    maxLines = 1
                )
            }
        }

        if (isPaused) {
            Text(
                text = stringResource(R.string.console_paused_note),
                fontSize = rhythm.captionSize,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = rhythm.tightGap)
            )
        }

        PrimaryTabRow(
            selectedTabIndex = selectedTab,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp)),
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            divider = { SlateDivider() }
        ) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0; notice = null },
                selectedContentColor = MaterialTheme.colorScheme.onSurface,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = { Text("Console", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1; notice = null },
                selectedContentColor = MaterialTheme.colorScheme.onSurface,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = { Text("Dumps (${dumpRecords.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            )
        }

        Spacer(modifier = Modifier.height(rhythm.formGap))

        notice?.let {
            Text(text = it, fontSize = rhythm.captionSize, color = MaterialTheme.colorScheme.tertiary)
            Spacer(modifier = Modifier.height(rhythm.tightGap))
        }

        if (selectedTab == 0) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                val filterLabel = when (activeFilters.size) {
                    0 -> "Filter"
                    1 -> "Filter: ${activeFilters.first()}"
                    else -> "Filters (${activeFilters.size})"
                }
                FilterChip(
                    selected = showFilters || activeFilters.isNotEmpty(),
                    onClick = { showFilters = !showFilters },
                    label = {
                        Text(
                            filterLabel,
                            fontSize = rhythm.captionSize,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
                FilterChip(
                    selected = verboseLogs,
                    onClick = {
                        val next = !verboseLogs
                        verboseLogs = next
                        settingsPrefs.edit().putBoolean(LogBuffer.PREF_VERBOSE, next).apply()
                        logText = LogBuffer.dump(includeVerbose = next)
                        lastLogVersion = LogBuffer.version()
                        scrollToBottomPending = true
                    },
                    label = { Text(stringResource(R.string.console_verbose), fontSize = rhythm.captionSize, maxLines = 1) }
                )
                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        val count = filteredLines.size
                        if (count == 0) {
                            notice = "Logs empty"
                        } else {
                            copyToClipboard("Rei Logs", filteredLines.joinToString("\n"))
                            notice = "Copied $count log line(s)"
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.heightIn(min = 36.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("Copy (${filteredLines.size})", fontSize = rhythm.captionSize, maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        LogBuffer.clear()
                        lastLogVersion = LogBuffer.version()
                        logText = ""
                        notice = "Logs cleared"
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.heightIn(min = 36.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(stringResource(R.string.console_clear), fontSize = rhythm.captionSize, maxLines = 1)
                }
            }

            if (showFilters) {
                Spacer(modifier = Modifier.height(rhythm.tightGap))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    LOG_FILTERS.forEach { f ->
                        val isSelected = if (f == "All") activeFilters.isEmpty() else f in activeFilters
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                activeFiltersCsv = if (f == "All") {
                                    ""
                                } else {
                                    val next = if (f in activeFilters) activeFilters - f else activeFilters + f
                                    LOG_FILTERS.filter { it in next }.joinToString(",")
                                }
                            },
                            label = { Text(f, fontSize = rhythm.captionSize, maxLines = 1) }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(rhythm.formGap))

            SlateCard(modifier = Modifier.weight(1f), fillHeight = true) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(logScrollState)
                ) {
                    SelectionContainer {
                        if (filteredLines.isEmpty()) {
                            Text(
                                text = stringResource(R.string.console_empty),
                                fontSize = rhythm.captionSize,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text(
                                text = coloredLogs,
                                fontSize = rhythm.captionSize,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        } else {
            // Dumps tab
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                DUMP_DELAYS.forEach { sec ->
                    FilterChip(
                        selected = dumpDelaySec == sec,
                        onClick = { dumpDelaySec = sec },
                        label = { Text("${sec}s", fontSize = rhythm.captionSize) }
                    )
                }
                Button(
                    onClick = {
                        if (dumpCountdown > 0) return@Button
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        scope.launch {
                            for (sec in dumpDelaySec downTo 1) {
                                dumpCountdown = sec
                                delay(1_000L)
                            }
                            dumpCountdown = 0
                            val (ok, count) = withContext(Dispatchers.IO) {
                                app.serviceBridge.dumpNow()
                            }
                            lastDumpVersion = DumpBuffer.version()
                            dumpRecords = DumpBuffer.listRecords()
                            notice = if (ok) dumpSavedTemplate.format(count) else dumpFailedMsg
                        }
                    },
                    enabled = dumpCountdown == 0,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.heightIn(min = 40.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Text(
                        text = if (dumpCountdown > 0) {
                            stringResource(R.string.console_dump_countdown, dumpCountdown)
                        } else {
                            "Dump (${dumpDelaySec}s)"
                        },
                        fontSize = rhythm.captionSize,
                        maxLines = 1
                    )
                }
                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        DumpBuffer.clear()
                        lastDumpVersion = DumpBuffer.version()
                        dumpRecords = emptyList()
                        expandedDumpId = null
                        notice = "Cleared all dumps"
                    },
                    enabled = dumpRecords.isNotEmpty(),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.heightIn(min = 40.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Text("Clear All", fontSize = rhythm.captionSize, maxLines = 1)
                }
            }

            Spacer(modifier = Modifier.height(rhythm.formGap))

            if (dumpRecords.isEmpty()) {
                SlateCard {
                    Text(
                        text = "No screen dumps recorded yet. Tap Dump above, use the Dump Screen Quick Settings tile, or .dump.",
                        fontSize = rhythm.bodySize,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(rhythm.cardGap)
                ) {
                    items(dumpRecords, key = { it.id }) { rec ->
                        val expanded = expandedDumpId == rec.id
                        DumpRecordCard(
                            record = rec,
                            expanded = expanded,
                            onToggle = { expandedDumpId = if (expanded) null else rec.id },
                            onCopy = {
                                copyToClipboard("Dump ${rec.packageName}", rec.content, sensitive = true)
                                notice = "Copied dump from ${rec.timestamp} (${rec.nodeCount} nodes)"
                            },
                            onDelete = {
                                DumpBuffer.deleteRecord(rec.id)
                                lastDumpVersion = DumpBuffer.version()
                                dumpRecords = DumpBuffer.listRecords()
                                if (expandedDumpId == rec.id) expandedDumpId = null
                                notice = "Deleted dump from ${rec.timestamp}"
                            }
                        )
                    }
                }
            }
        }
    }

    if (showRestartDialog) {
        AlertDialog(
            onDismissRequest = { showRestartDialog = false },
            title = { Text(stringResource(R.string.console_restart_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(rhythm.formGap)) {
                    Text(
                        text = stringResource(R.string.console_restart_soft_desc),
                        fontSize = rhythm.captionSize,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            showRestartDialog = false
                            restarting = true
                            scope.launch {
                                val ok = withContext(app.backendDispatcher) {
                                    app.softRestartPython(
                                        commandManager.getTriggerPrefixes(),
                                        commandManager.getClosingTrigger()
                                    )
                                }
                                lastLogVersion = LogBuffer.version()
                                logText = LogBuffer.dump(includeVerbose = verboseLogs)
                                scrollToBottomPending = true
                                notice = if (ok) restartSoftDone else restartSoftFailed
                                restarting = false
                            }
                        },
                        enabled = !restarting,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.console_restart_soft))
                    }
                    SlateDivider()
                    Text(
                        text = stringResource(R.string.console_restart_hard_desc),
                        fontSize = rhythm.captionSize,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            showRestartDialog = false
                            restarting = true
                            scope.launch {
                                val ok = withContext(app.backendDispatcher) {
                                    app.hardRestartPython(
                                        commandManager.getTriggerPrefixes(),
                                        commandManager.getClosingTrigger()
                                    )
                                }
                                lastLogVersion = LogBuffer.version()
                                logText = LogBuffer.dump(includeVerbose = verboseLogs)
                                scrollToBottomPending = true
                                notice = if (ok) restartHardDone else restartSoftFailed
                                restarting = false
                            }
                        },
                        enabled = !restarting,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.console_restart_hard))
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showRestartDialog = false }) {
                    Text(stringResource(R.string.commands_cancel))
                }
            }
        )
    }
}

@Composable
private fun DumpRecordCard(
    record: DumpRecord,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit
) {
    val rhythm = LocalSlateRhythm.current
    SlateCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle() },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = record.packageName,
                    fontSize = rhythm.bodySize,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append(record.timestamp)
                        append(" · ${record.nodeCount} nodes")
                        if (record.truncated) append(" · truncated")
                    },
                    fontSize = rhythm.captionSize,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onCopy) {
                Text("Copy", fontSize = rhythm.captionSize, maxLines = 1)
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Delete dump",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        if (expanded) {
            Spacer(modifier = Modifier.height(rhythm.tightGap))
            SlateDivider()
            Spacer(modifier = Modifier.height(rhythm.tightGap))
            SelectionContainer {
                Text(
                    text = record.content,
                    fontSize = rhythm.captionSize,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}
