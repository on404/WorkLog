package io.github.on404.worklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The compact entries file: exact round trip, small, and damage is always noticed. */
class SessionCodecTest {
    private val t0 = 1_796_219_194_123L     // with milliseconds

    private val sample = listOf(
        WorkSession(1, t0, t0 + 8 * 3_600_000L + 17),
        WorkSession(5, t0 + 86_400_000L, null),                 // check-in only
        WorkSession(2, null, t0 + 2 * 86_400_000L),             // check-out only
        WorkSession(9, t0 + 3 * 86_400_000L, t0 + 3 * 86_400_000L + 1),
        WorkSession(4, t0 + 3 * 86_400_000L, t0 + 3 * 86_400_000L + 30 * 3_600_000L)   // same start time
    )

    @Test fun roundTrip_isExact() {
        val back = SessionCodec.decode(SessionCodec.encode(sample))
        assertEquals(sample.sortedBy { it.time }.map { Triple(it.id, it.checkIn, it.checkOut) },
            back.map { Triple(it.id, it.checkIn, it.checkOut) })
    }

    @Test fun empty_roundTrip() {
        assertEquals(emptyList<WorkSession>(), SessionCodec.decode(SessionCodec.encode(emptyList())))
    }

    @Test fun aboutTenBytesAnEntry() {
        val list = (0 until 5000).map { i -> WorkSession(i + 1L, t0 + i * 43_200_000L, t0 + i * 43_200_000L + 4 * 3_600_000L) }
        val size = SessionCodec.encode(list).size
        assertTrue("$size bytes", size < 5000 * 11)
        assertEquals(list.map { it.checkIn to it.checkOut }, SessionCodec.decode(SessionCodec.encode(list)).map { it.checkIn to it.checkOut })
    }

    @Test fun damage_isAlwaysNoticed() {
        val good = SessionCodec.encode(sample)
        for (i in good.indices) {
            for (bit in 0 until 8) {
                val bad = good.copyOf().also { it[i] = (it[i].toInt() xor (1 shl bit)).toByte() }
                try {
                    SessionCodec.decode(bad)
                    fail("byte $i bit $bit not noticed")
                } catch (e: SessionCodec.Corrupt) {
                    // expected
                }
            }
        }
        for (cut in 0 until good.size) {
            try {
                SessionCodec.decode(good.copyOf(cut))
                fail("cut at $cut not noticed")
            } catch (e: SessionCodec.Corrupt) {
                // expected
            }
        }
    }
}
