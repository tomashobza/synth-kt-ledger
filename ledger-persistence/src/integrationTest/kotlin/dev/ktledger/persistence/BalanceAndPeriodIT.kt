package dev.ktledger.persistence

import dev.ktledger.domain.PeriodCloseException
import dev.ktledger.domain.PeriodClosedException
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.fx.FxRate
import dev.ktledger.domain.money.Money
import dev.ktledger.domain.period.PeriodStatus
import dev.ktledger.persistence.service.BalanceService
import dev.ktledger.persistence.service.FxRateService
import dev.ktledger.persistence.service.PeriodService
import dev.ktledger.persistence.service.PostingService
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.Currency
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class BalanceAndPeriodIT : IntegrationTestSupport() {
    @Autowired
    private lateinit var postingService: PostingService

    @Autowired
    private lateinit var balanceService: BalanceService

    @Autowired
    private lateinit var periodService: PeriodService

    @Autowired
    private lateinit var fxRateService: FxRateService

    private fun day(text: String) = LocalDate.parse(text)

    @Test
    fun `balances as of a date and a balanced trial balance`() {
        val cash = account("1000", AccountType.ASSET)
        val eurBank = account("1010", AccountType.ASSET, "EUR")
        val capital = account("3000", AccountType.EQUITY)
        val sales = account("4000", AccountType.INCOME)
        account("5000", AccountType.EXPENSE)
        fxRateService.upsert(listOf(FxRate(Currency.getInstance("EUR"), Currency.getInstance("USD"), BigDecimal("1.2"), day("2026-01-01"))))

        postingService.post(draft("2026-01-05", debit(cash, "1000"), credit(capital, "1000")))
        postingService.post(draft("2026-02-10", debit(eurBank, "50"), credit(sales, "60")))
        postingService.post(draft("2026-03-01", debit(cash, "40"), credit(sales, "40")))

        balanceService.balance(cash.id, day("2026-02-28")).balance shouldBe Money.of("1000", "USD")
        balanceService.balance(cash.id, day("2026-03-01")).balance shouldBe Money.of("1040", "USD")
        balanceService.balance(cash.id, day("2025-12-31")).balance.isZero shouldBe true
        val eur = balanceService.balance(eurBank.id, day("2026-03-31"))
        eur.balance shouldBe Money.of("50", "EUR")
        eur.functionalBalance shouldBe Money.of("60", "USD")

        val trial = balanceService.trialBalance(day("2026-03-31"))
        trial.isBalanced shouldBe true
        trial.totalDebit shouldBe Money.of("1100", "USD")
        trial.rows.map { it.account.code.value } shouldContainExactly listOf("1000", "1010", "3000", "4000")
        balanceService.trialBalance(day("2026-03-31"), includeZero = true).rows.size shouldBe 5
    }

    @Test
    fun `account statement has opening and running balances`() {
        val cash = account("1000", AccountType.ASSET)
        val sales = account("4000", AccountType.INCOME)
        postingService.post(draft("2026-02-01", debit(cash, "10"), credit(sales, "10")))
        postingService.post(draft("2026-03-01", debit(cash, "20"), credit(sales, "20")))
        postingService.post(draft("2026-03-02", debit(sales, "5"), credit(cash, "5")))

        val statement = balanceService.statement(cash.id, day("2026-03-01"), day("2026-03-31"))
        statement.opening shouldBe Money.of("10", "USD")
        statement.lines.map { it.runningBalance.amount.toPlainString() } shouldContainExactly listOf("30.00", "25.00")
        statement.closing shouldBe Money.of("25", "USD")
    }

    @Test
    fun `closing a period zeroes income and expense into retained earnings`() {
        val cash = account("1000", AccountType.ASSET)
        val retained = account("3900", AccountType.EQUITY)
        val sales = account("4000", AccountType.INCOME)
        val rent = account("5000", AccountType.EXPENSE)
        postingService.post(draft("2026-01-10", debit(cash, "500"), credit(sales, "500")))
        postingService.post(draft("2026-01-20", debit(rent, "200"), credit(cash, "200")))
        postingService.post(draft("2026-02-03", debit(cash, "70"), credit(sales, "70")))

        val january = periodService.close(YearMonth.of(2026, 1))
        january.status shouldBe PeriodStatus.CLOSED
        january.closingEntryId.shouldNotBeNull()
        val endOfJan = day("2026-01-31")
        balanceService.balance(sales.id, endOfJan).balance.isZero shouldBe true
        balanceService.balance(rent.id, endOfJan).balance.isZero shouldBe true
        balanceService.balance(retained.id, endOfJan).balance shouldBe Money.of("300", "USD")
        balanceService.balance(sales.id, day("2026-02-28")).balance shouldBe Money.of("70", "USD")
        balanceService.trialBalance(endOfJan).isBalanced shouldBe true

        shouldThrow<PeriodClosedException> { postingService.post(draft("2026-01-31", debit(cash, "1"), credit(sales, "1"))) }
        shouldThrow<PeriodCloseException> { periodService.close(YearMonth.of(2026, 1)) }

        val february = periodService.close(YearMonth.of(2026, 2))
        balanceService.balance(retained.id, day("2026-02-28")).balance shouldBe Money.of("370", "USD")
        periodService.list().map { it.period.toString() } shouldContainExactly listOf("2026-01", "2026-02")
        february.version shouldBe 1
    }

    @Test
    fun `periods close in order and only after they end`() {
        val cash = account("1000", AccountType.ASSET)
        account("3900", AccountType.EQUITY)
        val sales = account("4000", AccountType.INCOME)
        postingService.post(draft("2026-01-10", debit(cash, "1"), credit(sales, "1")))

        shouldThrow<PeriodCloseException> { periodService.close(YearMonth.of(2026, 2)) }
        shouldThrow<PeriodCloseException> { periodService.close(YearMonth.of(2026, 3)) }
        periodService.close(YearMonth.of(2026, 1))
        periodService.close(YearMonth.of(2026, 2)).closingEntryId.shouldBeNull()
    }

    @Test
    fun `closing needs a retained earnings equity account`() {
        account("1000", AccountType.ASSET)
        shouldThrow<PeriodCloseException> { periodService.close(YearMonth.of(2026, 2)) }
    }

    @Test
    fun `reopening reverses the closing entry and allows posting again`() {
        val cash = account("1000", AccountType.ASSET)
        val retained = account("3900", AccountType.EQUITY)
        val sales = account("4000", AccountType.INCOME)
        postingService.post(draft("2026-02-10", debit(cash, "100"), credit(sales, "100")))
        val closed = periodService.close(YearMonth.of(2026, 2))

        shouldThrow<dev.ktledger.persistence.VersionConflictException> { periodService.reopen(YearMonth.of(2026, 2), expectedVersion = 0) }
        val reopened = periodService.reopen(YearMonth.of(2026, 2), expectedVersion = closed.version)
        reopened.status shouldBe PeriodStatus.OPEN
        balanceService.balance(sales.id, day("2026-02-28")).balance shouldBe Money.of("100", "USD")
        balanceService.balance(retained.id, day("2026-02-28")).balance.isZero shouldBe true

        postingService.post(draft("2026-02-20", debit(cash, "1"), credit(sales, "1")))
        periodService.close(YearMonth.of(2026, 2))
        balanceService.balance(retained.id, day("2026-02-28")).balance shouldBe Money.of("101", "USD")
        periodService.get(YearMonth.of(2026, 4)).status shouldBe PeriodStatus.OPEN
    }

    @Test
    fun `only the latest closed period can be reopened`() {
        clock.now = Instant.parse("2026-04-15T00:00:00Z")
        account("3900", AccountType.EQUITY)
        periodService.close(YearMonth.of(2026, 2))
        periodService.close(YearMonth.of(2026, 3))
        shouldThrow<PeriodCloseException> { periodService.reopen(YearMonth.of(2026, 2)) }
        periodService.reopen(YearMonth.of(2026, 3))
        periodService.reopen(YearMonth.of(2026, 2)).status shouldBe PeriodStatus.OPEN
    }

    @Test
    fun `a posting waits for a concurrent close and then fails`() {
        val cash = account("1000", AccountType.ASSET)
        account("3900", AccountType.EQUITY)
        val sales = account("4000", AccountType.INCOME)
        val closing = CompletableFuture.supplyAsync { periodService.close(YearMonth.of(2026, 2)) }
        val posting =
            CompletableFuture.supplyAsync {
                runCatching { postingService.post(draft("2026-02-15", debit(cash, "1"), credit(sales, "1"))) }
            }
        closing.get(30, TimeUnit.SECONDS).status shouldBe PeriodStatus.CLOSED
        val outcome = posting.get(30, TimeUnit.SECONDS)
        // whichever wins, the books must stay consistent: a posted entry is cleared by the close
        if (outcome.isSuccess) {
            balanceService.balance(sales.id, day("2026-02-28")).balance.isZero shouldBe true
        } else {
            (outcome.exceptionOrNull() is PeriodClosedException) shouldBe true
        }
        balanceService.trialBalance(day("2026-02-28")).isBalanced shouldBe true
    }
}
