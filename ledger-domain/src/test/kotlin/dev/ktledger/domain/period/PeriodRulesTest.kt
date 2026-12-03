package dev.ktledger.domain.period

import dev.ktledger.domain.EntryId
import dev.ktledger.domain.Fixtures.NOW
import dev.ktledger.domain.PeriodCloseException
import dev.ktledger.domain.PeriodClosedException
import dev.ktledger.domain.ValidationException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.YearMonth

class PeriodRulesTest {
    private val jan = AccountingPeriod.open(YearMonth.of(2026, 1))
    private val feb = AccountingPeriod.open(YearMonth.of(2026, 2))
    private val today = LocalDate.parse("2026-03-10")

    @Test
    fun `periods expose their bounds and parse ISO months`() {
        feb.firstDay shouldBe LocalDate.parse("2026-02-01")
        feb.lastDay shouldBe LocalDate.parse("2026-02-28")
        AccountingPeriod.parse("2024-02") shouldBe YearMonth.of(2024, 2)
        shouldThrow<ValidationException> { AccountingPeriod.parse("2024-13") }
        shouldThrow<ValidationException> { AccountingPeriod.parse("Feb 2024") }
    }

    @Test
    fun `closing and reopening toggles state`() {
        val id = EntryId.random()
        val closed = jan.close(NOW, id)
        closed.isClosed shouldBe true
        closed.closingEntryId shouldBe id
        closed.reopen() shouldBe jan
    }

    @Test
    fun `closed periods reject postings`() {
        PeriodRules.ensurePostable(jan)
        shouldThrow<PeriodClosedException> { PeriodRules.ensurePostable(jan.close(NOW, null)) }.period shouldBe "2026-01"
        shouldThrow<PeriodClosedException> { PeriodRules.ensurePostable(jan, latestClosed = feb.period) }
        shouldThrow<PeriodClosedException> { PeriodRules.ensurePostable(feb, latestClosed = feb.period) }
        PeriodRules.ensurePostable(feb, latestClosed = jan.period)
    }

    @Test
    fun `the first period with activity can be closed once it has ended`() {
        PeriodRules.validateClose(jan, previous = null, firstActivity = YearMonth.of(2026, 1), today = today)
        PeriodRules.validateClose(jan, previous = null, firstActivity = null, today = today)
    }

    @Test
    fun `cannot close a running or future period`() {
        val march = AccountingPeriod.open(YearMonth.of(2026, 3))
        shouldThrow<PeriodCloseException> { PeriodRules.validateClose(march, feb.close(NOW, null), null, today) }
            .message shouldContain "has not ended"
        val endOfFeb = LocalDate.parse("2026-02-28")
        shouldThrow<PeriodCloseException> { PeriodRules.validateClose(feb, jan.close(NOW, null), null, endOfFeb) }
    }

    @Test
    fun `periods close strictly in order`() {
        shouldThrow<PeriodCloseException> { PeriodRules.validateClose(feb, jan, YearMonth.of(2026, 1), today) }
            .message shouldContain "2026-01 must be closed"
        shouldThrow<PeriodCloseException> { PeriodRules.validateClose(feb, null, YearMonth.of(2025, 11), today) }
        PeriodRules.validateClose(feb, jan.close(NOW, null), YearMonth.of(2026, 1), today)
        PeriodRules.validateClose(feb, null, YearMonth.of(2026, 2), today)
    }

    @Test
    fun `cannot close twice`() {
        shouldThrow<PeriodCloseException> { PeriodRules.validateClose(jan.close(NOW, null), null, null, today) }
    }

    @Test
    fun `only the latest closed period can be reopened`() {
        shouldThrow<PeriodCloseException> { PeriodRules.validateReopen(jan, null) }
        shouldThrow<PeriodCloseException> { PeriodRules.validateReopen(jan.close(NOW, null), feb.close(NOW, null)) }
        PeriodRules.validateReopen(jan.close(NOW, null), feb)
        PeriodRules.validateReopen(feb.close(NOW, null), null)
    }
}
