package fpv.agroguardian.report

import org.junit.Assert.assertEquals
import org.junit.Test

class CsvWriterTest {

    @Test
    fun `quotes every cell and doubles embedded quotes`() {
        assertEquals("\"a\",\"b \"\"c\"\"\",\"\"\r\n", CsvWriter.row(listOf("a", "b \"c\"", null)))
    }

    @Test
    fun `neutralizes spreadsheet formulas`() {
        assertEquals("\"'=HYPERLINK(\"\"http://x\"\")\"", CsvWriter.cell("=HYPERLINK(\"http://x\")"))
        assertEquals("\"'+1\"", CsvWriter.cell("+1"))
        assertEquals("\"'-2\"", CsvWriter.cell("-2"))
        assertEquals("\"'@SUM(A1)\"", CsvWriter.cell("@SUM(A1)"))
    }

    @Test
    fun `numbers use a dot as decimal separator`() {
        assertEquals("\"0.9100\"", CsvWriter.cell(0.91))
        assertEquals("\"42\"", CsvWriter.cell(42))
    }
}
