package io.github.akaisin.musickioku

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import javax.net.ssl.HttpsURLConnection

/** Export the original bytes of an explicitly authorized standalone FLAC resource. */
internal object LosslessExport {
    private const val MaxBytes = 2L * 1024 * 1024 * 1024
    private const val HeaderBytes = 42

    fun download(uri: URI, openOutput: () -> OutputStream, checkActive: () -> Unit) {
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (connection.responseCode != HttpURLConnection.HTTP_OK ||
                connection.getHeaderField("Content-Range") != null ||
                !(connection.contentEncoding == null || connection.contentEncoding.equals("identity", true))
            ) throw IOException("The server did not return a complete FLAC file.")
            connection.inputStream.use { copyFlac(it, connection.contentLengthLong, openOutput, checkActive) }
        } finally {
            connection.disconnect()
        }
    }

    internal fun copyFlac(
        input: InputStream,
        contentLength: Long,
        openOutput: () -> OutputStream,
        checkActive: () -> Unit = {},
    ) {
        if (contentLength != -1L && contentLength !in (HeaderBytes + 1L)..MaxBytes) {
            throw IOException("FLAC exports must be at most 2 GiB and contain audio data.")
        }
        val header = ByteArray(HeaderBytes)
        var offset = 0
        while (offset < header.size) {
            checkActive()
            val count = input.read(header, offset, header.size - offset)
            if (count <= 0) throw IOException("The response has no complete FLAC STREAMINFO header.")
            offset += count
        }
        if (!validFlacHeader(header)) throw IOException("The response is not a standalone FLAC file.")

        checkActive()
        openOutput().use { output ->
            output.write(header)
            val buffer = ByteArray(64 * 1024)
            var size = header.size.toLong()
            val limit = if (contentLength >= 0) contentLength else MaxBytes
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0 || size + count > limit) throw IOException("Unexpected FLAC response length.")
                output.write(buffer, 0, count)
                size += count
            }
            if (size == header.size.toLong() || (contentLength >= 0 && size != contentLength)) {
                throw IOException("The FLAC transfer ended early.")
            }
        }
    }

    private fun validFlacHeader(header: ByteArray): Boolean {
        // The desktop raw FLAC path requires fLaC. Validate the mandatory 34-byte
        // STREAMINFO block before writing into the selected document.
        if (!header.copyOfRange(0, 4).contentEquals(byteArrayOf(0x66, 0x4c, 0x61, 0x43)) ||
            header[4].toInt() and 0x7f != 0 || header[5] != 0.toByte() ||
            header[6] != 0.toByte() || header[7] != 34.toByte()
        ) return false
        val packed = (18..21).fold(0) { value, index -> (value shl 8) or (header[index].toInt() and 0xff) }
        return packed ushr 12 != 0 && ((packed ushr 4) and 31) + 1 >= 4
    }
}
