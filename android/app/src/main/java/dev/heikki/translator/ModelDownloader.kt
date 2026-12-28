package dev.heikki.translator

import android.content.Context
import android.net.ConnectivityManager
import androidx.annotation.StringRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

// The only model this app uses (SPEC.md §2.1). Change these together, never one alone.
// The local name carries the revision, so files of another version are never taken for this one.
const val MODEL_FILE = "gemma-4-E2B-it-ee5aff3.litertlm"
const val MODEL_URL = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/ee5aff3ceb300961612fa38b314dd4ff8dfabea0/gemma-4-E2B-it.litertlm"
const val MODEL_SIZE_BYTES = 2_481_831_936L
const val MODEL_SHA256 = "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415"
const val VERIFY_SHA256 = true

private const val FREE_SPACE_MARGIN_BYTES = 200_000_000L
private const val BUFFER_BYTES = 1 shl 20
private const val TIMEOUT_MS = 30_000
private const val PROGRESS_INTERVAL_MS = 500L

/** A download failure the UI shows: [text] is a string resource, formatted with [args]. */
class DownloadException(@StringRes val text: Int, vararg val args: Any) : Exception()

enum class NetworkKind { None, Unmetered, Metered }

enum class ResponseAction { Append, Restart, Fail }

/** 206 = server honoured our Range header; 200 = it sent the whole file. */
fun responseAction(code: Int): ResponseAction = when (code) {
    HttpURLConnection.HTTP_PARTIAL -> ResponseAction.Append
    HttpURLConnection.HTTP_OK -> ResponseAction.Restart
    else -> ResponseAction.Fail
}

/** A complete `.part` (stopped while verifying) only needs verification, which works offline. */
fun needsNetwork(downloadedBytes: Long): Boolean = downloadedBytes < MODEL_SIZE_BYTES

fun requiredFreeBytes(downloadedBytes: Long): Long =
    MODEL_SIZE_BYTES - downloadedBytes + FREE_SPACE_MARGIN_BYTES

fun httpError(code: Int): DownloadException = when (code) {
    403, 404, 410, 429, in 500..599 -> DownloadException(R.string.server_unavailable, code)
    else -> DownloadException(R.string.http_error, code)
}

/**
 * Copies [input] to [output] and returns the total bytes done (starting from [start]).
 * A failed read means the network dropped; a failed write means the device storage did.
 */
suspend fun copyChunks(input: InputStream, output: OutputStream, start: Long, onProgress: (Long) -> Unit): Long {
    val buffer = ByteArray(BUFFER_BYTES)
    var done = start
    var lastReport = 0L
    while (done <= MODEL_SIZE_BYTES) {
        currentCoroutineContext().ensureActive()
        val read = try {
            input.read(buffer)
        } catch (e: IOException) {
            throw DownloadException(R.string.no_connection)
        }
        if (read < 0) break
        try {
            output.write(buffer, 0, read)
        } catch (e: IOException) {
            throw DownloadException(R.string.storage_error)
        }
        done += read
        val now = System.nanoTime() / 1_000_000
        if (now - lastReport >= PROGRESS_INTERVAL_MS) {
            onProgress(done)
            lastReport = now
        }
    }
    return done
}

fun formatGb(bytes: Long): String = String.format(Locale.US, "%.1f GB", bytes / 1e9)

fun networkKind(context: Context): NetworkKind {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    return when {
        cm.activeNetwork == null -> NetworkKind.None
        cm.isActiveNetworkMetered -> NetworkKind.Metered
        else -> NetworkKind.Unmetered
    }
}

/** Model, `.part` or engine cache of another model version. */
fun isOldModelFile(name: String): Boolean = ".litertlm" in name && !name.startsWith(MODEL_FILE)

/** Resumable one-time download of the model into [dir] (app `filesDir`). Holds no UI state. */
class ModelDownloader(dir: File, cacheDir: File) {
    val modelFile = File(dir, MODEL_FILE)
    private val partFile = File(dir, "$MODEL_FILE.part")

    init {
        // After an update that changes the model: free the old one's space (~3.5 GB) before the new download.
        for (folder in listOf(dir, cacheDir)) {
            folder.listFiles { file -> isOldModelFile(file.name) }?.forEach { it.delete() }
        }
    }

    fun isModelValid(): Boolean = modelFile.length() == MODEL_SIZE_BYTES

    fun partialBytes(): Long = partFile.length()

    fun deleteModel() {
        modelFile.delete()
    }

    suspend fun download(onProgress: (Long) -> Unit, onVerifying: () -> Unit) = withContext(Dispatchers.IO) {
        if (partFile.length() > MODEL_SIZE_BYTES) partFile.delete()
        var done = partFile.length()

        val needed = requiredFreeBytes(done)
        if (partFile.parentFile!!.usableSpace < needed) {
            throw DownloadException(R.string.not_enough_space, formatGb(needed))
        }

        if (done < MODEL_SIZE_BYTES) {
            val connection = URL(MODEL_URL).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = true
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                if (done > 0) connection.setRequestProperty("Range", "bytes=$done-")

                val code = connection.responseCode
                val append = when (responseAction(code)) {
                    ResponseAction.Append -> true
                    ResponseAction.Restart -> false
                    ResponseAction.Fail -> throw httpError(code)
                }
                if (!append) done = 0

                connection.inputStream.use { input ->
                    val output = try {
                        FileOutputStream(partFile, append)
                    } catch (e: IOException) {
                        throw DownloadException(R.string.storage_error)
                    }
                    output.use { copyChunks(input, it, done, onProgress) }
                }
            } catch (e: IOException) {
                throw DownloadException(R.string.no_connection)
            } finally {
                connection.disconnect()
            }
        }

        val length = partFile.length()
        onProgress(length)
        if (length > MODEL_SIZE_BYTES) {
            partFile.delete()
            throw DownloadException(R.string.download_corrupted)
        }
        if (length < MODEL_SIZE_BYTES) throw DownloadException(R.string.no_connection)

        if (VERIFY_SHA256) {
            onVerifying()
            if (sha256(partFile) != MODEL_SHA256) {
                partFile.delete()
                throw DownloadException(R.string.download_corrupted)
            }
        }
        if (!partFile.renameTo(modelFile)) throw DownloadException(R.string.save_failed)
    }

    private suspend fun sha256(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
}
