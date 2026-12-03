package dev.ktledger.domain.period

import dev.ktledger.domain.EntryId
import dev.ktledger.domain.PeriodCloseException
import dev.ktledger.domain.PeriodClosedException
import dev.ktledger.domain.ValidationException
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException

enum class PeriodStatus { OPEN, CLOSED }

/** A calendar month of the books. Months never seen before are implicitly open. */
data class AccountingPeriod(
    val period: YearMonth,
    val status: PeriodStatus = PeriodStatus.OPEN,
    val closedAt: Instant? = null,
    val closingEntryId: EntryId? = null,
    val version: Long = 0,
) {
    val isClosed: Boolean get() = status == PeriodStatus.CLOSED
    val firstDay: LocalDate get() = period.atDay(1)
    val lastDay: LocalDate get() = period.atEndOfMonth()

    fun close(
        at: Instant,
        closingEntryId: EntryId?,
    ): AccountingPeriod = copy(status = PeriodStatus.CLOSED, closedAt = at, closingEntryId = closingEntryId)

    fun reopen(): AccountingPeriod = copy(status = PeriodStatus.OPEN, closedAt = null, closingEntryId = null)

    companion object {
        fun open(period: YearMonth): AccountingPeriod = AccountingPeriod(period)

        fun parse(text: String): YearMonth =
            try {
                YearMonth.parse(text)
            } catch (_: DateTimeParseException) {
                throw ValidationException("Period '$text' must be formatted as YYYY-MM")
            }
    }
}

/**
 * Period close rules:
 * - nothing may be posted into a closed period, nor into any earlier month once a later one is closed;
 * - a period can only be closed after it has ended, and only once the previous period with any
 *   activity in the ledger is closed, so closes happen strictly in order;
 * - only the most recently closed period can be reopened, which keeps closed periods contiguous.
 */
object PeriodRules {
    fun ensurePostable(
        period: AccountingPeriod,
        latestClosed: YearMonth? = null,
    ) {
        if (period.isClosed) throw PeriodClosedException(period.period.toString())
        if (latestClosed != null && !period.period.isAfter(latestClosed)) throw PeriodClosedException(period.period.toString())
    }

    fun validateClose(
        target: AccountingPeriod,
        previous: AccountingPeriod?,
        firstActivity: YearMonth?,
        today: LocalDate,
    ) {
        if (target.isClosed) throw PeriodCloseException("Period ${target.period} is already closed")
        if (!target.lastDay.isBefore(today)) throw PeriodCloseException("Period ${target.period} has not ended yet")
        val previousMonth = target.period.minusMonths(1)
        val previousNeedsClose = firstActivity != null && !previousMonth.isBefore(firstActivity)
        if (previousNeedsClose && previous?.isClosed != true) {
            throw PeriodCloseException("Period $previousMonth must be closed before ${target.period}")
        }
    }

    fun validateReopen(
        target: AccountingPeriod,
        next: AccountingPeriod?,
    ) {
        if (!target.isClosed) throw PeriodCloseException("Period ${target.period} is not closed")
        if (next?.isClosed == true) {
            throw PeriodCloseException("Period ${next.period} is closed; reopen it before ${target.period}")
        }
    }
}
