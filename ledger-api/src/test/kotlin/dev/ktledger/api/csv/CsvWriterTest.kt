package dev.ktledger.api.csv

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.StringWriter
import java.math.BigDecimal

class CsvWriterTest {
    private fun write(vararg cells: Any?): String = StringWriter().also { CsvWriter(it).row(*cells) }.toString()

    @Test
    fun `writes plain cells separated by commas with CRLF`() {
        write("a", 1, null, "b") shouldBe "a,1,,b\r\n"
    }

    @Test
    fun `quotes cells containing separators, quotes or newlines`() {
        write("a,b", "say \"hi\"", "multi\nline") shouldBe "\"a,b\",\"say \"\"hi\"\"\",\"multi\nline\"\r\n"
    }

    @Test
    fun `numbers are written without scientific notation or neutralising`() {
        write(BigDecimal("-1E+3"), BigDecimal("-12.50"), -3) shouldBe "-1000,-12.50,-3\r\n"
    }

    @Test
    fun `neutralises spreadsheet formulas in text cells`() {
        write("=SUM(A1:A2)", "+1", "-x", "@cmd", "safe") shouldBe "'=SUM(A1:A2),'+1,'-x,'@cmd,safe\r\n"
    }

    @Test
    fun `list rows behave like vararg rows`() {
        StringWriter().also { CsvWriter(it).row(listOf("x", "y")) }.toString() shouldBe "x,y\r\n"
    }
}
