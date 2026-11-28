package com.asadtoast.aether.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.asadtoast.aether.viewmodel.AetherViewModel

@Composable
fun GalleryTopBar(
    viewModel: AetherViewModel,
    uiState: com.asadtoast.aether.viewmodel.GalleryUiState,
    navController: NavController,
    isSelectionMode: Boolean,
    selectedFiles: Set<Long>,
    onSelectionModeChange: (Boolean) -> Unit,
    onOpenWiki: () -> Unit,
    onOpenSettings: () -> Unit,
    onEditTags: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val isPrivacyKeyboard by viewModel.isPrivacyKeyboard.collectAsState()
    var showUploadDialog by remember { mutableStateOf(false) }
    var selectedUris by remember { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    var deleteAfterUpload by remember { mutableStateOf(false) }
    var forceReupload by remember { mutableStateOf(false) }
    var batchUploadTags by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue("")) }
    var isSequenceUpload by remember { mutableStateOf(false) }
    val sequenceNamespaces by viewModel.sequenceNamespaces.collectAsState()
    val pageNamespace by viewModel.pageNamespace.collectAsState()
    var selectedSeqNamespace by remember(sequenceNamespaces) {
        mutableStateOf(sequenceNamespaces.firstOrNull() ?: "comic")
    }
    var sequenceTitle by remember { mutableStateOf("") }
    var linkAsAlternates by remember { mutableStateOf(false) }
    val privacyKeyboardOptions = remember(isPrivacyKeyboard) {
        androidx.compose.foundation.text.KeyboardOptions(
            capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None,
            autoCorrectEnabled = !isPrivacyKeyboard,
            keyboardType = if (isPrivacyKeyboard) androidx.compose.ui.text.input.KeyboardType.Password else androidx.compose.ui.text.input.KeyboardType.Text
        )
    }
    val filePickerLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedUris = uris
        }
    }

    if (showUploadDialog) {
        var uploadTagSuggestions by remember {
            mutableStateOf<List<com.asadtoast.aether.data.TagSuggestion>>(emptyList())
        }
        var isTitleCollision by remember { mutableStateOf(false) }
        var isCheckingCollision by remember { mutableStateOf(false) }

        LaunchedEffect(isSequenceUpload, selectedSeqNamespace, sequenceTitle) {
            if (isSequenceUpload && sequenceTitle.isNotBlank()) {
                isCheckingCollision = true
                kotlinx.coroutines.delay(400)
                isTitleCollision = viewModel.checkSequenceExists(selectedSeqNamespace, sequenceTitle)
                isCheckingCollision = false
            } else {
                isTitleCollision = false
                isCheckingCollision = false
            }
        }

        LaunchedEffect(batchUploadTags.text, batchUploadTags.selection) {
            val query = com.asadtoast.aether.ui.theme.extractActiveTagQuery(batchUploadTags)

            if (query.length >= 2) {
                kotlinx.coroutines.delay(300)
                uploadTagSuggestions = viewModel.fetchTagSuggestions(query)
            } else {
                uploadTagSuggestions = emptyList()
            }
        }

        val resetUploadDialog = {
            showUploadDialog = false
            selectedUris = emptyList()
            forceReupload = false
            batchUploadTags = androidx.compose.ui.text.input.TextFieldValue("")
            uploadTagSuggestions = emptyList()
            isSequenceUpload = false
            sequenceTitle = ""
            linkAsAlternates = false
            isTitleCollision = false
            isCheckingCollision = false
        }

        AlertDialog(
            onDismissRequest = resetUploadDialog,
            title = { Text("Upload Files") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = { filePickerLauncher.launch(arrayOf("*/*")) }) {
                        Text("Select Files")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("${selectedUris.size} files selected")
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = deleteAfterUpload,
                            onCheckedChange = { deleteAfterUpload = it }
                        )
                        Text("Delete original files after upload")
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = forceReupload,
                            onCheckedChange = { forceReupload = it }
                        )
                        Text("Force reupload if previously deleted")
                    }

                    if (selectedUris.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Column(modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = batchUploadTags,
                                onValueChange = { batchUploadTags = it },
                                label = { Text("Tags to add on import (comma separated)") },
                                placeholder = { Text("creator:someone, series:something") },
                                keyboardOptions = privacyKeyboardOptions,
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 2,
                                maxLines = 4
                            )
                            com.asadtoast.aether.ui.theme.TagSuggestionsDropdown(
                                expanded = uploadTagSuggestions.isNotEmpty(),
                                suggestions = uploadTagSuggestions,
                                onDismissRequest = { uploadTagSuggestions = emptyList() },
                                maxHeight = 200.dp,
                                onSuggestionSelected = { suggestion ->
                                    batchUploadTags = com.asadtoast.aether.ui.theme.applyTagSuggestion(batchUploadTags, suggestion)
                                    uploadTagSuggestions = emptyList()
                                }
                            )
                        }
                    }

                    if (selectedUris.size > 1) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = isSequenceUpload,
                                onCheckedChange = { isSequenceUpload = it }
                            )
                            Text("Upload as ordered sequence (${pageNamespace}:1..N)")
                        }

                        if (isSequenceUpload) {
                            Spacer(modifier = Modifier.height(4.dp))
                            var nsExpanded by remember { mutableStateOf(false) }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Box(modifier = Modifier.weight(0.42f)) {
                                    OutlinedTextField(
                                        value = selectedSeqNamespace,
                                        onValueChange = { selectedSeqNamespace = it },
                                        label = { Text("Namespace") },
                                        singleLine = true,
                                        keyboardOptions = privacyKeyboardOptions,
                                        trailingIcon = {
                                            IconButton(onClick = { nsExpanded = true }) {
                                                Icon(Icons.Default.ArrowDropDown, contentDescription = "Select namespace")
                                            }
                                        }
                                    )
                                    DropdownMenu(
                                        expanded = nsExpanded,
                                        onDismissRequest = { nsExpanded = false }
                                    ) {
                                        sequenceNamespaces.forEach { ns ->
                                            DropdownMenuItem(
                                                text = { Text(ns) },
                                                onClick = {
                                                    selectedSeqNamespace = ns
                                                    nsExpanded = false
                                                }
                                            )
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = sequenceTitle,
                                    onValueChange = { sequenceTitle = it },
                                    label = { Text("Title / Group") },
                                    placeholder = { Text("Optional") },
                                    singleLine = true,
                                    isError = isTitleCollision,
                                    supportingText = if (isTitleCollision) {
                                        { Text("Already exists in ${selectedSeqNamespace.trim().removeSuffix(":")}") }
                                    } else null,
                                    keyboardOptions = privacyKeyboardOptions,
                                    modifier = Modifier.weight(0.58f)
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = linkAsAlternates,
                                onCheckedChange = { linkAsAlternates = it }
                            )
                            Text("Link files as Hydrus Alternates")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (selectedUris.isNotEmpty()) {
                            viewModel.uploadFiles(
                                context = context.applicationContext,
                                uris = selectedUris,
                                deleteAfterUpload = deleteAfterUpload,
                                forceReupload = forceReupload,
                                batchTags = batchUploadTags.text,
                                isSequence = isSequenceUpload && selectedUris.size > 1,
                                sequenceNamespace = selectedSeqNamespace,
                                sequenceTitle = sequenceTitle,
                                linkAsAlternates = linkAsAlternates && selectedUris.size > 1
                            )
                        }
                        resetUploadDialog()
                    },
                    enabled = selectedUris.isNotEmpty() && (!isSequenceUpload || (!isTitleCollision && !isCheckingCollision))
                ) {
                    Text("Upload")
                }
            },
            dismissButton = {
                TextButton(onClick = resetUploadDialog) {
                    Text("Cancel", color = Color.Red)
                }
            }
        )
    }

    if (isSelectionMode) {
        var showLinkConfirmationDialog by remember { mutableStateOf(false) }

        if (showLinkConfirmationDialog) {
            AlertDialog(
                onDismissRequest = { showLinkConfirmationDialog = false },
                title = { Text("Link Files") },
                text = { Text("Are you sure you want to link ${selectedFiles.size} files? This action cannot be easily undone from the app.") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.linkMultipleFiles(selectedFiles)
                            onSelectionModeChange(false)
                            showLinkConfirmationDialog = false
                        }
                    ) {
                        Text("Link")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showLinkConfirmationDialog = false }) {
                        Text("Cancel")
                    }
                }
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onSelectionModeChange(false) }) {
                    Icon(Icons.Default.Close, contentDescription = "Cancel")
                }
                Text(
                    text = "${selectedFiles.size} selected",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(onClick = onEditTags) {
                    Icon(Icons.AutoMirrored.Filled.Label, contentDescription = "Edit Tags", tint = MaterialTheme.colorScheme.primary)
                }

                IconButton(
                    onClick = { showLinkConfirmationDialog = true },
                    enabled = selectedFiles.size > 1
                ) {
                    Icon(
                        imageVector = Icons.Default.Link,
                        contentDescription = "Link Files",
                        tint = if (selectedFiles.size > 1) MaterialTheme.colorScheme.primary else Color.Gray
                    )
                }

                if (!uiState.isTrashMode) {
                    IconButton(onClick = {
                        viewModel.trashMultipleFiles(selectedFiles)
                        onSelectionModeChange(false)
                    }) {
                        Icon(Icons.Default.Delete, contentDescription = "Trash", tint = Color.Red)
                    }
                }

                var showSelectionMenu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { showSelectionMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(
                        expanded = showSelectionMenu,
                        onDismissRequest = { showSelectionMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Archive") },
                            onClick = {
                                showSelectionMenu = false
                                viewModel.archiveMultipleFiles(selectedFiles)
                                onSelectionModeChange(false)
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = Color.Green
                                )
                            }
                        )

                        DropdownMenuItem(
                            text = { Text("To Inbox") },
                            onClick = {
                                showSelectionMenu = false
                                viewModel.inboxMultipleFiles(selectedFiles)
                                onSelectionModeChange(false)
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.MoveToInbox,
                                    contentDescription = null,
                                    tint = Color(0xFF64B5F6)
                                )
                            }
                        )
                    }
                }
            }
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onOpenWiki) {
                Icon(
                    imageVector = Icons.AutoMirrored.Default.MenuBook,
                    contentDescription = "Open wiki"
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val sortText = when (uiState.sortType) {
                    0 -> "File size"
                    1 -> "Duration"
                    2 -> "Imported date"
                    20 -> "Hash (alph)"
                    15 -> "Framerate"
                    4 -> "Random"
                    else -> "Sort"
                }
                val isRandomActive = uiState.sortType == 4

                IconToggleButton(
                    checked = uiState.isTrashMode,
                    onCheckedChange = { isChecked ->
                        viewModel.fetchGallery(
                            tagsText = uiState.searchQuery,
                            sortType = uiState.sortType,
                            sortAscending = uiState.isAscending,
                            isTrash = isChecked
                        )
                    }
                ) {
                    Icon(
                        imageVector = if (uiState.isTrashMode) Icons.Filled.Delete else Icons.Outlined.Delete,
                        contentDescription = "Alternate trash",
                        tint = if (uiState.isTrashMode) Color.Red else Color.White
                    )
                }

                IconButton(
                    onClick = {
                        val newAscending = if (!isRandomActive) !uiState.isAscending else uiState.isAscending
                        viewModel.fetchGallery(
                            tagsText = uiState.searchQuery,
                            sortType = uiState.sortType,
                            sortAscending = newAscending,
                            isTrash = uiState.isTrashMode
                        )
                    }
                ) {
                    Icon(
                        imageVector = if (isRandomActive) Icons.Default.Refresh else if (uiState.isAscending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                        contentDescription = if (isRandomActive) "Reload" else "Change arrow direction",
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }

                var displayMenu by remember { mutableStateOf(false) }
                Box {
                    TextButton(
                        onClick = { displayMenu = true },
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Text(
                            text = sortText,
                            color = MaterialTheme.colorScheme.onBackground,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 90.dp)
                        )
                        Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = MaterialTheme.colorScheme.onBackground)
                    }

                    DropdownMenu(expanded = displayMenu, onDismissRequest = { displayMenu = false }) {
                        val sortOptions = listOf(
                            "Imported date" to 2, "Hash (Alph)" to 20, "File size" to 0,
                            "Duration" to 1, "Framerate" to 15, "Random" to 4
                        )
                        sortOptions.forEach { (label, type) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                onClick = {
                                    displayMenu = false
                                    viewModel.fetchGallery(
                                        tagsText = uiState.searchQuery,
                                        sortType = type,
                                        sortAscending = uiState.isAscending,
                                        isTrash = uiState.isTrashMode
                                    )
                                }
                            )
                        }
                    }
                }

                var showMenu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Views")
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Upload files") },
                            onClick = {
                                showMenu = false
                                showUploadDialog = true
                            },
                            leadingIcon = { Icon(Icons.Default.Upload, contentDescription = null) }
                        )
                        DropdownMenuItem(
                            text = { Text("Archive / Delete") },
                            onClick = {
                                showMenu = false
                                viewModel.setReviewMode(true)
                            },
                            leadingIcon = { Icon(Icons.Default.ViewCarousel, contentDescription = null) }
                        )
                        DropdownMenuItem(
                            text = { Text("Duplicate processing") },
                            onClick = {
                                showMenu = false
                                navController.navigate("duplicate_processing")
                            },
                            leadingIcon = { Icon(Icons.Default.FilterNone, contentDescription = null) }
                        )
                        DropdownMenuItem(
                            text = { Text("Group duplicate processing") },
                            onClick = {
                                showMenu = false
                                navController.navigate("group_duplicate_processing")
                            },
                            leadingIcon = { Icon(Icons.Default.Collections, contentDescription = null) }
                        )
                    }
                }

                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings")
                }
            }
        }
    }
}