package app.openrecord.recording

import android.media.MediaCodec
import android.media.MediaMuxer
import android.media.MediaFormat
import java.nio.ByteBuffer

/**
 * Wraps MediaMuxer: starts it once every expected track has a format, queues samples that arrive
 * early, and guarantees strictly increasing timestamps per track (a common cause of muxer crashes).
 */
class SafeMuxer(private val mm: MediaMuxer, private val expected: Int) {
    private class Pending(val t: Int, val data: ByteArray, val pts: Long, val flags: Int)

    private var added = 0
    private var started = false
    private val idx = intArrayOf(-1, -1) // 0 = video, 1 = audio
    private val last = longArrayOf(-1, -1)
    private val pending = ArrayList<Pending>()
    private var pendingBytes = 0
    private val bi = MediaCodec.BufferInfo()

    @Volatile var wrote = false; private set
    @Volatile var failed = false; private set
    @Volatile var error = ""; private set
    private var errors = 0

    @Synchronized fun addTrack(video: Boolean, f: MediaFormat) {
        val t = if (video) 0 else 1
        if (idx[t] >= 0) return
        idx[t] = mm.addTrack(f)
        added++
        if (added == expected) {
            mm.start()
            started = true
            for (p in pending) put(p.t, ByteBuffer.wrap(p.data), p.pts, p.flags)
            pending.clear()
            pendingBytes = 0
        }
    }

    @Synchronized fun write(video: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (failed) return
        val t = if (video) 0 else 1
        if (!started) {
            if (pendingBytes < 24_000_000) {
                val a = ByteArray(info.size)
                buf.get(a)
                pending.add(Pending(t, a, info.presentationTimeUs, info.flags))
                pendingBytes += a.size
            }
            return
        }
        put(t, buf, info.presentationTimeUs, info.flags)
    }

    private fun put(t: Int, buf: ByteBuffer, pts: Long, flags: Int) {
        var p = pts
        if (p <= last[t]) p = last[t] + 1
        last[t] = p
        bi.set(buf.position(), buf.remaining(), p, flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
        try {
            mm.writeSampleData(idx[t], buf, bi)
            wrote = true
            errors = 0
        } catch (e: Exception) {
            // One bad sample shouldn't end the recording; give up only if writes keep failing.
            error = e.javaClass.simpleName + ": " + e.message
            if (++errors >= 20) failed = true
        }
    }

    /** Returns true if the file contains data and was closed cleanly. */
    @Synchronized fun finish(): Boolean {
        var ok = started && wrote
        try { if (started) mm.stop() } catch (e: Exception) { ok = false }
        try { mm.release() } catch (_: Exception) { }
        return ok
    }
}
