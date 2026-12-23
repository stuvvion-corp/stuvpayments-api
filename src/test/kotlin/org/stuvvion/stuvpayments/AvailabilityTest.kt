package org.stuvvion.stuvpayments

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import org.stuvvion.stuvpayments.availability.domain.Span
import org.stuvvion.stuvpayments.availability.domain.monthly

class AvailabilityTest {
    private fun span(a: String, b: String) = Span(Instant.parse(a), Instant.parse(b))

    @Test fun `each month counts only its own part of an outage, in Ecuador time`() {
        // Medido desde el 31 de enero a las 0:00; caída de 23:00 a 1:00 del 1 de febrero (hora de Ecuador).
        val up = listOf(span("2027-01-31T05:00:00Z", "2027-02-01T04:00:00Z"), span("2027-01-31T06:00:00Z", "2027-01-31T07:00:00Z"), span("2027-02-01T06:00:00Z", "2027-02-02T05:00:00Z"))
        val (feb, jan) = monthly(up, Instant.parse("2027-02-02T05:00:00Z"), 12)
        assertEquals("2027-01 95.833 3600", "${jan.month} ${jan.percent} ${jan.downSeconds}"); assertEquals("2027-02 95.833 3600", "${feb.month} ${feb.percent} ${feb.downSeconds}")
        assertEquals(listOf(span("2027-02-01T05:00:00Z", "2027-02-01T06:00:00Z")), feb.outages)
        assertEquals(2, monthly(up, Instant.parse("2027-02-02T05:00:00Z"), 12).size)
    }

    @Test fun `a tiny outage never shows as one hundred percent`() {
        val up = listOf(span("2027-03-01T05:00:00Z", "2027-03-20T05:00:00Z"), span("2027-03-20T05:00:01Z", "2027-03-31T05:00:00Z"))
        assertEquals("99.999", monthly(up, Instant.parse("2027-03-31T05:00:00Z"), 1).single().percent.toString())
        assertEquals(emptyList(), monthly(emptyList(), Instant.EPOCH, 3))
    }
}
