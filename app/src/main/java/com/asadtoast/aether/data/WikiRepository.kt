package com.asadtoast.aether.data

import android.content.Context
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

@JsonClass(generateAdapter = true)
data class TagWikiEntity(
    val tagName: String,
    val domain: String = "my tags",
    val description: String = "",
    val aliases: List<String> = emptyList(),
    val references: List<WikiReference> = emptyList(),
    val count: Long = 0L,
    val lastUpdated: Long = System.currentTimeMillis()
)

@JsonClass(generateAdapter = true)
data class WikiReference(
    val siteName: String,
    val url: String,
    val originalTag: String = "",
    val romaji: String = ""
)

@JsonClass(generateAdapter = true)
data class TagWikiBackup(
    val wikiEntries: List<TagWikiEntity>,
    val mutedTags: List<String> = emptyList()
)

class WikiRepository(context: Context, private val settingsManager: SettingsManager) {

    private val file = File(context.filesDir, "hydrus_wiki.json")
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()

    private val backupAdapter = moshi.adapter(TagWikiBackup::class.java)

    private val _allWikiEntries = MutableStateFlow<List<TagWikiEntity>>(emptyList())
    val allWikiEntries = combine(_allWikiEntries, settingsManager.tagDomainFlow) { entries, domain ->
        entries.filter { it.domain == domain }
    }

    private val _mutedTags = MutableStateFlow<Set<String>>(emptySet())
    val mutedTags = _mutedTags.asStateFlow()

    private val mutex = Mutex()
    private val scope = CoroutineScope(Dispatchers.IO)

    init {
        scope.launch { loadWiki() }
    }

