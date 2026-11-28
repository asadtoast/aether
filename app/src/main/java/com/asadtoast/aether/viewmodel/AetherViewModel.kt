package com.asadtoast.aether.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.asadtoast.aether.data.AddTagsRequest
import com.asadtoast.aether.data.FileMetadata
import com.asadtoast.aether.data.HydrusRepository
import com.asadtoast.aether.data.ScraperSource
import com.asadtoast.aether.data.SettingsManager
import com.asadtoast.aether.data.TagSuggestion
import com.asadtoast.aether.data.TagWikiEntity
import com.asadtoast.aether.data.WikiRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.filter
import com.asadtoast.aether.data.HydrusPagingSource
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import kotlin.coroutines.cancellation.CancellationException

sealed class UiEvent {
    data class ShowToast(val message: String) : UiEvent()
}

sealed class BooruScrapeState {
    object Idle : BooruScrapeState()
    object Loading : BooruScrapeState()
    data class Success(val tags: List<com.asadtoast.aether.data.ParsedTag>) : BooruScrapeState()
    data class Error(val message: String) : BooruScrapeState()
}
data class GalleryUiState(
    val isLoading: Boolean = false,
    val isTrashMode: Boolean = false,
    val searchQuery: String = "",
    val sortType: Int = 2,
    val isAscending: Boolean = false,
    val totalFilesCount: Int = 0,
    val isReviewMode: Boolean = false,
    val reviewIndex: Int = 0,
    val isProcessingBatch: Boolean = false,
    val batchOperationMessage: String = "",
    val batchProgress: Int = 0,
    val batchTotal: Int = 0,
    val gifAutoLoop: Boolean = true,
    val showUploadResults: Boolean = false,
    val uploadSuccessCount: Int = 0,
    val uploadDuplicateCount: Int = 0,
    val uploadErrorCount: Int = 0,
    val uploadErrors: List<Pair<String, String>> = emptyList()
)

