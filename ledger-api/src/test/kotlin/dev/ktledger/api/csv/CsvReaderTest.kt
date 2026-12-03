package dev.ktledger.api.csv

import dev.ktledger.domain.ValidationException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.io.StringWriter

class CsvReaderTest {
    @Test
    fun `parses simple rows with either line ending`() {
        CsvReader.parse("a,b\r\nc,d\ne,f") shouldBe listOf(listOf("a", "b"), listOf("c", "d"), listOf("e", "f"))
    }

    @Test
    fun `keeps empty fields and skips blank lines`() {
        CsvReader.parse("a,,c\n\n,x,\n") shouldBe listOf(listOf("a", "", "c"), listOf("", "x", ""))
    }

    @Test
    fun `handles quotes, escaped quotes and embedded newlines`() {
        CsvReader.parse("\"a,b\",\"say \"\"hi\"\"\",\"two\nlines\"\n") shouldBe listOf(listOf("a,b", "say \"hi\"", "two\nlines"))
    }

    @Test
    fun `rejects broken quoting with the line number`() {
        shouldThrow<ValidationException> { CsvReader.parse("ok\n\"never closed") }.message shouldContain "line 2"
        shouldThrow<ValidationException> { CsvReader.parse("\"a\"b,c") }.message shouldContain "after closing quote"
    }

    @Test
    fun `round trips with the writer`() {
        val rows = listOf(listOf("code", "name"), listOf("1000", "Cash, \"petty\""), listOf("2000", "multi\nline"))
        val text = StringWriter().also { out -> CsvWriter(out).let { w -> rows.forEach { w.row(it) } } }.toString()
        CsvReader.parse(text) shouldBe rows
    }

    @Test
    fun `empty input has no rows`() {
        CsvReader.parse("") shouldBe emptyList()
    }
}
