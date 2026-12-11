package io.github.akaisin.musickioku

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

/** HTTPS producer for the native one-block-per-segment cache. */
internal class HttpSegmentSession private constructor(
    private val plan: Plan,
    private val format: DirectAudioSource.Format,
    val handle: Long
) : AutoCloseable {
    internal data class Plan(val durationMs: Long, val starts: DoubleArray, val urls: List<URI>)

    private val closed = AtomicBoolean()
    private val connections = ConcurrentHashMap.newKeySet<HttpsURLConnection>()
    private val pool = Executors.newFixedThreadPool(4) { work ->
        Thread(work, "MusicKioku-Segment").apply { isDaemon = true }
    }

    private fun alive() = !closed.get() && NativeRangeTransport.alive(handle)

    private fun runWorker() {
        val claim = LongArray(4)
        try {
            while (alive()) {
                when (NativeRangeTransport.claim(handle, claim)) {
                    -1 -> return
                    0 -> { Thread.sleep(50); continue }
                    1 -> Unit
                    else -> throw InvalidResponse()
                }
                val index = claim[0].toInt()
                val data = retrying(::alive) {
                    val connection = connection(plan.urls[index])
                    connections.add(connection)
                    try {
                        readBody(connection, MAX_SEGMENT_BYTES, ::alive)
                    } finally {
                        connections.remove(connection)
                        connection.disconnect()
                    }
                }
                if (!alive()) return
                if (data.isEmpty() && !shortHlsTail(index)) throw InvalidResponse()
                val isTs = format == DirectAudioSource.Format.HLS && data.size > 376 &&
                    data[0] == 0x47.toByte() && data[188] == 0x47.toByte() && data[376] == 0x47.toByte()
                if (!NativeRangeTransport.publishSegment(handle, claim[0], claim[3], data, isTs)) {
                    throw InvalidResponse()
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: Exception) {
            if (!closed.get()) NativeRangeTransport.fail(handle)
        } catch (_: LinkageError) {
            if (!closed.get()) runCatching { NativeRangeTransport.fail(handle) }
        }
    }

    private fun shortHlsTail(index: Int) = format == DirectAudioSource.Format.HLS &&
        index == plan.urls.lastIndex && index > 0 && plan.durationMs - plan.starts[index] * 1000.0 < 10.0

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            NativeRangeTransport.close(handle)
        } finally {
            pool.shutdownNow()
            connections.forEach { runCatching { it.disconnect() } }
        }
    }

    private class InvalidResponse : IOException("Invalid HTTPS media response")

    companion object {
        private const val MAX_SEGMENT_BYTES = 8 * 1024 * 1024
        private const val MAX_MANIFEST_BYTES = 1024 * 1024

        fun resolve(uri: URI, format: DirectAudioSource.Format, owner: RangeCancellation): Plan? {
            return try {
                val manifest = retrying(owner::active) {
                    val connection = connection(uri)
                    val probe = AutoCloseable { connection.disconnect() }
                    if (!owner.attach(probe)) throw InvalidResponse()
                    try {
                        readBody(connection, MAX_MANIFEST_BYTES, owner::active).toString(Charsets.UTF_8)
                    } finally {
                        try { probe.close() } finally { owner.detach(probe) }
                    }
                }
                val values = NativeRangeTransport.parseManifest(format.nativeId, uri.toString(), manifest) ?: return null
                val count = (values.size - 1) / 2
                val duration = values.first().toLong()
                val starts = DoubleArray(count) { values[1 + 2 * it].toDouble() }
                val urls = List(count) {
                    val value = values[2 + 2 * it]
                    if (!DirectAudioSource.validHttps(value)) throw InvalidResponse()
                    URI(value)
                }
                Plan(duration, starts, urls).takeIf { owner.active() }
            } catch (_: Exception) {
                null
            } catch (_: LinkageError) {
                null
            }
        }

        fun open(plan: Plan, format: DirectAudioSource.Format, owner: RangeCancellation): HttpSegmentSession? {
            if (!owner.active()) return null
            val handle = NativeRangeTransport.createSegments(plan.urls.size, true)
            if (handle <= 0) return null
            val session = HttpSegmentSession(plan, format, handle)
            if (!owner.attach(session)) return null
            return try {
                repeat(4) { session.pool.execute(session::runWorker) }
                session
            } catch (_: RuntimeException) {
                owner.detach(session)
                session.close()
                null
            }
        }

        private fun connection(uri: URI) = (uri.toURL().openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 5000
            readTimeout = 10000
            setRequestProperty("Accept-Encoding", "identity")
        }

        private fun readBody(connection: HttpsURLConnection, limit: Int, active: () -> Boolean): ByteArray {
            if (!active()) throw InvalidResponse()
            val status = connection.responseCode
            if (HttpRangePolicy.retryable(status)) throw IOException("Temporary HTTPS response")
            val encoding = connection.contentEncoding
            val advertised = connection.contentLengthLong
            if (status != 200 || connection.getHeaderField("Content-Range") != null ||
                (encoding != null && !encoding.equals("identity", ignoreCase = true)) || advertised > limit) {
                throw InvalidResponse()
            }
            val deadline = System.nanoTime() + 15_000_000_000L
            val buffer = ByteArray(16384)
            val body = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                while (active() && System.nanoTime() < deadline) {
                    val count = input.read(buffer)
                    if (count < 0) {
                        if (advertised >= 0 && body.size().toLong() != advertised) throw IOException("Short HTTPS response")
                        return body.toByteArray()
                    }
                    if (count > limit - body.size()) throw InvalidResponse()
                    body.write(buffer, 0, count)
                }
            }
            throw IOException("HTTPS response deadline")
        }

        private inline fun <T> retrying(active: () -> Boolean, work: () -> T): T {
            var retries = 0
            while (active()) {
                try {
                    return work()
                } catch (error: IOException) {
                    if (error is InvalidResponse || !active() || retries >= HttpRangePolicy.RETRIES) throw error
                    Thread.sleep(HttpRangePolicy.delayMs(++retries))
                }
            }
            throw InvalidResponse()
        }
    }
}
