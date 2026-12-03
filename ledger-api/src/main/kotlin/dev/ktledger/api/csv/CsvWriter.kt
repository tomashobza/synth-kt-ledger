package dev.ktledger.api.csv

import java.io.Writer

/**
 * Minimal RFC 4180 writer. Text cells that start with a spreadsheet formula trigger are prefixed with
 * an apostrophe so exported descriptions cannot execute as formulas (CSV injection).
 */
class CsvWriter(
    private val out: Writer,
) {
    fun row(vararg cells: Any?) = row(cells.toList())

    fun row(cells: List<Any?>) {
        out.write(cells.joinToString(",") { cell(it) })
        out.write("\r\n")
    }

    fun flush() = out.flush()

    private fun cell(value: Any?): String {
        val text =
            when (value) {
                null -> ""
                is java.math.BigDecimal -> return value.toPlainString()
                is Number -> return value.toString()
                else -> neutralise(value.toString())
            }
        return if (text.any { it in NEEDS_QUOTING }) "\"${text.replace("\"", "\"\"")}\"" else text
    }

    private fun neutralise(text: String): String = if (text.isNotEmpty() && text[0] in FORMULA_TRIGGERS) "'$text" else text

    private companion object {
        val FORMULA_TRIGGERS = setOf('=', '+', '-', '@', '\t', '\r')
        val NEEDS_QUOTING = setOf(',', '"', '\n', '\r')
    }
}
