package dev.ktledger.api.csv

import dev.ktledger.domain.ValidationException

/** RFC 4180 parser: quoted fields, doubled quotes, CRLF or LF line endings, newlines inside quotes. */
object CsvReader {
    fun parse(text: String): List<List<String>> = Parser(text).parse()

    private class Parser(
        private val text: String,
    ) {
        private val rows = mutableListOf<List<String>>()
        private var row = mutableListOf<String>()
        private val field = StringBuilder()
        private var inQuotes = false
        private var pos = 0
        private var line = 1

        fun parse(): List<List<String>> {
            while (pos < text.length) {
                if (inQuotes) quoted(text[pos]) else unquoted(text[pos])
                pos++
            }
            if (inQuotes) throw ValidationException("CSV line $line: unterminated quoted field")
            if (field.isNotEmpty() || row.isNotEmpty()) endRow()
            return rows.filterNot { it.size == 1 && it[0].isBlank() }
        }

        private fun quoted(c: Char) {
            when {
                c == '"' && peek() == '"' -> {
                    field.append('"')
                    pos++
                }

                c == '"' -> {
                    inQuotes = false
                    if (peek() !in FIELD_END) throw ValidationException("CSV line $line: unexpected character after closing quote")
                }

                else -> {
                    if (c == '\n') line++
                    field.append(c)
                }
            }
        }

        private fun unquoted(c: Char) {
            when (c) {
                '"' -> {
                    if (field.isEmpty()) inQuotes = true else field.append(c)
                }

                ',' -> {
                    endField()
                }

                '\r', '\n' -> {
                    if (c == '\r' && peek() == '\n') pos++
                    endRow()
                    line++
                }

                else -> {
                    field.append(c)
                }
            }
        }

        private fun peek(): Char? = text.getOrNull(pos + 1)

        private fun endField() {
            row += field.toString()
            field.clear()
        }

        private fun endRow() {
            endField()
            rows += row
            row = mutableListOf()
        }

        private companion object {
            val FIELD_END = setOf(null, ',', '\n', '\r')
        }
    }
}
