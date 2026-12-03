package dev.ktledger.persistence.repository

import dev.ktledger.domain.fx.FxRate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.LocalDate
import java.util.Currency

@Repository
class FxRateRepository(
    private val jdbc: JdbcClient,
    private val jdbcTemplate: JdbcTemplate,
) {
    /** Inserts or replaces rates keyed by pair and effective date. */
    fun upsert(
        rates: List<FxRate>,
        at: Instant,
    ) {
        jdbcTemplate.batchUpdate(
            """
            INSERT INTO fx_rates (base, quote, effective_date, rate, created_at) VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (base, quote, effective_date) DO UPDATE SET rate = EXCLUDED.rate, created_at = EXCLUDED.created_at
            """.trimIndent(),
            rates.map { arrayOf<Any>(it.base.currencyCode, it.quote.currencyCode, it.effectiveDate, it.rate, at.toDb()) },
        )
    }

    /** Rates on or before [upTo] for pairs that involve at least one of [currencies]. */
    fun findInvolving(
        currencies: Collection<Currency>,
        upTo: LocalDate,
    ): List<FxRate> {
        if (currencies.isEmpty()) return emptyList()
        return jdbc
            .sql(
                """
                SELECT * FROM fx_rates
                WHERE effective_date <= :upTo AND (base IN (:codes) OR quote IN (:codes))
                """.trimIndent(),
            ).param("upTo", upTo)
            .param("codes", currencies.map { it.currencyCode })
            .query(MAPPER)
            .list()
    }

    fun findAll(
        base: Currency? = null,
        quote: Currency? = null,
    ): List<FxRate> =
        jdbc
            .sql(
                """
                SELECT * FROM fx_rates
                WHERE (CAST(:base AS CHAR(3)) IS NULL OR base = :base) AND (CAST(:quote AS CHAR(3)) IS NULL OR quote = :quote)
                ORDER BY base, quote, effective_date DESC
                """.trimIndent(),
            ).param("base", base?.currencyCode)
            .param("quote", quote?.currencyCode)
            .query(MAPPER)
            .list()

    private companion object {
        val MAPPER =
            RowMapper { rs, _ ->
                FxRate(
                    Currency.getInstance(rs.getString("base")),
                    Currency.getInstance(rs.getString("quote")),
                    rs.getBigDecimal("rate").stripTrailingZeros(),
                    rs.localDate("effective_date"),
                )
            }
    }
}