    private suspend fun loadWiki() = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (file.exists()) {
                try {
                    val json = file.readText()
                    val backup = backupAdapter.fromJson(json) ?: TagWikiBackup(emptyList())
                    _allWikiEntries.value = backup.wikiEntries.sortedBy { it.tagName }
                    _mutedTags.value = backup.mutedTags.toSet()
                } catch (_: Exception) {
                    _allWikiEntries.value = emptyList()
                    _mutedTags.value = emptySet()
                }
            }
        }
    }

    suspend fun saveWikiEntry(tagName: String, description: String, aliases: List<String>, references: List<WikiReference>, count: Long) {
        val currentDomain = settingsManager.currentTagDomain.ifBlank { settingsManager.tagDomainFlow.first() }
        val newEntry = TagWikiEntity(
            tagName = tagName.lowercase().trim(),
            domain = currentDomain,
            description = description.trim(),
            aliases = aliases.map { it.trim() }.filter { it.isNotEmpty() },
            references = references.filter { it.siteName.isNotBlank() || it.url.isNotBlank() },
            count = count
        )

        mutex.withLock {
            val currentList = _allWikiEntries.value.toMutableList()
            currentList.removeAll { it.tagName == newEntry.tagName && it.domain == currentDomain }
            currentList.add(newEntry)
            currentList.sortBy { it.tagName }
            updateStateAndSaveUnsafe(entries = currentList)
        }
    }

    suspend fun deleteWikiEntry(tagName: String) {
        val currentDomain = settingsManager.currentTagDomain.ifBlank { settingsManager.tagDomainFlow.first() }
        mutex.withLock {
            val currentList = _allWikiEntries.value.toMutableList()
            currentList.removeAll { it.tagName == tagName && it.domain == currentDomain }
            updateStateAndSaveUnsafe(entries = currentList)
        }
    }

    suspend fun toggleMuteTag(tagName: String) {
        mutex.withLock {
            val currentMuted = _mutedTags.value.toMutableSet()
            if (currentMuted.contains(tagName)) {
                currentMuted.remove(tagName)
            } else {
                currentMuted.add(tagName)
            }
            updateStateAndSaveUnsafe(muted = currentMuted)
        }
    }

    suspend fun setMutedTags(tags: Set<String>) {
        mutex.withLock {
            updateStateAndSaveUnsafe(muted = tags)
        }
    }

    suspend fun syncTagsFromServer(rawApiTags: List<TagSuggestion>) {
        val currentDomain = settingsManager.currentTagDomain.ifBlank { settingsManager.tagDomainFlow.first() }
        val apiTags = rawApiTags.distinctBy { it.value }
        val incomingTagsMap = apiTags.associateBy { it.value }

        mutex.withLock {
            val currentList = _allWikiEntries.value.toMutableList()
            var changed = false

            for (i in currentList.indices) {
                val existing = currentList[i]
                if (existing.domain != currentDomain) continue

                val incoming = incomingTagsMap[existing.tagName]

                val updatedAliases = if (existing.tagName.startsWith("system:") && existing.aliases.isEmpty()) {
                    listOf(existing.tagName.removePrefix("system:"))
                } else {
                    existing.aliases
                }

                if (incoming != null) {
                    val newCount = incoming.count.toLong()
                    if (existing.count != newCount || existing.aliases != updatedAliases) {
                        currentList[i] = existing.copy(count = newCount, aliases = updatedAliases)
                        changed = true
                    }
                } else {
                    if (existing.count != 0L || existing.aliases != updatedAliases) {
                        currentList[i] = existing.copy(count = 0L, aliases = updatedAliases)
                        changed = true
                    }
                }
            }

            val existingNamesInDomain = currentList.asSequence().filter { it.domain == currentDomain }.map { it.tagName }.toSet()
            for (apiTag in apiTags) {
                if (!existingNamesInDomain.contains(apiTag.value)) {
                    val defaultAliases = if (apiTag.value.startsWith("system:")) {
                        listOf(apiTag.value.removePrefix("system:"))
                    } else {
                        emptyList()
                    }

                    currentList.add(TagWikiEntity(
                        tagName = apiTag.value,
                        domain = currentDomain,
                        count = apiTag.count.toLong(),
                        aliases = defaultAliases
                    ))
                    changed = true
                }
            }

            if (changed || currentList.size != _allWikiEntries.value.size) {
                currentList.sortBy { it.tagName }
                updateStateAndSaveUnsafe(entries = currentList)
            }
        }
    }

    suspend fun restoreWikiFromJson(json: String, merge: Boolean): Boolean {
        return try {
            val importedBackup = withContext(Dispatchers.Default) { backupAdapter.fromJson(json) } ?: return false

            mutex.withLock {
                val currentMuted = if (merge) _mutedTags.value.toMutableSet() else mutableSetOf()
                currentMuted.addAll(importedBackup.mutedTags)

                val finalList = if (merge) {
                    val mapByKey = _allWikiEntries.value.associateBy { it.domain to it.tagName }.toMutableMap()
                    for (newEntry in importedBackup.wikiEntries) {
                        val key = newEntry.domain to newEntry.tagName
                        val existing = mapByKey[key]
                        if (existing != null) {
                            mapByKey[key] = newEntry.copy(count = existing.count)
                        } else {
                            mapByKey[key] = newEntry.copy(count = 0L)
                        }
                    }
                    mapByKey.values.sortedBy { it.tagName }
                } else {
                    importedBackup.wikiEntries.map { it.copy(count = 0L) }.sortedBy { it.tagName }
                }

                updateStateAndSaveUnsafe(entries = finalList, muted = currentMuted)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun updateExistingTagCounts(apiTags: List<TagSuggestion>) {
        if (apiTags.isEmpty()) return
        val currentDomain = settingsManager.currentTagDomain.ifBlank { settingsManager.tagDomainFlow.first() }
        val apiMap = apiTags.associateBy { it.value }

        mutex.withLock {
            val currentList = _allWikiEntries.value.toMutableList()
            var changed = false

            for (i in currentList.indices) {
                val existing = currentList[i]
                if (existing.domain != currentDomain) continue
                val apiTag = apiMap[existing.tagName] ?: continue
                val newCount = apiTag.count.toLong()
                if (existing.count != newCount) {
                    currentList[i] = existing.copy(count = newCount)
                    changed = true
                }
            }

            if (changed) {
                updateStateAndSaveUnsafe(entries = currentList)
            }
        }
    }

    private suspend fun updateStateAndSaveUnsafe(
        entries: List<TagWikiEntity> = _allWikiEntries.value,
        muted: Set<String> = _mutedTags.value
    ) {
        _allWikiEntries.value = entries
        _mutedTags.value = muted

        withContext(Dispatchers.IO) {
            val backup = TagWikiBackup(wikiEntries = entries, mutedTags = muted.toList())
            file.writeText(backupAdapter.toJson(backup))
        }
    }
}