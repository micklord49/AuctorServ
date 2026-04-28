package com.auctorserv.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.auctorserv.AppDependencies
import com.auctorserv.ServerForegroundService
import com.auctorserv.data.DownloadStatus
import com.auctorserv.data.ModelInfo
import com.auctorserv.data.ModelRepository
import com.auctorserv.data.ModelState
import com.auctorserv.server.ServerLogger
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

private const val TAG = "MainViewModel"

enum class ServerStatus { STOPPED, STARTING, RUNNING, ERROR }
enum class ModelLoadStatus { IDLE, LOADING, READY, ERROR }

data class ServerUiState(
    val serverStatus: ServerStatus = ServerStatus.STOPPED,
    val port: Int = 1234,
    val localIp: String = "—",
    val serverError: String? = null
)

data class ModelLoadState(
    val status: ModelLoadStatus = ModelLoadStatus.IDLE,
    val loadedModelId: String? = null,
    val error: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val llmManager = AppDependencies.llmManager
    private val downloadManager = AppDependencies.downloadManager
    private val apiServer = AppDependencies.apiServer

    // ── Server state ───────────────────────────────────────────────────────────

    private val _serverUiState = MutableStateFlow(ServerUiState())
    val serverUiState: StateFlow<ServerUiState> = _serverUiState.asStateFlow()

    // ── Model catalogue + download states ─────────────────────────────────────

    private val _modelStates = MutableStateFlow(
        ModelRepository.models.associateBy(
            keySelector = { it.id },
            valueTransform = { model ->
                ModelState(
                    info = model,
                    downloadStatus = if (downloadManager.isDownloaded(model))
                        DownloadStatus.DOWNLOADED else DownloadStatus.NOT_DOWNLOADED
                )
            }
        )
    )
    val modelStates: StateFlow<Map<String, ModelState>> = _modelStates.asStateFlow()

    // ── Loaded model state ─────────────────────────────────────────────────────

    private val _modelLoadState = MutableStateFlow(ModelLoadState())
    val modelLoadState: StateFlow<ModelLoadState> = _modelLoadState.asStateFlow()
    // ── Server request log ──────────────────────────────────────────────────

    val serverLog: StateFlow<List<String>> = ServerLogger.entries

    fun clearServerLog() = ServerLogger.clear()
    // ── HuggingFace token ──────────────────────────────────────────────────────

    private val prefs = application.getSharedPreferences("auctorserv", Context.MODE_PRIVATE)

    /** True when a HuggingFace access token has been saved. */
    private val _hfTokenSaved = MutableStateFlow(prefs.getString("hf_token", null) != null)
    val hfTokenSaved: StateFlow<Boolean> = _hfTokenSaved.asStateFlow()

    init {
        // Restore token into the download manager on startup
        val savedToken = prefs.getString("hf_token", null)
        if (!savedToken.isNullOrBlank()) {
            downloadManager.setHuggingFaceToken(savedToken)
        }
    }

    fun setHuggingFaceToken(token: String) {
        downloadManager.setHuggingFaceToken(token)
        prefs.edit().putString("hf_token", token).apply()
        _hfTokenSaved.value = true
    }

    fun clearHuggingFaceToken() {
        downloadManager.clearHuggingFaceToken()
        prefs.edit().remove("hf_token").apply()
        _hfTokenSaved.value = false
    }

    // ── Active download jobs (one per model id) ────────────────────────────────

    private val downloadJobs = mutableMapOf<String, Job>()

    // ── Server control ─────────────────────────────────────────────────────────

    fun startServer(port: Int = 1234) {
        if (_serverUiState.value.serverStatus == ServerStatus.RUNNING) return

        _serverUiState.update { it.copy(serverStatus = ServerStatus.STARTING, serverError = null) }

        try {
            apiServer.start(port)
            val ip = getLocalIpAddress() ?: "unknown"
            _serverUiState.update {
                it.copy(serverStatus = ServerStatus.RUNNING, port = port, localIp = ip)
            }
            // Start the foreground service so the server survives app backgrounding
            val intent = Intent(getApplication(), ServerForegroundService::class.java)
            getApplication<Application>().startForegroundService(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start server", e)
            _serverUiState.update {
                it.copy(serverStatus = ServerStatus.ERROR, serverError = e.message)
            }
        }
    }

    fun stopServer() {
        apiServer.stop()
        val intent = Intent(getApplication(), ServerForegroundService::class.java)
        getApplication<Application>().stopService(intent)
        _serverUiState.update { it.copy(serverStatus = ServerStatus.STOPPED) }
    }

    // ── Model download ─────────────────────────────────────────────────────────

    fun downloadModel(modelId: String) {
        val model = ModelRepository.findById(modelId) ?: return
        if (downloadJobs[modelId]?.isActive == true) return

        val job = viewModelScope.launch {
            updateDownloadState(modelId) { it.copy(downloadStatus = DownloadStatus.DOWNLOADING, downloadProgress = 0f, errorMessage = null) }

            downloadManager.downloadModel(model) { progress ->
                updateDownloadState(modelId) { it.copy(downloadProgress = progress) }
            }.onSuccess {
                updateDownloadState(modelId) {
                    it.copy(downloadStatus = DownloadStatus.DOWNLOADED, downloadProgress = 1f)
                }
            }.onFailure { e ->
                Log.e(TAG, "Download failed for $modelId", e)
                updateDownloadState(modelId) {
                    it.copy(downloadStatus = DownloadStatus.ERROR, errorMessage = e.message)
                }
            }
        }
        downloadJobs[modelId] = job
    }

    fun cancelDownload(modelId: String) {
        downloadJobs[modelId]?.cancel()
        downloadJobs.remove(modelId)
        updateDownloadState(modelId) {
            it.copy(downloadStatus = DownloadStatus.NOT_DOWNLOADED, downloadProgress = 0f)
        }
    }

    fun deleteModel(modelId: String) {
        val model = ModelRepository.findById(modelId) ?: return
        // Cannot delete a loaded model
        if (_modelLoadState.value.loadedModelId == modelId) return
        downloadManager.deleteModel(model)
        updateDownloadState(modelId) { it.copy(downloadStatus = DownloadStatus.NOT_DOWNLOADED) }
    }

    // ── Model loading into inference engine ────────────────────────────────────

    fun loadModel(modelId: String) {
        val model = ModelRepository.findById(modelId) ?: return
        if (!downloadManager.isDownloaded(model)) return

        _modelLoadState.update { it.copy(status = ModelLoadStatus.LOADING, error = null) }

        viewModelScope.launch {
            val filePath = downloadManager.modelFilePath(model)
            llmManager.loadModel(model, filePath)
                .onSuccess {
                    _modelLoadState.update {
                        it.copy(status = ModelLoadStatus.READY, loadedModelId = modelId)
                    }
                }
                .onFailure { e ->
                    Log.e(TAG, "Failed to load model $modelId", e)
                    _modelLoadState.update {
                        it.copy(status = ModelLoadStatus.ERROR, error = e.message)
                    }
                }
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            llmManager.unloadModel()
            _modelLoadState.update { it.copy(status = ModelLoadStatus.IDLE, loadedModelId = null) }
        }
    }

    // ── Custom model import ────────────────────────────────────────────────────

    fun addCustomModel(name: String, fileName: String, downloadUrl: String) {
        val customId = "custom-${System.currentTimeMillis()}"
        val model = ModelInfo(
            id = customId,
            name = name,
            description = "Custom model",
            downloadUrl = downloadUrl,
            fileSizeBytes = 0L,
            fileName = fileName
        )
        _modelStates.update { current ->
            current + (customId to ModelState(info = model, downloadStatus = DownloadStatus.NOT_DOWNLOADED))
        }
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private fun updateDownloadState(modelId: String, transform: (ModelState) -> ModelState) {
        _modelStates.update { current ->
            val existing = current[modelId] ?: return@update current
            current + (modelId to transform(existing))
        }
    }

    private fun getLocalIpAddress(): String? {
        return try {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .flatMap { it.inetAddresses.asSequence() }
                .filterIsInstance<Inet4Address>()
                .filterNot { it.isLoopbackAddress }
                .firstOrNull()
                ?.hostAddress
        } catch (e: Exception) {
            null
        }
    }

    override fun onCleared() {
        super.onCleared()
        downloadJobs.values.forEach { it.cancel() }
    }
}
