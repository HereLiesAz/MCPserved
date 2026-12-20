package com.hereliesaz.mcpserved.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hereliesaz.mcpserved.grant.GrantStore
import com.hereliesaz.mcpserved.transport.Scope

/**
 * Per-package authorization, laid out like a launcher folder.
 *
 * The folder shows the apps that are in it, as icons. A tile in the folder opens that app's
 * permissions; long-pressing it offers Remove. The last tile, "Add apps", opens a picker with
 * search and checkboxes, the same way every launcher adds apps to a folder.
 *
 * The list is still the security model in its entirety. There is no denylist of sensitive
 * applications, because a denylist enumerates badness and is wrong the moment something is
 * installed or rebranded. Nothing is reachable until it is in the folder with a scope, and an
 * empty folder renders the whole service inert. Adding an app is the explicit decision; the
 * picker states what the added apps may do and for how long before anything is granted.
 */
@Composable
fun GrantsScreen(vm: MainViewModel) {
    val apps by vm.apps.collectAsState()
    var editing by remember { mutableStateOf<MainViewModel.AppRow?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmRevokeAll by remember { mutableStateOf(false) }

    val folder = remember(apps) { GrantsModel.authorized(apps) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(16.dp))

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (folder.isEmpty()) "Nothing authorized" else "${folder.size} authorized",
                style = MaterialTheme.typography.displaySmall
            )
            if (folder.isNotEmpty()) {
                TextButton(onClick = { confirmRevokeAll = true }) {
                    Text("Revoke all", color = DeniedRed)
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            if (folder.isEmpty()) {
                "An empty folder means MCPserved can't touch anything. Add the apps you want a model to use."
            } else {
                "Tap an app for its permissions. Press and hold to remove it."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))

        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
        ) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(88.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(folder, key = { it.pkg }) { row ->
                    AppTile(
                        row = row,
                        onOpen = { editing = row },
                        onRemove = { vm.setScopes(row.pkg, emptySet(), null) },
                    )
                }
                item(key = "add") { AddTile(onClick = { adding = true }) }
            }
        }
    }

    editing?.let { row ->
        ScopeDialog(
            row = row,
            onDismiss = { editing = null },
            onConfirm = { scopes, ttl ->
                vm.setScopes(row.pkg, scopes, ttl)
                editing = null
            }
        )
    }

    if (adding) {
        AddAppsPicker(
            apps = apps,
            onDismiss = { adding = false },
            onAdd = { pkgs, scopes, ttl ->
                vm.grantMany(pkgs, scopes, ttl)
                adding = false
            }
        )
    }

    if (confirmRevokeAll) {
        AlertDialog(
            onDismissRequest = { confirmRevokeAll = false },
            title = { Text("Revoke everything?") },
            text = {
                Text(
                    "Every grant is removed. Any live session immediately loses " +
                        "access to all packages."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.revokeAll()
                    confirmRevokeAll = false
                }) { Text("Revoke", color = DeniedRed) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRevokeAll = false }) { Text("Cancel") }
            }
        )
    }
}

/** One app in the folder: its icon and name; tap for permissions, long-press for Remove. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppTile(row: MainViewModel.AppRow, onOpen: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onOpen, onLongClick = { menu = true })
                .padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AppIcon(row.pkg, size = 56.dp)
            Spacer(Modifier.height(6.dp))
            Text(
                row.label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                row.scopes.joinToString(" ") { it.name.take(3) },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Permissions") }, onClick = { menu = false; onOpen() })
            DropdownMenuItem(
                text = { Text("Remove", color = DeniedRed) },
                onClick = { menu = false; onRemove() }
            )
        }
    }
}

/** The folder's last tile, like the plus in a launcher folder. */
@Composable
private fun AddTile(onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .size(56.dp)
                .background(MaterialTheme.colorScheme.background, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Filled.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(6.dp))
        Text("Add apps", style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
    }
}

/**
 * The picker: search, tick apps, choose what they may do and for how long, then Add. Everything
 * the model could reach is stated here, before anything is granted.
 */
