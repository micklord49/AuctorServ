package com.auctorserv.download

import android.content.Context
import android.util.Log
import com.auctorserv.data.ModelInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val TAG = "ModelDownloadManager"
private const val MODELS_DIR = "models"
private const val BUFFER_SIZE = 65_536 // 64 KB

/**
 * Downloads and manages .task model files on device storage.
 *
 * Files are stored in [Context.getFilesDir]/models so no storage permission
 * is required. The directory is private to the app and survives reinstalls
 * (unless the user clears app data).
 *
 * Models hosted on HuggingFace are served as raw files (no zip wrapper).
 * Gated models (e.g. Gemma) require a HuggingFace access token set via
 * [setHuggingFaceToken]. Get a token at huggingface.co/settings/tokens.
 */
class ModelDownloadManager(private val context: Context) {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .followRedirects(true)
        .build()

    // ── HuggingFace auth ───────────────────────────────────────────────────────

    @Volatile private var hfAuthHeader: String? = null

    /**
     * Stores a HuggingFace access token for authenticated downloads.
     * Tokens start with "hf_" and are created at huggingface.co/settings/tokens.
     * Required for gated models (e.g. Gemma) after accepting the license on the model page.
     */
    fun setHuggingFaceToken(token: String) {
        hfAuthHeader = "Bearer $token"
        Log.i(TAG, "HuggingFace token set")
    }

    fun clearHuggingFaceToken() {
        hfAuthHeader = null
        Log.i(TAG, "HuggingFace token cleared")
    }

    fun hasHuggingFaceToken(): Boolean = hfAuthHeader != null

    private val modelsDir: File
        get() = File(context.filesDir, MODELS_DIR).also { it.mkdirs() }

    // ── Query ──────────────────────────────────────────────────────────────────

    fun isDownloaded(model: ModelInfo): Boolean =
        modelFile(model).exists()

    fun modelFile(model: ModelInfo): File =
        File(modelsDir, model.fileName)

    fun modelFilePath(model: ModelInfo): String =
        modelFile(model).absolutePath

    fun listDownloadedModels(): List<String> =
        modelsDir.listFiles()?.map { it.name } ?: emptyList()

    fun usedStorageBytes(): Long =
        modelsDir.listFiles()?.sumOf { it.length() } ?: 0L

    // ── Download ───────────────────────────────────────────────────────────────

    /**
     * Downloads [model] from its [ModelInfo.downloadUrl] to device storage.
     *
     * HuggingFace serves .task files directly. If the model is gated, a token
     * must be set via [setHuggingFaceToken] and the license accepted on the
     * model page before calling this.
     *
     * @param onProgress invoked with a value 0..1 as bytes arrive.
     */
    suspend fun downloadModel(
        model: ModelInfo,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(model.downloadUrl.isNotBlank()) {
                "Model '${model.id}' has no download URL. Download the .task file manually " +
                        "and place it in the app's models directory."
            }

            val destFile = modelFile(model)
            val tempFile = File(modelsDir, "${model.fileName}.download.tmp")
            tempFile.delete()

            Log.i(TAG, "Downloading ${model.id} from ${model.downloadUrl}")

            // ── Build request ────────────────────────────────────────────────
            val requestBuilder = Request.Builder()
                .url(model.downloadUrl)
                .header("User-Agent", "AuctorServ/1.0 Android")
            hfAuthHeader?.let { requestBuilder.header("Authorization", it) }
            val request = requestBuilder.build()

            // ── Fetch ────────────────────────────────────────────────────────
            val response = httpClient.newCall(request).execute()
            when (response.code) {
                401 -> throw IOException(
                    "Unauthorised (HTTP 401). Set a HuggingFace access token in the Models screen."
                )
                403 -> throw IOException(
                    "Access denied (HTTP 403). Accept the model license on the HuggingFace model " +
                            "page, then try again. A valid access token is also required."
                )
                404 -> throw IOException(
                    "Model file not found (HTTP 404). The file may have moved — check the info page."
                )
                else -> if (!response.isSuccessful)
                    throw IOException("Download failed: HTTP ${response.code}.")
            }

            val body = response.body
                ?: throw IOException("Empty response body for ${model.downloadUrl}")

            val contentLength = body.contentLength()
            var bytesDownloaded = 0L

            // ── Stream to temp file, then atomic rename ───────────────────────
            body.byteStream().use { input ->
                tempFile.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var n: Int
                    while (input.read(buffer).also { n = it } != -1) {
                        if (!isActive) {
                            tempFile.delete()
                            throw IOException("Download cancelled")
                        }
                        output.write(buffer, 0, n)
                        bytesDownloaded += n
                        if (contentLength > 0) {
                            onProgress((bytesDownloaded.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }

            if (contentLength > 0 && bytesDownloaded < contentLength) {
                tempFile.delete()
                throw IOException("Download truncated: expected $contentLength, got $bytesDownloaded bytes.")
            }

            if (bytesDownloaded < 1024 * 1024) {
                val preview = tempFile.readBytes().take(256).toByteArray().toString(Charsets.UTF_8)
                if (preview.contains("version https://git-lfs.github.com/spec/v1")) {
                    tempFile.delete()
                    throw IOException("Downloaded an LFS pointer instead of the actual model. This usually happens if the URL is incorrect or authentication failed.")
                }
                if (preview.contains("<!DOCTYPE html>") || preview.contains("<html")) {
                    tempFile.delete()
                    throw IOException("Downloaded an HTML page instead of the model. Check your HuggingFace token and license status.")
                }
            }

            if (!tempFile.renameTo(destFile)) {
                tempFile.delete()
                throw IOException("Failed to finalise download for ${model.id}")
            }

            Log.i(TAG, "Download complete: ${model.id} (${bytesDownloaded / 1_048_576} MB)")
            destFile
        }
    }

    // ── Delete ─────────────────────────────────────────────────────────────────

    fun deleteModel(model: ModelInfo): Boolean {
        val deleted = modelFile(model).delete()
        // Also clean up any lingering temp file
        File(modelsDir, "${model.fileName}.tmp").delete()
        if (deleted) Log.i(TAG, "Deleted model: ${model.id}")
        return deleted
    }

    // ── Custom file import ─────────────────────────────────────────────────────

    /**
     * Copies a .task file from [sourceFile] into the models directory under
     * the app's internal storage. Useful when the user has side-loaded a model.
     */
    suspend fun importModelFile(
        sourceFile: File,
        targetFileName: String,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(sourceFile.exists()) { "Source file does not exist: ${sourceFile.path}" }

            val destFile = File(modelsDir, targetFileName)
            val totalBytes = sourceFile.length().toFloat()
            var copied = 0L

            sourceFile.inputStream().use { input ->
                destFile.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var n: Int
                    while (input.read(buffer).also { n = it } != -1) {
                        output.write(buffer, 0, n)
                        copied += n
                        if (totalBytes > 0) onProgress(copied / totalBytes)
                    }
                }
            }
            destFile
        }
    }
}
