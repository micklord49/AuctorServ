package com.auctorserv.data

/**
 * Describes a model available for download and use with LiteRT LLM Inference.
 * Models must be in MediaPipe .task format.
 */
data class ModelInfo(
    val id: String,
    val name: String,
    val description: String,
    /** Direct download URL, or empty string if manual download is required */
    val downloadUrl: String,
    /** Approximate file size in bytes, used for progress display */
    val fileSizeBytes: Long,
    val fileName: String,
    val backend: InferenceBackend = InferenceBackend.CPU,
    /** Minimum device RAM in MB recommended for this model */
    val minRamMb: Int = 2048,
    /** URL to the model's info/download page (e.g. Kaggle, HuggingFace) */
    val infoUrl: String = ""
)

enum class InferenceBackend { CPU, GPU }

enum class DownloadStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    DOWNLOADED,
    ERROR
}

data class ModelState(
    val info: ModelInfo,
    val downloadStatus: DownloadStatus = DownloadStatus.NOT_DOWNLOADED,
    val downloadProgress: Float = 0f,
    val errorMessage: String? = null
)