@Composable
private fun AddAppsPicker(
    apps: List<MainViewModel.AppRow>,
    onDismiss: () -> Unit,
    onAdd: (Set<String>, Set<Scope>, Int?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    var categories by remember { mutableStateOf(emptySet<AppCategory>()) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var scopes by remember { mutableStateOf(GrantStore.INTERACT) }
    var bounded by remember { mutableStateOf(true) }

    val candidates = remember(apps) { apps.filter { it.scopes.isEmpty() } }
    val rows = remember(apps, query, showSystem, categories) {
        GrantsModel.addable(apps, query, showSystem, categories)
    }
    val presentCategories = remember(candidates) { GrantsModel.presentCategories(candidates) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "Close")
                    }
                    Text("Add apps", style = MaterialTheme.typography.titleLarge)
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search apps") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                )

                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = showSystem,
                        onClick = { showSystem = !showSystem },
                        label = { Text("System apps") }
                    )
                    presentCategories.forEach { cat ->
                        FilterChip(
                            selected = cat in categories,
                            onClick = {
                                categories = if (cat in categories) categories - cat else categories + cat
                            },
                            label = { Text(cat.label) }
                        )
                    }
                }

                if (rows.isEmpty()) {
                    Text(
                        if (candidates.isEmpty()) "Every app is already in the folder."
                        else "No apps match.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp)
                    )
                }

                LazyColumn(Modifier.weight(1f)) {
                    items(rows, key = { it.pkg }) { row ->
                        val checked = row.pkg in selected
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selected = if (checked) selected - row.pkg else selected + row.pkg
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AppIcon(row.pkg, size = 40.dp)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(row.label, style = MaterialTheme.typography.titleMedium)
                                val tags = buildList {
                                    if (row.isSystem) add("System")
                                    addAll(row.permissionTags.map { it.label })
                                }
                                Text(
                                    if (tags.isEmpty()) row.pkg else tags.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Checkbox(checked = checked, onCheckedChange = null)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    }
                }

                Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            "They may",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Scope.entries.forEach { scope ->
                                FilterChip(
                                    selected = scope in scopes,
                                    onClick = {
                                        scopes = if (scope in scopes) scopes - scope else scopes + scope
                                    },
                                    label = { Text(scope.name.lowercase().replaceFirstChar { it.uppercase() }) }
                                )
                            }
                            FilterChip(
                                selected = bounded,
                                onClick = { bounded = !bounded },
                                label = { Text(if (bounded) "For 1 hour" else "Until removed") }
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { onAdd(selected, scopes, if (bounded) 3600 else null) },
                            enabled = selected.isNotEmpty() && scopes.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                when (selected.size) {
                                    0 -> "Choose apps to add"
                                    1 -> "Add 1 app"
                                    else -> "Add ${selected.size} apps"
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Scope selection for one package.
 *
 * Scopes are individually selectable rather than offered only as presets. The
 * presets cover the common cases, but the difference between observing an
 * application and typing into it is exactly the distinction a user might want to
 * draw for one particular app, and collapsing it into three tiers would remove
 * the only reason to have separate scopes at all.
 */
@Composable
private fun ScopeDialog(
    row: MainViewModel.AppRow,
    onDismiss: () -> Unit,
    onConfirm: (Set<Scope>, Int?) -> Unit
) {
    var selected by remember { mutableStateOf(row.scopes) }
    var bounded by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(row.label) },
        text = {
            Column {
                Text(
                    row.pkg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))

                Scope.entries.forEach { scope ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = scope in selected,
                            onClick = {
                                selected = if (scope in selected) selected - scope
                                else selected + scope
                            },
                            label = { Text(scope.name) }
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            describe(scope),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                FilterChip(
                    selected = bounded,
                    onClick = { bounded = !bounded },
                    label = { Text(if (bounded) "1 hour" else "Until revoked") }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selected, if (bounded) 3600 else null) }) {
                Text(if (selected.isEmpty()) "Revoke" else "Grant")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

private fun describe(scope: Scope): String = when (scope) {
    Scope.OBSERVE -> "read the screen and notifications"
    Scope.INTERACT -> "tap, swipe, scroll, press keys"
    Scope.TYPE -> "enter text and set the clipboard"
    Scope.LAUNCH -> "bring this app to the foreground"
    Scope.SHELL -> "run shell commands while this app is open"
}
