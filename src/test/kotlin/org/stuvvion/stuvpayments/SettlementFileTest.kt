package org.stuvvion.stuvpayments

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.stuvvion.stuvpayments.settlements.domain.SettlementFile
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException

class SettlementFileTest {
    @Test fun `reads commas and the Spanish Excel format`() {
        val plain = SettlementFile.parse("transaccion,bruto,neto,fecha\nCI-1,112.50,107.01,2026-12-23\n")
        val excel = SettlementFile.parse("\uFEFFTransaccion;Bruto;Neto;Fecha\r\nCI-1;112,5;107,01;2026-12-23\r\n")
        assertEquals(plain, excel)
        assertEquals(11_250, plain.single().grossCents)
        assertEquals(10_701, plain.single().netCents)
    }

    @Test fun `one bad line rejects the file and names the line`() {
        for (bad in listOf("CI-1,10,11,2026-12-23", "CI-1,-1,0,2026-12-23", "CI-1,1.005,1,2026-12-23", "CI-1,10,9,23/12/2026", "CI 1,10,9,2026-12-23", "CI-1,10,9")) {
            val e = assertFailsWith<InvalidInputException>(bad) { SettlementFile.parse("transaccion,bruto,neto,fecha\nCI-0,10,9,2026-12-23\n$bad") }
            assertEquals(true, e.message!!.startsWith("line 3"), e.message)
        }
        assertFailsWith<InvalidInputException> { SettlementFile.parse("") }
        assertFailsWith<InvalidInputException> { SettlementFile.parse("a,b,c,d\n1,2,3,4") }
    }
}
