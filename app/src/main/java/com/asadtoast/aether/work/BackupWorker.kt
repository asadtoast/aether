package com.asadtoast.aether.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.asadtoast.aether.data.AddTagsRequest
import com.asadtoast.aether.data.BackupManager
import com.asadtoast.aether.data.SettingsManager
import com.asadtoast.aether.network.HydrusApiService
import com.asadtoast.aether.network.HydrusNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class BackupWorker(appContext: Context, workerParams: WorkerParameters) : CoroutineWorker(appContext, workerParams),
    KoinComponent {

    private val settingsManager: SettingsManager by inject()
    private val backupManager: BackupManager by inject()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val apiKey = settingsManager.apiKeyFlow.first()
        val serverIp = settingsManager.serverIpFlow.first()
        val port = settingsManager.serverPortFlow.first()
        val backupDestinationDomain = settingsManager.backupDestinationDomainFlow.first()
        val tagDomain = settingsManager.tagDomainFlow.first()

        if (apiKey.isEmpty() || serverIp.isEmpty()) return@withContext Result.failure()

        val api = HydrusNetwork.getApi(serverIp, port)
        val backupTag = "app_backup:tag_wiki"

        try {
            val searchResponse = api.searchFiles(
                apiKey = apiKey,
                tags = "[\"$backupTag\"]",
                fileServiceName = backupDestinationDomain
            )
            searchResponse.file_ids.forEach { id ->
                api.trashFile(apiKey, HydrusApiService.FileActionRequest(file_id = id, file_service_names = listOf(backupDestinationDomain)))
            }

            // reusing isolated handler for context manipulation
            val backupManager = BackupManager(applicationContext)
            val requestBody = backupManager.createBackupZip() ?: return@withContext Result.success()

            val uploadResponse = api.addFile(apiKey, backupDestinationDomain, requestBody)
            if (backupDestinationDomain.isNotBlank() && uploadResponse.hash.isNotBlank()) {
                try {
                    api.migrateFile(
                        apiKey,
                        HydrusApiService.FileActionRequest(
                            hash = uploadResponse.hash,
                            file_service_name = backupDestinationDomain
                        )
                    )
                } catch (_: Exception) {
                }
            }
            try {
                api.restoreFile(apiKey, HydrusApiService.FileActionRequest(hash = uploadResponse.hash, file_service_names = listOf(backupDestinationDomain)))
            } catch (_: Exception) {
            }

            val tagRequest = AddTagsRequest(
                hash = uploadResponse.hash,
                service_names_to_tags = mapOf(tagDomain to listOf(backupTag))
            )
            api.addTags(apiKey, tagRequest)

            Result.success()
        } catch (e: Exception) {
            e.printStackTrace()
            Result.retry()
        }
    }
}