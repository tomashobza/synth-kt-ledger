package dev.ktledger.persistence.repository

import dev.ktledger.domain.EntryId
import dev.ktledger.domain.period.AccountingPeriod
import dev.ktledger.domain.period.PeriodStatus
import dev.ktledger.persistence.VersionConflictException
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.YearMonth

/**
 * Periods are materialised lazily. Posting takes a shared row lock and closing an exclusive one, so
 * an entry can never land in a period that is being closed concurrently.
 */
@Repository
class PeriodRepository(
    private val jdbc: JdbcClient,
) {
    fun lockForPosting(period: YearMonth): AccountingPeriod {
        advisoryLock("pg_advisory_xact_lock_shared")
        return lock(period, "FOR SHARE")
    }

    fun lockForClose(period: YearMonth): AccountingPeriod {
        advisoryLock("pg_advisory_xact_lock")
        return lock(period, "FOR UPDATE")
    }

    fun find(period: YearMonth): AccountingPeriod? =
        jdbc
            .sql("SELECT * FROM accounting_periods WHERE period = :period")
            .param("period", period.toString())
            .query(MAPPER)
            .optional()
            .orElse(null)

    fun findAll(): List<AccountingPeriod> = jdbc.sql("SELECT * FROM accounting_periods ORDER BY period").query(MAPPER).list()

    fun latestClosed(): AccountingPeriod? =
        jdbc
            .sql("SELECT * FROM accounting_periods WHERE status = 'CLOSED' ORDER BY period DESC LIMIT 1")
            .query(MAPPER)
            .optional()
            .orElse(null)

    fun update(period: AccountingPeriod): AccountingPeriod {
        val updated =
            jdbc
                .sql(
                    """
                    UPDATE accounting_periods
                    SET status = :status, closed_at = :closedAt, closing_entry_id = :closingEntryId, version = version + 1
                    WHERE period = :period AND version = :version
                    """.trimIndent(),
                ).param("period", period.period.toString())
                .param("status", period.status.name)
                .param("closedAt", period.closedAt?.toDb())
                .param("closingEntryId", period.closingEntryId?.value)
                .param("version", period.version)
                .update()
        if (updated == 0) throw VersionConflictException("Period ${period.period}", period.version, find(period.period)?.version)
        return period.copy(version = period.version + 1)
    }

    // note: a ledger-wide lock, shared by postings and exclusive for close/reopen, so a posting into an
    // earlier, never-materialised month cannot slip past a close that is deciding which months have activity
    private fun advisoryLock(function: String) {
        jdbc
            .sql("SELECT $function(:key)")
            .param("key", PERIOD_CLOSE_LOCK_KEY)
            .query { _, _ -> Unit }
            .single()
    }

    private fun lock(
        period: YearMonth,
        mode: String,
    ): AccountingPeriod {
        jdbc
            .sql("INSERT INTO accounting_periods (period, status, version) VALUES (:period, 'OPEN', 0) ON CONFLICT DO NOTHING")
            .param("period", period.toString())
            .update()
        return jdbc
            .sql("SELECT * FROM accounting_periods WHERE period = :period $mode")
            .param("period", period.toString())
            .query(MAPPER)
            .single()
    }

    private companion object {
        const val PERIOD_CLOSE_LOCK_KEY = 0x6b746c6564676572L
        val MAPPER =
            RowMapper { rs, _ ->
                AccountingPeriod(
                    period = YearMonth.parse(rs.getString("period")),
                    status = PeriodStatus.valueOf(rs.getString("status")),
                    closedAt = rs.instantOrNull("closed_at"),
                    closingEntryId = rs.uuidOrNull("closing_entry_id")?.let(::EntryId),
                    version = rs.getLong("version"),
                )
            }
    }
}
