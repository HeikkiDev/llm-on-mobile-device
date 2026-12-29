package dev.heikki.translator

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

class ModelDownloaderTest {
    @Test
    fun responseCodeDecidesHowToWrite() {
        assertEquals(ResponseAction.Append, responseAction(206))
        assertEquals(ResponseAction.Restart, responseAction(200))
        assertEquals(ResponseAction.Fail, responseAction(416))
        assertEquals(ResponseAction.Fail, responseAction(403))
    }

    @Test
    fun freeSpaceAccountsForAlreadyDownloadedBytes() {
        assertEquals(MODEL_SIZE_BYTES + 200_000_000L, requiredFreeBytes(0))
        assertEquals(200_000_000L, requiredFreeBytes(MODEL_SIZE_BYTES))
    }

    @Test
    fun completePartNeedsNoNetwork() {
        assertTrue(needsNetwork(0))
        assertTrue(needsNetwork(MODEL_SIZE_BYTES - 1))
        assertFalse(needsNetwork(MODEL_SIZE_BYTES))
    }

    @Test
    fun serverErrorsAskToTryLater() {
        assertEquals(R.string.server_unavailable, httpError(503).text)
        assertEquals(listOf<Any>(503), httpError(503).args.toList())
        assertEquals(R.string.http_error, httpError(400).text)
    }

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun modelIsValidOnlyWithTheExactSize() {
        val downloader = ModelDownloader(tmp.root, tmp.newFolder())
        assertFalse(downloader.isModelValid())
        RandomAccessFile(downloader.modelFile, "rw").use { it.setLength(1024) }
        assertFalse(downloader.isModelValid())
        RandomAccessFile(downloader.modelFile, "rw").use { it.setLength(MODEL_SIZE_BYTES) } // sparse, no disk cost
        assertTrue(downloader.isModelValid())
    }

    @Test
    fun localNameCarriesThePinnedRevision() {
        val revision = MODEL_URL.substringAfter("/resolve/").substringBefore("/")
        assertEquals("gemma-4-E2B-it-${revision.take(7)}.litertlm", MODEL_FILE)
    }

    @Test
    fun filesOfAnotherModelVersionAreDeleted() {
        val files = tmp.newFolder("files")
        val cache = tmp.newFolder("cache")
        val old = listOf(
            File(files, "gemma-4-E2B-it.litertlm"),
            File(files, "gemma-4-E2B-it.litertlm.part"),
            File(cache, "gemma-4-E2B-it.litertlm_1794435144_2588147712.xnnpack_cache"),
        )
        val kept = listOf(
            File(files, MODEL_FILE),
            File(files, "$MODEL_FILE.part"),
            File(files, "other"),
            File(cache, "${MODEL_FILE}_1798482370_2481831936.xnnpack_cache"),
        )
        (old + kept).forEach { it.writeText("x") }

        val downloader = ModelDownloader(files, cache)

        assertEquals(emptyList<File>(), old.filter { it.exists() })
        assertEquals(kept, kept.filter { it.exists() })
        assertEquals(1L, downloader.partialBytes())
    }

    private fun copyFailure(input: InputStream, output: OutputStream): Int? =
        try {
            runBlocking { copyChunks(input, output, 0) {} }
            null
        } catch (e: DownloadException) {
            e.text
        }

    @Test
    fun copyReportsBytesDone() {
        val done = runBlocking { copyChunks(ByteArrayInputStream(ByteArray(3_000_000)), ByteArrayOutputStream(), 10) {} }
        assertEquals(3_000_010L, done)
    }

    @Test
    fun failedReadMeansNoConnection() {
        val dropped = object : InputStream() {
            override fun read(): Int = throw IOException("connection reset")
        }
        assertEquals(R.string.no_connection, copyFailure(dropped, ByteArrayOutputStream()))
    }

    @Test
    fun failedWriteMeansStorageNotNetwork() {
        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("No space left on device")
        }
        assertEquals(R.string.storage_error, copyFailure(ByteArrayInputStream(ByteArray(10)), full))
    }
}
