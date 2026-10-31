package com.asadtoast.aether.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.asadtoast.aether.viewmodel.AetherViewModel
import com.asadtoast.aether.viewmodel.GalleryUiState


@Composable
fun GallerySearchBar(
    viewModel: AetherViewModel,
    uiState: GalleryUiState,
    focusManager: FocusManager
) {
    val isPrivacyKeyboardEnabled by viewModel.isPrivacyKeyboard.collectAsState()

    var tagSuggestions by remember { mutableStateOf(emptyList<com.asadtoast.aether.data.TagSuggestion>()) }
    val keyboardController = LocalSoftwareKeyboardController.current

    var searchTextFieldValue by remember {
        mutableStateOf(TextFieldValue(text = uiState.searchQuery))
    }

    LaunchedEffect(uiState.searchQuery) {
        if (uiState.searchQuery != searchTextFieldValue.text) {
            searchTextFieldValue = TextFieldValue(
                text = uiState.searchQuery,
                selection = TextRange(uiState.searchQuery.length)
            )
        }
    }

    // state to manage the visibility of tag suggestions
    var showSuggestions by remember { mutableStateOf(searchTextFieldValue.text.isNotEmpty()) }

    LaunchedEffect(searchTextFieldValue.text, searchTextFieldValue.selection) {
        val query = com.asadtoast.aether.ui.theme.extractActiveTagQuery(searchTextFieldValue)
        if (query.length >= 2) {
            kotlinx.coroutines.delay(300)
            tagSuggestions = viewModel.fetchTagSuggestions(query)
        } else {
            tagSuggestions = emptyList()
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        key(isPrivacyKeyboardEnabled) {
            OutlinedTextField(
                value = searchTextFieldValue,
                onValueChange = { newTextFieldValue ->
                    searchTextFieldValue = newTextFieldValue

                    // fetch tag suggestions if text contains a non-comma character or is not ending with ","
                    val trimmedText = newTextFieldValue.text.trim()
                    showSuggestions =
                        trimmedText.isNotEmpty() && !trimmedText.trimEnd().endsWith(",")
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                label = { Text("Tags") },
                singleLine = true,
                maxLines = 1,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Unspecified,
                    autoCorrectEnabled = !isPrivacyKeyboardEnabled,
                    keyboardType = if (isPrivacyKeyboardEnabled) KeyboardType.Password else KeyboardType.Text,
                    imeAction = ImeAction.Search
                ),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        showSuggestions = false
                        tagSuggestions = emptyList()
                        viewModel.fetchGallery(searchTextFieldValue.text)
                        keyboardController?.hide()
                        focusManager.clearFocus()
                    }
                ),
                trailingIcon = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        if (searchTextFieldValue.text.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    searchTextFieldValue = TextFieldValue(text = "")
                                    tagSuggestions = emptyList()
                                    viewModel.fetchGallery("")
                                }
                            ) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear search")
                            }
                        }
                        IconButton(
                            onClick = {
                                showSuggestions = false
                                tagSuggestions = emptyList()
                                viewModel.fetchGallery(searchTextFieldValue.text)
                                keyboardController?.hide()
                                focusManager.clearFocus()
                            }
                        ) {
                            Icon(Icons.Default.Search, contentDescription = "Search")
                        }
                    }
                }
            )
        }

        com.asadtoast.aether.ui.theme.TagSuggestionsDropdown(
            expanded = showSuggestions && tagSuggestions.isNotEmpty() && searchTextFieldValue.text.isNotEmpty(),
            suggestions = tagSuggestions,
            onDismissRequest = {
                showSuggestions = false
                tagSuggestions = emptyList()
            },
            modifier = Modifier.padding(horizontal = 16.dp),
            maxHeight = 250.dp,
            onSuggestionSelected = { suggestion ->
                searchTextFieldValue = com.asadtoast.aether.ui.theme.applyTagSuggestion(
                    searchTextFieldValue,
                    suggestion
                )
                tagSuggestions = emptyList()
                showSuggestions = false
            }
        )
    }
}