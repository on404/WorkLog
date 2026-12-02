package io.github.on404.worklog

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/**
 * The compact file format for the entries (about 10 bytes per entry; the old JSON in settings
 * took about 70). Entries are sorted by time and stored as differences, which are small numbers:
 *
 *   "WLOG" · version · count · for each entry: id, (time - previous time) × 4 + kind, [duration],
 *   extras (version 2: bit 0 = note follows, bit 1 = job follows), [job], [note length, note UTF-8]
 *   · CRC32 of everything before it
 * Version 1 files (3.2) have no extras and are still read.
 *
 * Numbers are variable-length (1 byte up to 127, 2 up to 16 383 ...). Times keep full millisecond
 * precision. kind: 0 = check-in and check-out, 1 = check-in only, 2 = check-out only.
 * The checksum catches a damaged file, so it is never read as wrong hours.
 */
object SessionCodec {
    private val MAGIC = byteArrayOf('W'.code.toByte(), 'L'.code.toByte(), 'O'.code.toByte(), 'G'.code.toByte())
    const val VERSION = 2
    const val MAX_NOTE = 200

    class Corrupt(message: String) : Exception(message)

    fun encode(sessions: List<WorkSession>): ByteArray {
        val out = ByteArrayOutputStream(16 + sessions.size * 12)
        out.write(MAGIC)
        out.write(VERSION)
        val sorted = sessions.filter { it.checkIn != null || it.checkOut != null }.sortedBy { it.time }
        writeVar(out, sorted.size.toLong())
        var prev = 0L
        for (s in sorted) {
            val kind = when {
                s.checkIn != null && s.checkOut != null -> 0
                s.checkIn != null -> 1
                else -> 2
            }
            val time = s.time
            writeVar(out, s.id)
            writeVar(out, zigzag(time - prev) shl 2 or kind.toLong())
            if (kind == 0) writeVar(out, zigzag(s.checkOut!! - s.checkIn!!))
            val note = s.note?.trim()?.take(MAX_NOTE)?.takeIf { it.isNotEmpty() }
            val extras = (if (note != null) 1 else 0) or (if (s.job != 0) 2 else 0)
            writeVar(out, extras.toLong())
            if (s.job != 0) writeVar(out, s.job.toLong())
            if (note != null) {
                val b = note.toByteArray(Charsets.UTF_8)
                writeVar(out, b.size.toLong())
                out.write(b)
            }
            prev = time
        }
        val crc = CRC32().apply { update(out.toByteArray()) }.value
        for (i in 0 until 4) out.write((crc ushr (8 * i)).toInt() and 0xFF)
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): List<WorkSession> {
        if (bytes.size < 10 || !bytes.copyOfRange(0, 4).contentEquals(MAGIC)) throw Corrupt("not an entries file")
        val body = bytes.size - 4
        val crc = CRC32().apply { update(bytes, 0, body) }.value
        var stored = 0L
        for (i in 0 until 4) stored = stored or ((bytes[body + i].toLong() and 0xFF) shl (8 * i))
        if (crc != stored) throw Corrupt("checksum")
        val version = bytes[4].toInt()
        if (version < 1 || version > VERSION) throw Corrupt("version")
        val r = Reader(bytes, 5, body)
        val count = r.next()
        if (count < 0 || count > body) throw Corrupt("count")
        val list = ArrayList<WorkSession>(count.toInt())
        var prev = 0L
        repeat(count.toInt()) {
            val id = r.next()
            val packed = r.next()
            val kind = (packed and 3).toInt()
            val time = prev + unzigzag(packed ushr 2)
            prev = time
            var s = when (kind) {
                0 -> WorkSession(id, time, time + unzigzag(r.next()))
                1 -> WorkSession(id, time, null)
                2 -> WorkSession(id, null, time)
                else -> throw Corrupt("kind")
            }
            if (version >= 2) {
                val extras = r.next()
                if (extras and 3L.inv() != 0L) throw Corrupt("extras")
                if (extras and 2L != 0L) s = s.copy(job = r.next().toInt())
                if (extras and 1L != 0L) {
                    val len = r.next().toInt()
                    if (len < 0 || len > MAX_NOTE * 4) throw Corrupt("note")
                    s = s.copy(note = String(r.bytes(len), Charsets.UTF_8))
                }
            }
            list += s
        }
        if (r.pos != body) throw Corrupt("length")
        return list
    }

    private fun zigzag(v: Long) = (v shl 1) xor (v shr 63)
    private fun unzigzag(v: Long) = (v ushr 1) xor -(v and 1)

    private fun writeVar(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private class Reader(val b: ByteArray, var pos: Int, val end: Int) {
        fun bytes(n: Int): ByteArray {
            if (n > end - pos) throw Corrupt("truncated")
            return b.copyOfRange(pos, pos + n).also { pos += n }
        }

        fun next(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                if (pos >= end || shift > 63) throw Corrupt("truncated")
                val x = b[pos++].toInt()
                result = result or ((x and 0x7F).toLong() shl shift)
                if (x and 0x80 == 0) return result
                shift += 7
            }
        }
    }
}
