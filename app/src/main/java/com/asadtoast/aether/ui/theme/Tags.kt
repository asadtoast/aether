package com.asadtoast.aether.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.asadtoast.aether.data.TagSuggestion

// tag colors
fun getNamespaceColor(tag: String): Color {
    val namespace = if (tag.contains(":")) tag.substringBefore(":").lowercase() else ""
    return when (namespace) {
        // soft red
        "creator" -> Color(0xFFE57373)
        "artist" -> Color(0xFFE57373)
        "studio" -> Color(0xFFE57373)
        // soft purple
        "series" -> Color(0xFFBA68C8)
        "copyright" -> Color(0xFFBA68C8)
        // soft teal / cyan for sequences & pools
        "comic", "manga", "doujinshi", "pool", "set", "sequences" -> Color(0xFF4DD0E1)
        // soft green
        "character" -> Color(0xFF81C784)
        "person" -> Color(0xFF81C784)
        // soft blue-grey for pages
        "page", "pages" -> Color(0xFF90A4AE)
        // soft yellow
        "system" -> Color(0xFFFFB74D)
        "meta" -> Color(0xFFFFB74D)

        // default soft blue
        else -> Color(0xFF64B5F6)
    }
}

fun extractActiveTagQuery(value: TextFieldValue, allowNegativePrefix: Boolean = true): String {
    val text = value.text
    val cursor = value.selection.end.coerceIn(0, text.length)
    val lastComma = text.lastIndexOf(',', cursor - 1)
    val currentWord = text.substring(lastComma + 1, cursor).trimStart()
    return if (allowNegativePrefix) currentWord.removePrefix("-") else currentWord
}

fun applyTagSuggestion(
    currentValue: TextFieldValue,
    suggestion: TagSuggestion,
    preserveNegativePrefix: Boolean = true
): TextFieldValue {
    val text = currentValue.text
    val cursor = currentValue.selection.end.coerceIn(0, text.length)
    val lastComma = text.lastIndexOf(',', cursor - 1)
    val nextComma = text.indexOf(',', cursor).let { if (it == -1) text.length else it }

    val before = if (lastComma == -1) "" else text.substring(0, lastComma + 1) + " "
    val after = text.substring(nextComma)

    val currentWord = text.substring(lastComma + 1, cursor).trimStart()
    val prefix = if (preserveNegativePrefix && currentWord.startsWith("-")) "-" else ""
    val cleanTag = suggestion.actualTag

    val newText = if (after.isEmpty()) {
        "$before$prefix$cleanTag, "
    } else {
        "$before$prefix$cleanTag$after"
    }

    val newCursor = if (after.isEmpty()) newText.length else (before.length + prefix.length + cleanTag.length)

    return TextFieldValue(
        text = newText,
        selection = TextRange(newCursor)
    )
}

@Composable
fun TagSuggestionsDropdown(
    expanded: Boolean,
    suggestions: List<TagSuggestion>,
    onDismissRequest: () -> Unit,
    onSuggestionSelected: (TagSuggestion) -> Unit,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 220.dp,
    maxItems: Int = 30
) {
    AnimatedVisibility(
        visible = expanded && suggestions.isNotEmpty(),
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top)
    ) {
        Card(
            modifier = modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .heightIn(max = maxHeight),
            shape = RoundedCornerShape(12.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                val visibleItems = suggestions.take(maxItems)
                items(visibleItems) { suggestion ->
                    val resolvedTag = suggestion.actualTag
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSuggestionSelected(suggestion) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = suggestion.value,
                            color = getNamespaceColor(resolvedTag),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (suggestion.displayCount > 0) {
                            Text(
                                text = "(${suggestion.displayCount})",
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                fontWeight = FontWeight.Medium,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                    )
                }
            }
        }
    }
}