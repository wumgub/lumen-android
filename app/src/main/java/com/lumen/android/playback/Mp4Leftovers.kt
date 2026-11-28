package com.lumen.android.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import java.io.FileInputStream
import java.nio.ByteBuffer

/**
 * Some downloaded .m4a files are fragmented MP4s that were decrypted but kept
 * their encryption boxes (senc, saiz, saio) in every fragment, while the track
 * itself says it isn't encrypted. Other players ignore them; ExoPlayer (up to
 * at least 1.11) crashes on them with a NullPointerException. Reading through
 * [Mp4LeftoversDataSource] renames those boxes to "free" as the bytes go by,
 * which keeps every offset the same. The file itself is never touched.
 */
object Mp4Leftovers {
    private val FREE = "free".toByteArray()
    private val LEFTOVERS = setOf("senc", "saiz", "saio")
    // Only an enca/encv sample entry means encrypted, as for ExoPlayer: these
    // files keep a sinf box too, inside a plain mp4a entry.
    private val ENCRYPTED = listOf("enca", "encv").map { it.toByteArray() }
    private const val MAX_MOOV = 16 shl 20

    /**
     * Where the type of each leftover box starts. [readAt] reads up to len
     * bytes at a position and returns how many it got. Empty for anything
     * that isn't a fragmented MP4, or one that really is encrypted.
     */
    fun find(size: Long, readAt: (pos: Long, buf: ByteArray, len: Int) -> Int): LongArray {
        val header = ByteArray(16)
        fun box(at: Long, end: Long): Pair<Long, String>? {
            if (at + 8 > end || readAt(at, header, 16.coerceAtMost((end - at).toInt())) < 8) return null
            var len = ByteBuffer.wrap(header, 0, 8).int.toLong() and 0xffffffffL
            if (len == 1L) len = ByteBuffer.wrap(header, 8, 8).long
            if (len == 0L) len = end - at
            if (len < 8 || at + len > end) return null
            return len to String(header, 4, 4, Charsets.ISO_8859_1)
        }
        val first = box(0, size) ?: return LongArray(0)
        if (first.second != "ftyp") return LongArray(0)
        val out = ArrayList<Long>()
        var at = 0L
        while (true) {
            val (len, type) = box(at, size) ?: break
            when (type) {
                "moov" -> {
                    // A real encrypted track can't be played anyway; leave it alone.
                    if (len > MAX_MOOV) return LongArray(0)
                    val moov = ByteArray(len.toInt())
                    if (readAt(at, moov, moov.size) < moov.size) return LongArray(0)
                    if (ENCRYPTED.any { indexOf(moov, it) >= 0 }) return LongArray(0)
                }
                "moof" -> {
                    var c = at + 8
                    while (true) {
                        val (cl, ct) = box(c, at + len) ?: break
                        if (ct == "traf") {
                            var t = c + 8
                            while (true) {
                                val (tl, tt) = box(t, c + cl) ?: break
                                if (tt in LEFTOVERS) out.add(t + 4)
                                t += tl
                            }
                        }
                        c += cl
                    }
                }
            }
            at += len
        }
        return out.toLongArray()
    }

    /** Rename any leftover box types inside buf[offset, offset + n), which starts at file position [pos]. */
    fun patch(buf: ByteArray, offset: Int, n: Int, pos: Long, types: LongArray) {
        for (t in types) {
            for (k in 0 until 4) {
                val p = t + k - pos
                if (p in 0 until n) buf[offset + p.toInt()] = FREE[k]
            }
        }
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}

/** Plays local files through [Mp4Leftovers]; everything else passes straight through. */
@OptIn(UnstableApi::class)
class Mp4LeftoversDataSource(private val context: Context, private val upstream: DataSource) : DataSource {
    private var types = LongArray(0)
    private var pos = 0L

    override fun open(dataSpec: DataSpec): Long {
        types = scan(dataSpec.uri)
        pos = dataSpec.position
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = upstream.read(buffer, offset, length)
        if (n > 0) {
            if (types.isNotEmpty()) Mp4Leftovers.patch(buffer, offset, n, pos, types)
            pos += n
        }
        return n
    }

    private fun scan(uri: Uri): LongArray {
        if (uri.scheme != "content" && uri.scheme != "file") return LongArray(0)
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                FileInputStream(fd.fileDescriptor).channel.use { ch ->
                    val found = Mp4Leftovers.find(ch.size()) { at, buf, len ->
                        // Media files come through FUSE, which can hand back less than asked for.
                        val b = ByteBuffer.wrap(buf, 0, len)
                        while (b.hasRemaining() && ch.read(b, at + b.position()) > 0) Unit
                        b.position()
                    }
                    PlaybackLog.add("scan: ${found.size} leftover encryption boxes")
                    found
                }
            }
        }.getOrElse {
            PlaybackLog.add("scan failed: $it")
            null
        } ?: LongArray(0)
    }

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)
    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun close() = upstream.close()

    class Factory(private val context: Context) : DataSource.Factory {
        private val upstream = DefaultDataSource.Factory(context)
        override fun createDataSource(): DataSource = Mp4LeftoversDataSource(context, upstream.createDataSource())
    }
}