class AetherViewModel(
    private val wikiRepo: WikiRepository,
    private val settingsManager: SettingsManager,
    private val hydrusRepository: HydrusRepository,
    private val booruRepository: com.asadtoast.aether.data.BooruRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(GalleryUiState())
    val uiState = _uiState.asStateFlow()

    private val _searchTrigger = MutableStateFlow(0)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val pagedImages: Flow<PagingData<FileMetadata>> = _searchTrigger
        .flatMapLatest {
            val snapshotIds = currentActiveIds
            if (snapshotIds.isEmpty()) {
                flowOf(PagingData.empty<FileMetadata>())
            } else {
                val pagerFlow = Pager(
                    config = PagingConfig(pageSize = 30, enablePlaceholders = false),
                    pagingSourceFactory = {
                        HydrusPagingSource(hydrusRepository, currentActiveIds).also { currentPagingSource = it }
                    }
                ).flow

                combine(
                    pagerFlow,
                    _hidePdf,
                    _hidePsd,
                    _hideZip,
                    _hideVideos
                ) { pagingData, hidePdf, hidePsd, hideZip, hideVideos ->
                    pagingData.filter { file ->
                        val mimeStr = file.mime.lowercase()
                        val mimeInt = mimeStr.toIntOrNull() ?: -1

                        val isVideo = mimeInt in listOf(2, 3, 4, 8) || mimeStr.startsWith("video/") // hydrus video mimes
                        val isPdf = mimeInt == 14 || mimeStr.contains("pdf")
                        val isZip = mimeInt == 9 || mimeStr.contains("zip")
                        val isPsd = mimeInt == 16 || mimeStr.contains("photoshop") || mimeStr.contains("psd")

                        !(hidePdf && isPdf) && !(hidePsd && isPsd) && !(hideZip && isZip) && !(hideVideos && isVideo)
                    }
                }
            }
        }
        .cachedIn(viewModelScope)
    private var currentPagingSource: HydrusPagingSource? = null
    @Volatile
    private var currentActiveIds: List<Long> = emptyList()
    private var hasModifications = false


    private val _hidePdf = MutableStateFlow(false)
    private val _hidePsd = MutableStateFlow(false)
    private val _hideZip = MutableStateFlow(false)
    private val _hideVideos = MutableStateFlow(false)

    // event channel
    private val _uiEvents = MutableSharedFlow<UiEvent>()
    val uiEvents = _uiEvents.asSharedFlow()

    // index for horizontal pager
    private val _selectedImageIndex = MutableStateFlow<Int?>(null)
    val selectedImageIndex = _selectedImageIndex.asStateFlow()

    // state to save the actual tags currently being edited
    private val _currentImageTags = MutableStateFlow("")
    val currentImageTags = _currentImageTags.asStateFlow()
    private val _currentMimeType = MutableStateFlow("")

    // state for clipboard tags
    private val _clipboardTags = MutableStateFlow<List<String>>(emptyList())
    val clipboardTags = _clipboardTags.asStateFlow()

    // state for alternate files
    private val _currentAlternates = MutableStateFlow<List<FileMetadata>>(emptyList())
    val currentAlternates = _currentAlternates.asStateFlow()

    val sequenceNamespaces = settingsManager.sequenceNamespacesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = setOf("comic", "manga", "series", "doujin", "set")
    )

    val pageNamespace = settingsManager.pageNamespaceFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = "page"
    )
    val isPrivacyKeyboard = settingsManager.privacyKeyboardFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = true
    )
    val apiKey = settingsManager.apiKeyFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = ""
    )

    // state for viewing a specific alternate file directly
    private val _viewingAlternate = MutableStateFlow<FileMetadata?>(null)
    val viewingAlternate = _viewingAlternate.asStateFlow()

    // state to define if metadata is being loaded
    private val _isLoadingMetadata = MutableStateFlow(false)

    private var lastSearchQuery = ""
    private var galleryJob: kotlinx.coroutines.Job? = null
    private var batchJob: kotlinx.coroutines.Job? = null

    // database engine
    val allWikiEntries = wikiRepo.allWikiEntries.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    init {
        viewModelScope.launch { settingsManager.hidePdfFlow.distinctUntilChanged().collect { _hidePdf.value = it } }
        viewModelScope.launch { settingsManager.hidePsdFlow.distinctUntilChanged().collect { _hidePsd.value = it } }
        viewModelScope.launch { settingsManager.hideZipFlow.distinctUntilChanged().collect { _hideZip.value = it } }
        viewModelScope.launch { settingsManager.hideVideosFlow.distinctUntilChanged().collect { _hideVideos.value = it } }
        viewModelScope.launch { settingsManager.gifAutoLoopFlow.distinctUntilChanged().collect { loop -> _uiState.update { it.copy(gifAutoLoop = loop) } } }

        viewModelScope.launch {
            var isFirstLoad = true
            combine(settingsManager.fileDomainFlow, settingsManager.tagDomainFlow) { fileDomain, tagDomain ->
                fileDomain to tagDomain
            }.distinctUntilChanged().collect {
                if (isFirstLoad) {
                    isFirstLoad = false
                } else {
                    if (lastSearchQuery.isNotEmpty() || _uiState.value.isTrashMode) {
                        fetchGallery(tagsText = lastSearchQuery, isTrash = _uiState.value.isTrashMode)
                    }
                }
            }
        }
    }


    // datastore
    fun saveGifAutoLoop(loop: Boolean) {
        viewModelScope.launch { settingsManager.saveGifAutoLoop(loop) }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    // alias translation
    private fun translateTags(tags: List<String>): List<String> {
        return tags.map { inputTag ->
            val cleanTag = if (inputTag.contains("➔")) {
                inputTag.substringAfter("➔").trim()
            } else {
                inputTag.trim()
            }

            val wikiEntry = allWikiEntries.value.find { entry ->
                entry.tagName.equals(cleanTag, ignoreCase = true) ||
                        entry.aliases.any { it.equals(cleanTag, ignoreCase = true) }
            }
            wikiEntry?.tagName ?: cleanTag
        }.distinct()
    }
    fun fetchGallery(
        tagsText: String = "",
        sortType: Int = _uiState.value.sortType,
        sortAscending: Boolean = _uiState.value.isAscending,
        isTrash: Boolean = _uiState.value.isTrashMode
    ) {
        if (tagsText.isBlank() && !isTrash) {
            lastSearchQuery = ""
            currentActiveIds = emptyList()
            _searchTrigger.value += 1
            _uiState.update { it.copy(isLoading = false, totalFilesCount = 0, searchQuery = tagsText, sortType = sortType, isAscending = sortAscending, isTrashMode = false) }
            galleryJob?.cancel()
            return
        }
        galleryJob?.cancel()
        _uiState.update { it.copy(isLoading = true, searchQuery = tagsText, sortType = sortType, isAscending = sortAscending, isTrashMode = isTrash) }

        currentActiveIds = emptyList()
        _searchTrigger.value += 1

        if (tagsText.isNotEmpty()) {
            lastSearchQuery = tagsText
        }
        val activeTagsText = tagsText.ifEmpty { lastSearchQuery }

        galleryJob = viewModelScope.launch {
            try {
                // tag cleanup
                val baseTagsList = activeTagsText.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }

                // translate aliases to tags
                val translatedTagsList = translateTags(baseTagsList)

                // trash filter, applied to translated files
                val tagsList = if (isTrash) {
                    translatedTagsList.filter {
                        !it.equals("system:inbox", ignoreCase = true) &&
                                !it.equals("system:archive", ignoreCase = true)
                    }
                } else {
                    translatedTagsList
                }

                val targetService = if (isTrash) "trash" else null

                // network request
                val searchResponse = hydrusRepository.searchFiles(
                    tags = tagsList,
                    sortType = sortType,
                    sortAsc = sortAscending,
                    service = targetService
                )

                if (searchResponse.isSuccess) {
                    val response = searchResponse.getOrNull()!!
                    val fetchedIds = response.file_ids
                    currentActiveIds = fetchedIds
                    _uiState.update { it.copy(totalFilesCount = currentActiveIds.size) }

                    if (currentActiveIds.isNotEmpty()) {
                        _searchTrigger.value += 1
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error fetching gallery"))
            } finally {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }


    // gallery screen search functions
    fun selectImage(index: Int?) {
        _selectedImageIndex.value = index
    }

    // add tag to file function
    fun addTagsToImage(fileId: Long, tagsText: String) {
        viewModelScope.launch {
            try {
                val tagsList = tagsText.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                if (tagsList.isEmpty()) return@launch

                val translatedTags = translateTags(tagsList)
                val tagDomain = settingsManager.tagDomainFlow.first().ifBlank { "my tags" }
                val request = AddTagsRequest(file_id = fileId, service_names_to_tags = mapOf(tagDomain to translatedTags))

                val result = hydrusRepository.addTags(request)
                if (result.isSuccess) {
                    fetchExistingTagsForImage(fileId)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error adding tags"))
            }
        }
    }

    // copy clipboard
    fun copyTagsToClipboard(tags: List<String>) {
        _clipboardTags.value = tags
    }

    // paste from clipboard
    fun pasteTagsFromClipboard(fileId: Long) {
        val tagsList = _clipboardTags.value
        if (tagsList.isNotEmpty()) {
            viewModelScope.launch {
                try {
                    val translatedTags = translateTags(tagsList)
                    val tagDomain = settingsManager.tagDomainFlow.first().ifBlank { "my tags" }
                    val request = AddTagsRequest(
                        file_id = fileId,
                        service_names_to_tags = mapOf(tagDomain to translatedTags)
                    )
                    val result = hydrusRepository.addTags(request)
                    if (result.isSuccess) {
                        fetchExistingTagsForImage(fileId)
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                    _uiEvents.emit(UiEvent.ShowToast("Error pasting tags"))
                }
            }
        }
    }

    // remove tags from file function
    fun removeTagsFromImage(fileId: Long, tagsToRemove: String) {
        viewModelScope.launch {
            try {
                val tagsList = tagsToRemove.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                if (tagsList.isEmpty()) return@launch

                val translatedTags = translateTags(tagsList)
                val tagDomain = settingsManager.tagDomainFlow.first().ifBlank { "my tags" }
                val request = AddTagsRequest(file_id = fileId, service_names_to_actions_to_tags = mapOf(tagDomain to mapOf("1" to translatedTags)))

                val result = hydrusRepository.addTags(request)
                if (result.isSuccess) {
                    fetchExistingTagsForImage(fileId)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error removing tags"))
            }
        }
    }

    // function to request existing tags from server
    fun fetchExistingTagsForImage(fileId: Long) {
        viewModelScope.launch {
            _isLoadingMetadata.value = true
            _currentImageTags.value = "Loading tags..."

            try {
                val tagDomain = settingsManager.tagDomainFlow.first().ifBlank { "my tags" }
                val result = hydrusRepository.getFileMetadata(listOf(fileId))
                if (result.isSuccess) {
                    val response = result.getOrNull()!!
                    if (response.metadata.isNotEmpty()) {
                        val metadataItem = response.metadata[0]
                        _currentMimeType.value = metadataItem.mime

                        val tagsList = (metadataItem.tags?.values?.find { it.name == tagDomain }
                            ?: metadataItem.tags?.values?.firstOrNull())
                            ?.display_tags?.get("0") ?: emptyList()
                        _currentImageTags.value = tagsList.joinToString(", ")
                    } else {
                        _currentImageTags.value = ""
                    }
                } else {
                    _currentImageTags.value = ""
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _currentImageTags.value = ""
            } finally {
                _isLoadingMetadata.value = false
            }
        }
    }

    fun setReviewMode(isReview: Boolean) {
        _uiState.update { it.copy(isReviewMode = isReview, reviewIndex = 0) }
        if (!isReview) {
            // gallery refresh after processing
            _uiState.update { it.copy(totalFilesCount = currentActiveIds.size) }
            if (hasModifications) {
                hasModifications = false
            }
            currentPagingSource?.invalidate()
        }
    }

    fun resetReviewIndex() {
        _uiState.update { it.copy(reviewIndex = 0) }
        if (hasModifications) {
            _uiState.update { it.copy(totalFilesCount = currentActiveIds.size) }
            currentPagingSource?.invalidate()
            hasModifications = false
        }
    }

    // function to close view when deleting a particular alternate in fullscreenviewer
    private val inFlightFileOperations = mutableSetOf<Long>()

    private fun removeFileOptimistically(fileId: Long, onEmptyList: () -> Unit) {
        val viewingAlt = _viewingAlternate.value
        if (viewingAlt?.id == fileId) {
            _currentAlternates.update { list -> list.filterNot { it.id == fileId } }
            _viewingAlternate.value = null
        } else {
            _currentAlternates.update { list -> list.filterNot { it.id == fileId } }
        }
        val oldIds = currentActiveIds
        val newIds = oldIds.filterNot { it == fileId }
        val wasRemoved = newIds.size != oldIds.size
        if (wasRemoved) {
            currentActiveIds = newIds
            if (currentActiveIds.isEmpty()) onEmptyList()
            if (!_uiState.value.isReviewMode) {
                _uiState.update { it.copy(totalFilesCount = currentActiveIds.size) }
                currentPagingSource?.invalidate()
            } else {
                hasModifications = true
            }
        }
    }

    // function to read, send to trash and update
    fun trashSpecificFile(fileId: Long, onEmptyList: () -> Unit) {
        if (!inFlightFileOperations.add(fileId)) return
        removeFileOptimistically(fileId, onEmptyList)

        viewModelScope.launch {
            try {
                val result = hydrusRepository.trashFile(fileId = fileId)
                if (result.isFailure) {
                    _uiEvents.emit(UiEvent.ShowToast("Error trashing file"))
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error trashing file"))
            } finally {
                inFlightFileOperations.remove(fileId)
            }
        }
    }

    // archive specific file and update
    fun archiveFile(fileId: Long, onEmptyList: () -> Unit) {
        if (!inFlightFileOperations.add(fileId)) return
        removeFileOptimistically(fileId, onEmptyList)

        viewModelScope.launch {
            try {
                val result = hydrusRepository.archiveFile(fileId = fileId)
                if (result.isFailure) {
                    _uiEvents.emit(UiEvent.ShowToast("Error archiving file"))
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error archiving file"))
            } finally {
                inFlightFileOperations.remove(fileId)
            }
        }
    }

    // inbox specific file and update
    fun inboxFile(fileId: Long, onEmptyList: () -> Unit) {
        if (!inFlightFileOperations.add(fileId)) return
        removeFileOptimistically(fileId, onEmptyList)

        viewModelScope.launch {
            try {
                val result = hydrusRepository.unarchiveFile(fileId = fileId)
                if (result.isFailure) {
                    _uiEvents.emit(UiEvent.ShowToast("Error moving file to inbox"))
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error moving file to inbox"))
            } finally {
                inFlightFileOperations.remove(fileId)
            }
        }
    }

    // skip function
    fun skipReview() {
        _uiState.update { it.copy(reviewIndex = it.reviewIndex + 1) }
    }

    // restore from trash
    fun restoreImage(fileId: Long, onEmptyList: () -> Unit) {
        if (!inFlightFileOperations.add(fileId)) return
        removeFileOptimistically(fileId, onEmptyList)

        viewModelScope.launch {
            try {
                val result = hydrusRepository.restoreFile(fileId = fileId)
                if (result.isFailure) {
                    _uiEvents.emit(UiEvent.ShowToast("Error restoring file"))
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error restoring file"))
            } finally {
                inFlightFileOperations.remove(fileId)
            }
        }
    }

    // archive/delete undo
    fun undoReview(revertedFileId: Long) {
        if (_uiState.value.reviewIndex > 0) {
            _uiState.update { it.copy(reviewIndex = it.reviewIndex - 1) }
            viewModelScope.launch {
                try {
                    hydrusRepository.restoreFile(fileId = revertedFileId)
                } catch (e: Exception) {
                    e.printStackTrace()
                    _uiEvents.emit(UiEvent.ShowToast("Error undoing review"))
                }
            }
        }
    }

    // function for tag retrieving in real time
    private val _tagSuggestions = MutableStateFlow<List<TagSuggestion>>(emptyList())
    val tagSuggestions = _tagSuggestions.asStateFlow()

    // smart tag suggestion function
    suspend fun fetchTagSuggestions(query: String): List<TagSuggestion> {
        if (query.isBlank()) {
            return emptyList()
        }

        // search matches for local alias
        val currentWord = query.substringAfterLast(",").trim()
        if (currentWord.isEmpty()) {
            return emptyList()
        }
        val localEntries = allWikiEntries.value

        val localMatches = localEntries.filter { entry ->
            entry.aliases.any { it.contains(currentWord, ignoreCase = true) }
        }.take(10)

        val localSuggestions = localMatches.map { wikiEntry ->
            val matchedAlias = wikiEntry.aliases.firstOrNull {
                it.contains(currentWord, ignoreCase = true)
            } ?: wikiEntry.aliases.firstOrNull() ?: "Aliases"

            TagSuggestion(
                value = "$matchedAlias ➔ ${wikiEntry.tagName}",
                count = wikiEntry.count.toFloat()
            )
        }

        return try {
            // remote search and merge
            val result = hydrusRepository.searchTags(currentWord)
            if (result.isSuccess) {
                val response = result.getOrNull()
                val apiSuggestions = response?.tags ?: emptyList()

                // update local database count in background
                wikiRepo.updateExistingTagCounts(apiSuggestions)

                // combine server and local, then delete dupes
                (apiSuggestions + localSuggestions).distinctBy {
                    if (it.value.contains("➔")) it.value.substringAfter("➔").trim() else it.value
                }.sortedByDescending { it.count }
            } else {
                // if no network, show local (check if still useful)
                localSuggestions
            }
        } catch (e: Exception) {
            e.printStackTrace()
            localSuggestions
        }
    }

    fun getTagCount(tagName: String): Int {
        val list = allWikiEntries.value

        // binary logarithmic search
        val index = list.binarySearchBy(tagName) { it.tagName }

        return if (index >= 0) {
            list[index].count.toInt()
        } else {
            0
        }
    }

    fun getTagWikiEntity(tagName: String): TagWikiEntity {
        return allWikiEntries.value.find { entry ->
            entry.tagName.equals(tagName, ignoreCase = true) ||
                    entry.aliases.any { it.equals(tagName, ignoreCase = true) }
        } ?: TagWikiEntity(
            tagName = tagName,
            description = "",
            aliases = emptyList(),
            count = 0
        )
    }

    fun trashMultipleFiles(fileIds: Set<Long>, skipRefresh: Boolean = false) {
        if (fileIds.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isProcessingBatch = true, batchOperationMessage = "Processing", batchTotal = fileIds.size, batchProgress = 0) }

            try {
                // background work
                withContext(Dispatchers.IO) {
                    fileIds.chunked(50).forEach { batch ->
                        batch.map { id ->
                            async { hydrusRepository.trashFile(fileId = id) }
                        }.awaitAll()

                        val batchSet = batch.toHashSet()
                        withContext(Dispatchers.Main) {
                            currentActiveIds = currentActiveIds.filterNot { it in batchSet }
                            hasModifications = true
                            _uiState.update { it.copy(batchProgress = it.batchProgress + batch.size) }
                        }
                    }
                }

                if (!skipRefresh) {
                    _uiState.update { it.copy(totalFilesCount = currentActiveIds.size) }
                    if (!_uiState.value.isReviewMode) {
                        currentPagingSource?.invalidate()
                    } else {
                        _searchTrigger.value += 1
                        hasModifications = false
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error trashing multiple files"))
            } finally {
                _uiState.update { it.copy(isProcessingBatch = false) }
            }
        }
    }

    fun archiveMultipleFiles(fileIds: Set<Long>, skipRefresh: Boolean = false) {
        if (fileIds.isEmpty()) return
        val wasTrashMode = _uiState.value.isTrashMode

        viewModelScope.launch {
            _uiState.update { it.copy(isProcessingBatch = true, batchOperationMessage = "Processing", batchTotal = fileIds.size, batchProgress = 0) }

            try {
                withContext(Dispatchers.IO) {
                    fileIds.chunked(50).forEach { batch ->
                        batch.map { id ->
                            async {
                                if (wasTrashMode) {
                                    hydrusRepository.restoreFile(fileId = id)
                                }
                                hydrusRepository.archiveFile(fileId = id)
                            }
                        }.awaitAll()
                        val batchSet = batch.toHashSet()
                        withContext(Dispatchers.Main) {
                            currentActiveIds = currentActiveIds.filterNot { it in batchSet }
                            hasModifications = true
                            _uiState.update { it.copy(batchProgress = it.batchProgress + batch.size) }
                        }
                    }
                }

                if (!skipRefresh) {
                    _uiState.update { it.copy(totalFilesCount = currentActiveIds.size) }
                    if (!_uiState.value.isReviewMode) {
                        currentPagingSource?.invalidate()
                    } else {
                        _searchTrigger.value += 1
                        hasModifications = false
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error archiving multiple files"))
            } finally {
                _uiState.update { it.copy(isProcessingBatch = false) }
            }
        }
    }

    fun inboxMultipleFiles(fileIds: Set<Long>, skipRefresh: Boolean = false) {
        if (fileIds.isEmpty()) return
        val wasTrashMode = _uiState.value.isTrashMode

        viewModelScope.launch {
            _uiState.update { it.copy(isProcessingBatch = true, batchOperationMessage = "Processing", batchTotal = fileIds.size, batchProgress = 0) }

            try {
                withContext(Dispatchers.IO) {
                    fileIds.chunked(50).forEach { batch ->
                        batch.map { id ->
                            async {
                                if (wasTrashMode) {
                                    hydrusRepository.restoreFile(fileId = id)
                                }
                                hydrusRepository.unarchiveFile(fileId = id)
                            }
                        }.awaitAll()
                        val batchSet = batch.toHashSet()
                        withContext(Dispatchers.Main) {
                            currentActiveIds = currentActiveIds.filterNot { it in batchSet }
                            hasModifications = true
                            _uiState.update { it.copy(batchProgress = it.batchProgress + batch.size) }
                        }
                    }
                }

                if (!skipRefresh) {
                    _uiState.update { it.copy(totalFilesCount = currentActiveIds.size) }
                    if (!_uiState.value.isReviewMode) {
                        currentPagingSource?.invalidate()
                    } else {
                        _searchTrigger.value += 1
                        hasModifications = false
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error moving multiple files to inbox"))
            } finally {
                _uiState.update { it.copy(isProcessingBatch = false) }
            }
        }
    }

    fun modifyTagsForMultipleFiles(
        fileIds: Set<Long>,
        tagsText: String,
        isDelete: Boolean,
        targetService: String = ""
    ) {
        if (fileIds.isEmpty() || tagsText.isBlank()) return

        viewModelScope.launch {
            try {
                val tagsList = tagsText.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                if (tagsList.isEmpty()) return@launch

                val translatedTags = translateTags(tagsList)
                val resolvedService = if (targetService.isBlank() || targetService == "my tags") {
                    settingsManager.tagDomainFlow.first().ifBlank { "my tags" }
                } else {
                    targetService
                }

                _uiState.update { it.copy(isProcessingBatch = true, batchOperationMessage = "Processing", batchTotal = 1, batchProgress = 0) }

                val actionMap = if (isDelete) {
                    mapOf(resolvedService to mapOf("1" to translatedTags))
                } else {
                    mapOf(resolvedService to mapOf("0" to translatedTags))
                }

                val request = AddTagsRequest(
                    file_ids = fileIds.toList(),
                    service_names_to_actions_to_tags = actionMap
                )

                val result = hydrusRepository.addTags(request)
                if (result.isSuccess) {
                    currentPagingSource?.invalidate()
                    _uiEvents.emit(UiEvent.ShowToast("Tags updated successfully"))
                } else {
                    _uiEvents.emit(UiEvent.ShowToast("Error while updating tag"))
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error modifying tags for multiple files"))
            } finally {
                _uiState.update { it.copy(isProcessingBatch = false) }
            }
        }
    }

    fun linkMultipleFiles(fileIds: Set<Long>, skipRefresh: Boolean = false) {
        if (fileIds.size < 2) return

        viewModelScope.launch {
            _uiState.update { it.copy(isProcessingBatch = true, batchOperationMessage = "Processing", batchTotal = fileIds.size - 1, batchProgress = 0) }

            try {
                // fetch metadata to get the hashes required by the relationship API
                val metadataResult = hydrusRepository.getFileMetadata(fileIds.toList())

                if (metadataResult.isSuccess) {
                    val metadataList = metadataResult.getOrNull()?.metadata ?: emptyList()
                    val hashes = metadataList.mapNotNull { it.hash }.filter { it.isNotEmpty() }

                    if (hashes.size >= 2) {
                        val hashA = hashes.first()
                        val remainingHashes = hashes.drop(1)

                        withContext(Dispatchers.IO) {
                            // relationship 0 = alternates
                            val relationshipsList = remainingHashes.map { hashB ->
                                com.asadtoast.aether.data.FileRelationship(
                                    hash_a = hashA,
                                    hash_b = hashB,
                                    relationship = 0
                                )
                            }

                            val request = com.asadtoast.aether.data.SetFileRelationshipsRequest(
                                relationships = relationshipsList
                            )

                            hydrusRepository.setFileRelationships(request)

                            withContext(Dispatchers.Main) {
                                _uiState.update { it.copy(batchProgress = remainingHashes.size) }
                            }
                        }
                        _uiEvents.emit(UiEvent.ShowToast("Files grouped as alternates successfully"))
                    } else {
                        _uiEvents.emit(UiEvent.ShowToast("Could not retrieve enough hashes to group files"))
                    }
                } else {
                    _uiEvents.emit(UiEvent.ShowToast("Error retrieving file metadata"))
                }

                if (!skipRefresh) {
                    currentPagingSource?.invalidate()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error linking multiple files"))
            } finally {
                _uiState.update { it.copy(isProcessingBatch = false) }
            }
        }
    }


    // booru scraper state and repository
    private val _booruScrapeState = MutableStateFlow<BooruScrapeState>(BooruScrapeState.Idle)
    val booruScrapeState = _booruScrapeState.asStateFlow()

    fun scrapeBooruTags(file: FileMetadata, source: ScraperSource) {
        viewModelScope.launch {
            _booruScrapeState.value = BooruScrapeState.Loading

            try {
                if (source == ScraperSource.PAWCHIVE) {
                    val hash = file.hash
                    if (hash.isNullOrEmpty()) {
                        _booruScrapeState.value = BooruScrapeState.Error("SHA256 hash is missing for this file.")
                        return@launch
                    }

                    val result = booruRepository.getTagsForHash(md5 = null, sha256 = hash, source = source)
                    if (result.isSuccess) {
                        val tags = result.getOrNull()!!
                        if (tags.isEmpty()) {
                            _booruScrapeState.value = BooruScrapeState.Error("No tags found in ${source.name} for this file.")
                        } else {
                            _booruScrapeState.value = BooruScrapeState.Success(tags)
                        }
                    } else {
                        _booruScrapeState.value = BooruScrapeState.Error(result.exceptionOrNull()?.message ?: "Error querying ${source.name}.")
                    }
                    return@launch
                }

                /*
                filesize limit for md5 calculation on the fly
                fallback, calculate MD5 hash by downloading file in streaming memory/bandwidth limit 10MB filesize
                val sizeLimit = 10 * 1024 * 1024L // 10 MB
                if (file.size != null && file.size > sizeLimit) {
                    _booruScrapeState.value = BooruScrapeState.Error("File is too large (${file.size / 1024 / 1024}MB) to calculate MD5. Max allowed is 10MB.")
                    return@launch
                }
                */

                // calculate md5 hash by downloading file in streaming
                val md5Result = hydrusRepository.getFileMd5(fileId = file.id)

                if (md5Result.isSuccess) {
                    val md5Hash = md5Result.getOrNull()!!
                    if (md5Hash.isEmpty()) {
                        _booruScrapeState.value = BooruScrapeState.Error("Failed to calculate MD5 hash.")
                        return@launch
                    }

                    // search on booru
                    val booruResult = booruRepository.getTagsForHash(md5 = md5Hash, sha256 = null, source = source)
                    if (booruResult.isSuccess) {
                        val tags = booruResult.getOrNull()!!
                        if (tags.isEmpty()) {
                            _booruScrapeState.value = BooruScrapeState.Error("No tags found in ${source.name} for this file.")
                        } else {
                            _booruScrapeState.value = BooruScrapeState.Success(tags)
                        }
                    } else {
                        _booruScrapeState.value = BooruScrapeState.Error(booruResult.exceptionOrNull()?.message ?: "Error querying ${source.name}.")
                    }
                } else {
                    _booruScrapeState.value = BooruScrapeState.Error(md5Result.exceptionOrNull()?.message ?: "Error downloading file to calculate MD5.")
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _booruScrapeState.value = BooruScrapeState.Error("Network error while scraping tags.")
            }
        }
    }

    fun resetBooruState() {
        _booruScrapeState.value = BooruScrapeState.Idle
    }

    // fetch metadata for alternate files using their hashes
    suspend fun fetchAlternatesMetadata(hashes: List<String>): List<FileMetadata> {
        return try {
            val tagDomain = settingsManager.tagDomainFlow.first().ifBlank { "my tags" }
            val result = hydrusRepository.getFileMetadataByHashes(hashes)
            val metadataList = result.getOrNull()?.metadata ?: return emptyList()

            metadataList.filter { it.is_trashed != true }.map { metadata ->
                val tagsList = (metadata.tags?.values?.find { it.name == tagDomain }
                    ?: metadata.tags?.values?.firstOrNull())
                    ?.display_tags?.get("0") ?: emptyList()
                FileMetadata(
                    id = metadata.file_id,
                    hash = metadata.hash,
                    size = metadata.size,
                    mime = metadata.mime,
                    width = metadata.width?.toInt(),
                    height = metadata.height?.toInt(),
                    thumbnailUrl = hydrusRepository.getFileUrl(metadata.file_id, isThumbnail = true),
                    fileUrl = hydrusRepository.getFileUrl(metadata.file_id, isThumbnail = false),
                    tags = tagsList
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    private fun extractPageNumber(tags: List<String>, pageNs: String): Int? {
        val prefix = "${pageNs.lowercase()}:"
        val pageTag = tags.firstOrNull { it.lowercase().startsWith(prefix) } ?: return null
        val numberPart = pageTag.substringAfter(":").trim()
        return Regex("\\d+").find(numberPart)?.value?.toIntOrNull()
    }

    private fun compareNatural(a: String, b: String): Int {
        val regex = Regex("(\\d+)|(\\D+)")
        val partsA = regex.findAll(a).map { it.value }.toList()
        val partsB = regex.findAll(b).map { it.value }.toList()
        val len = minOf(partsA.size, partsB.size)
        for (i in 0 until len) {
            val pA = partsA[i]
            val pB = partsB[i]
            val numA = pA.toBigIntegerOrNull()
            val numB = pB.toBigIntegerOrNull()
            val cmp = if (numA != null && numB != null) {
                numA.compareTo(numB)
            } else {
                pA.compareTo(pB, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }
        return partsA.size.compareTo(partsB.size)
    }

    // alternates bar
    fun loadAlternates(hash: String) {
        viewModelScope.launch {
            try {
                val tagDomain = settingsManager.tagDomainFlow.first().ifBlank { "my tags" }
                val seqNamespaces = sequenceNamespaces.value.map { it.lowercase() }.toSet()
                val pageNs = pageNamespace.value

                val collectedHashes = linkedSetOf<String>()
                collectedHashes.add(hash)

                // 1. Check if the file belongs to a sequence namespace (e.g. comic:title)
                val initialMetaResult = hydrusRepository.getFileMetadataByHashes(listOf(hash))
                val currentHydrusMeta = initialMetaResult.getOrNull()?.metadata?.firstOrNull()
                val currentTags = currentHydrusMeta?.tags?.values
                    ?.flatMap { it.display_tags?.get("0") ?: emptyList() }
                    ?.distinct() ?: emptyList()

                val matchingSequenceTag = currentTags.firstOrNull { tag ->
                    val ns = tag.substringBefore(":", "").lowercase().trim()
                    ns.isNotEmpty() && ns in seqNamespaces
                }

                val sequenceFiles = mutableListOf<FileMetadata>()
                if (matchingSequenceTag != null) {
                    val searchRes = hydrusRepository.searchFiles(
                        tags = listOf(matchingSequenceTag),
                        sortType = 2,
                        sortAsc = true
                    )
                    val seqIds = searchRes.getOrNull()?.file_ids ?: emptyList()
                    if (seqIds.isNotEmpty()) {
                        seqIds.chunked(100).forEach { chunk ->
                            val metaRes = hydrusRepository.getFileMetadata(chunk)
                            metaRes.getOrNull()?.metadata?.filter { it.is_trashed != true }?.forEach { m ->
                                val tList = m.tags?.values?.find { it.name == tagDomain }?.display_tags?.get("0")
                                    ?: m.tags?.values?.flatMap { it.display_tags?.get("0") ?: emptyList() }?.distinct()
                                    ?: emptyList()
                                sequenceFiles.add(
                                    FileMetadata(
                                        id = m.file_id,
                                        hash = m.hash,
                                        size = m.size,
                                        mime = m.mime,
                                        width = m.width?.toInt(),
                                        height = m.height?.toInt(),
                                        thumbnailUrl = hydrusRepository.getFileUrl(m.file_id, isThumbnail = true),
                                        fileUrl = hydrusRepository.getFileUrl(m.file_id, isThumbnail = false),
                                        tags = tList
                                    )
                                )
                                m.hash?.let { collectedHashes.add(it) }
                            }
                        }
                    }
                }

                // 2. Also check Hydrus file relationships (Alternates)
                val relResult = hydrusRepository.getFileRelationships(hash)
                if (relResult.isSuccess) {
                    val responseMap = relResult.getOrNull()?.file_relationships
                    val hashData = responseMap?.get(hash) as? Map<*, *>

                    hashData?.forEach { (key, value) ->
                        // verify key number
                        if (key.toString().toIntOrNull() != null && value is List<*>) {
                            value.forEach { hashItem ->
                                val hashString = hashItem.toString()
                                if (hashString.isNotBlank()) {
                                    collectedHashes.add(hashString)
                                }
                            }
                        }
                    }
                }

                val existingHashes = sequenceFiles.mapNotNull { it.hash }.toSet()
                val missingHashes = collectedHashes.filter { it !in existingHashes }

                val additionalFiles = if (missingHashes.isNotEmpty()) {
                    fetchAlternatesMetadata(missingHashes)
                } else {
                    emptyList()
                }

                val allFiles = (sequenceFiles + additionalFiles).distinctBy { it.id }

                // Only show carousel if there is more than 1 file in the group/sequence
                if (allFiles.size > 1) {
                    val sortedFiles = allFiles.sortedWith { a, b ->
                        val pageA = extractPageNumber(a.tags, pageNs)
                        val pageB = extractPageNumber(b.tags, pageNs)
                        when {
                            pageA != null && pageB != null && pageA != pageB -> pageA.compareTo(pageB)
                            pageA != null && pageB == null -> -1
                            pageA == null && pageB != null -> 1
                            else -> a.id.compareTo(b.id)
                        }
                    }
                    _currentAlternates.value = sortedFiles
                } else {
                    _currentAlternates.value = emptyList()
                }
            } catch (_: Exception) {
                _currentAlternates.value = emptyList()
            }
        }
    }

    // new functions to fix the recursive alternate thumbnail to file display
    fun setViewingAlternate(file: FileMetadata?) {
        _viewingAlternate.value = file
    }

    fun clearViewingAlternate() {
        _viewingAlternate.value = null
    }

    // function to prevent accidental combination of multi-file uploads
    suspend fun checkSequenceExists(namespace: String, title: String): Boolean {
        val cleanNs = namespace.trim().removeSuffix(":").ifBlank { "comic" }
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return false

        return try {
            val result = hydrusRepository.searchFiles(tags = listOf("$cleanNs:$cleanTitle"))
            val ids = result.getOrNull()?.file_ids ?: emptyList()
            ids.isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    // function to upload files via streaming to avoid OOM on large files
    fun uploadFiles(
        context: Context,
        uris: List<Uri>,
        deleteAfterUpload: Boolean = false,
        forceReupload: Boolean = false,
        batchTags: String = "",
        isSequence: Boolean = false,
        sequenceNamespace: String = "comic",
        sequenceTitle: String = "",
        linkAsAlternates: Boolean = false
    ) {
        if (uris.isEmpty()) return

        batchJob?.cancel()
        batchJob = viewModelScope.launch {
            try {
                _uiState.update { it.copy(isProcessingBatch = true, batchOperationMessage = "Uploading", batchTotal = uris.size, batchProgress = 0) }
                _uiEvents.emit(UiEvent.ShowToast("Uploading ${uris.size} file(s)..."))

                var successCount = 0
                var presentCount = 0
                var failedCount = 0
                val errorsList = mutableListOf<Pair<String, String>>()
                val contentResolver = context.contentResolver

                data class UriFileInfo(val uri: Uri, val fileName: String, val fileSize: Long, val mimeType: String)

                val fileInfoList = uris.map { uri ->
                    val mimeType = contentResolver.getType(uri) ?: "application/octet-stream"
                    var fileName = "Unknown file"
                    var fileSize = -1L
                    contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (nameIndex != -1) {
                                fileName = cursor.getString(nameIndex) ?: "Unknown file"
                            }
                            val sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                            if (sizeIndex != -1) {
                                fileSize = cursor.getLong(sizeIndex)
                            }
                        }
                    }
                    UriFileInfo(uri, fileName, fileSize, mimeType)
                }.let { list ->
                    if (isSequence || linkAsAlternates) {
                        list.sortedWith { a, b -> compareNatural(a.fileName, b.fileName) }
                    } else {
                        list
                    }
                }

                val uploadedHashes = mutableListOf<String>()
                val forceRestoredHashes = mutableSetOf<String>()
                val hashToPageNumber = mutableMapOf<String, Int>()
                val tagDomain = settingsManager.tagDomainFlow.first().ifBlank { "my tags" }
                val cleanSeqNs = sequenceNamespace.trim().removeSuffix(":").ifBlank { "comic" }
                val cleanSeqTitle = sequenceTitle.trim()
                val pageNs = pageNamespace.value.trim().removeSuffix(":").ifBlank { "page" }

                val rawBatchTagsList = batchTags.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                val translatedBatchTags = if (rawBatchTagsList.isNotEmpty()) translateTags(rawBatchTagsList) else emptyList()

                for ((index, info) in fileInfoList.withIndex()) {
                    if (!isActive) break

                    val requestBody = object : RequestBody() {
                        override fun contentType() = info.mimeType.toMediaTypeOrNull()

                        override fun contentLength(): Long = info.fileSize

                        override fun writeTo(sink: BufferedSink) {
                            contentResolver.openInputStream(info.uri)?.use { inputStream ->
                                inputStream.source().use { source ->
                                    sink.writeAll(source)
                                }
                            }
                        }
                    }

                    var result = hydrusRepository.addFile(requestBody)
                    if (result.isSuccess) {
                        var response = result.getOrNull()
                        var status = response?.status ?: 3 // default to failed if null
                        var fileHash = response?.hash
                        var wasForceRestored = false

                        if (status == 3 && forceReupload && !fileHash.isNullOrBlank()) {
                            wasForceRestored = true
                            hydrusRepository.restoreFile(hash = fileHash)
                            hydrusRepository.clearFileDeletionRecord(hash = fileHash)
                            val retryResult = hydrusRepository.addFile(requestBody)
                            if (retryResult.isSuccess) {
                                response = retryResult.getOrNull()
                                status = response?.status ?: status
                                fileHash = response?.hash ?: fileHash
                            }
                        }

                        when (status) {
                            1 -> successCount++
                            2 -> presentCount++
                            3 -> {
                                failedCount++
                                errorsList.add(info.fileName to "Rejected: File is in the server's trash or previously deleted")
                            }
                            4 -> {
                                failedCount++
                                errorsList.add(info.fileName to "Rejected: Server processing failed (FFmpeg timeout or invalid format)")
                            }
                            else -> {
                                failedCount++
                                errorsList.add(info.fileName to "Rejected: Unknown API status $status")
                            }
                        }

                        if ((status == 1 || status == 2) && !fileHash.isNullOrBlank()) {
                            uploadedHashes.add(fileHash)
                            if (wasForceRestored) {
                                forceRestoredHashes.add(fileHash)
                            }
                            if (isSequence) {
                                hashToPageNumber.putIfAbsent(fileHash, index + 1)
                            }
                        }

                        if (deleteAfterUpload && (status == 1 || status == 2)) {
                            try {
                                android.provider.DocumentsContract.deleteDocument(contentResolver, info.uri)
                            } catch (_: SecurityException) {
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }
                    } else {
                        failedCount++
                        val exception = result.exceptionOrNull()
                        val errorMsg = exception?.message ?: "Unknown network error"
                        errorsList.add(info.fileName to errorMsg)
                    }
                    _uiState.update { it.copy(batchProgress = it.batchProgress + 1) }
                }

                val distinctHashes = uploadedHashes.distinct()
                if (distinctHashes.isNotEmpty()) {
                    // Clean up historical tags for force-restored files, or old page tags for sequences
                    if (forceRestoredHashes.isNotEmpty() || isSequence) {
                        val pagePrefix = "${pageNs.lowercase()}:"
                        distinctHashes.chunked(100).forEach { chunk ->
                            val metaResult = hydrusRepository.getFileMetadataByHashes(chunk)
                            val metadataList = metaResult.getOrNull()?.metadata ?: emptyList()

                            for (meta in metadataList) {
                                val hash = meta.hash ?: continue
                                val isForceRestored = hash in forceRestoredHashes
                                val targetServiceData = meta.tags?.values?.find { it.name.equals(tagDomain, ignoreCase = true) }
                                val existingTags = targetServiceData?.display_tags?.get("0")?.distinct() ?: emptyList()

                                val tagsToRemove = if (isForceRestored) {
                                    existingTags
                                } else if (isSequence) {
                                    existingTags.filter { it.lowercase().startsWith(pagePrefix) }
                                } else {
                                    emptyList()
                                }

                                if (tagsToRemove.isNotEmpty()) {
                                    val serviceName = targetServiceData?.name ?: tagDomain
                                    hydrusRepository.addTags(
                                        AddTagsRequest(
                                            hashes = listOf(hash),
                                            service_names_to_actions_to_tags = mapOf(serviceName to mapOf("1" to tagsToRemove))
                                        )
                                    )
                                }
                            }
                        }
                    }

                    if (isSequence) {
                        for ((hash, pageNum) in hashToPageNumber) {
                            hydrusRepository.addTags(
                                AddTagsRequest(
                                    hashes = listOf(hash),
                                    service_names_to_tags = mapOf(tagDomain to listOf("${pageNs}:${pageNum}"))
                                )
                            )
                        }
                    }

                    val commonBatchTags = mutableListOf<String>()
                    commonBatchTags.addAll(translatedBatchTags)
                    if (isSequence && cleanSeqTitle.isNotEmpty()) {
                        commonBatchTags.add("${cleanSeqNs}:${cleanSeqTitle}")
                    }
                    if (commonBatchTags.isNotEmpty()) {
                        hydrusRepository.addTags(
                            AddTagsRequest(
                                hashes = distinctHashes,
                                service_names_to_tags = mapOf(tagDomain to commonBatchTags.distinct())
                            )
                        )
                    }
                }

                if (linkAsAlternates && distinctHashes.size >= 2) {
                    val hashA = distinctHashes.first()
                    val remainingHashes = distinctHashes.drop(1)
                    val relationshipsList = remainingHashes.map { hashB ->
                        com.asadtoast.aether.data.FileRelationship(
                            hash_a = hashA,
                            hash_b = hashB,
                            relationship = 0
                        )
                    }
                    hydrusRepository.setFileRelationships(
                        com.asadtoast.aether.data.SetFileRelationshipsRequest(relationships = relationshipsList)
                    )
                }

                _uiState.update {
                    it.copy(
                        showUploadResults = true,
                        uploadSuccessCount = successCount,
                        uploadDuplicateCount = presentCount,
                        uploadErrorCount = failedCount,
                        uploadErrors = errorsList
                    )
                }

                if (successCount > 0 || presentCount > 0) {
                    // refresh gallery to show the new file if applicable
                    fetchGallery(tagsText = _uiState.value.searchQuery)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                _uiEvents.emit(UiEvent.ShowToast("Error uploading files"))
            } finally {
                _uiState.update { it.copy(isProcessingBatch = false) }
            }
        }
    }

    fun cancelBatchOperation() {
        batchJob?.cancel()
        batchJob = null
        _uiState.update { it.copy(isProcessingBatch = false) }
        viewModelScope.launch {
            _uiEvents.emit(UiEvent.ShowToast("Upload cancelled"))
        }
    }

    fun dismissUploadResults() {
        _uiState.update { it.copy(showUploadResults = false, uploadErrors = emptyList()) }
    }
}