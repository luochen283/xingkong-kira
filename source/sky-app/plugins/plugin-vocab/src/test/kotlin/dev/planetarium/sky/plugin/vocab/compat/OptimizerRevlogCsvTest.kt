package dev.planetarium.sky.plugin.vocab.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OptimizerRevlogCsvTest {
    @Test
    fun `encodes sorted rows with header and parses them back`() {
        val rows = listOf(
            RevlogRow(2, 1_700_000_100_000L, 3, 2, 4200),
            RevlogRow(1, 1_700_000_000_000L, 1, 0, null),
        )
        val csv = OptimizerRevlogCsv.encode(rows)
        assertEquals(
            "card_id,review_time,review_rating,review_state,review_duration\n" +
                "1,1700000000000,1,0,0\n" +
                "2,1700000100000,3,2,4200\n",
            csv,
        )
        val parsed = OptimizerRevlogCsv.parse(csv)
        assertEquals(2, parsed.size)
        assertEquals(RevlogRow(1, 1_700_000_000_000L, 1, 0, 0), parsed[0])
        assertEquals(RevlogRow(2, 1_700_000_100_000L, 3, 2, 4200), parsed[1])
        assertTrue(OptimizerRevlogCsv.parse("").isEmpty())
        assertTrue(runCatching { RevlogRow(1, 0, 5, 0, null) }.isFailure)
        assertTrue(runCatching { OptimizerRevlogCsv.parse("x,y,z,w") }.isFailure)
    }
}
