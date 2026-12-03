package dev.ktledger.domain.period

import dev.ktledger.domain.EntryId
import dev.ktledger.domain.Fixtures
import dev.ktledger.domain.Fixtures.EUR
import dev.ktledger.domain.Fixtures.NOW
import dev.ktledger.domain.Fixtures.USD
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.balance.AccountBalance
import dev.ktledger.domain.balance.BalanceCalculator
import dev.ktledger.domain.balance.LineTotals
import dev.ktledger.domain.money.Money
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.YearMonth

class ClosingEntryGeneratorTest {
    private val period = AccountingPeriod.open(YearMonth.of(2026, 2))
    private val retained = Fixtures.account("3900", AccountType.EQUITY)
    private val sales = Fixtures.account("4000", AccountType.INCOME)
    private val eurSales = Fixtures.account("4010", AccountType.INCOME, EUR)
    private val rent = Fixtures.account("5000", AccountType.EXPENSE)
    private val cash = Fixtures.account("1000", AccountType.ASSET)
    private val generator = ClosingEntryGenerator(USD)

    private fun balance(
        account: Account,
        debit: String,
        credit: String,
        fDebit: String = debit,
        fCredit: String = credit,
    ): AccountBalance {
        val c = account.currency.currencyCode
        return AccountBalance(
            account,
            period.lastDay,
            LineTotals(Money.of(debit, c), Money.of(credit, c), Money.of(fDebit, "USD"), Money.of(fCredit, "USD")),
        )
    }

    @Test
    fun `moves profit into retained earnings and zeroes temporary accounts`() {
        val balances = listOf(balance(sales, "0", "1000"), balance(rent, "400", "0"), balance(cash, "600", "0"))
        val entry = generator.generate(EntryId.random(), period, balances, retained, NOW).shouldNotBeNull()

        entry.entryDate shouldBe LocalDate.parse("2026-02-28")
        entry.reference shouldBe "CLOSE-2026-02"
        entry.lines shouldHaveSize 3
        entry.lines.single { it.accountId == sales.id }.side shouldBe Side.DEBIT
        entry.lines.single { it.accountId == rent.id }.side shouldBe Side.CREDIT
        val re = entry.lines.single { it.accountId == retained.id }
        re.side shouldBe Side.CREDIT
        re.amount shouldBe Money.of("600", "USD")

        val after = BalanceCalculator.balance(sales, listOf(entry), period.lastDay, USD)
        after.totals.debit shouldBe Money.of("1000", "USD")
    }

    @Test
    fun `a loss debits retained earnings`() {
        val entry =
            generator.generate(
                EntryId.random(),
                period,
                listOf(balance(sales, "0", "100"), balance(rent, "250", "0")),
                retained,
                NOW,
            )
        entry
            .shouldNotBeNull()
            .lines
            .single { it.accountId == retained.id }
            .side shouldBe Side.DEBIT
    }

    @Test
    fun `foreign income is cleared at historic functional value`() {
        val entry =
            generator
                .generate(EntryId.random(), period, listOf(balance(eurSales, "0", "100", "0", "108.37")), retained, NOW)
                .shouldNotBeNull()
        val line = entry.lines.single { it.accountId == eurSales.id }
        line.amount shouldBe Money.of("100", "EUR")
        line.functionalAmount shouldBe Money.of("108.37", "USD")
        line.fxRate.compareTo("1.0837".toBigDecimal()) shouldBe 0
    }

    @Test
    fun `clears FX residue whose native and functional signs disagree`() {
        val entry =
            generator
                .generate(EntryId.random(), period, listOf(balance(eurSales, "10", "0", "0", "0.05")), retained, NOW)
                .shouldNotBeNull()
        val lines = entry.lines.filter { it.accountId == eurSales.id }
        lines shouldHaveSize 2
        lines[0].side shouldBe Side.CREDIT
        lines[0].amount shouldBe Money.of("10", "EUR")
        lines[1].side shouldBe Side.DEBIT
        lines[1].functionalAmount shouldBe Money.of("0.05", "USD")
    }

    @Test
    fun `nothing to close yields no entry`() {
        generator
            .generate(
                EntryId.random(),
                period,
                listOf(balance(sales, "5", "5"), balance(cash, "9", "0")),
                retained,
                NOW,
            ).shouldBeNull()
        generator.generate(EntryId.random(), period, emptyList(), retained, NOW).shouldBeNull()
    }

    @Test
    fun `balanced temporary accounts close without a retained earnings line`() {
        val entry = generator.generate(EntryId.random(), period, listOf(balance(sales, "0", "50"), balance(rent, "50", "0")), retained, NOW)
        entry.shouldNotBeNull().lines.none { it.accountId == retained.id } shouldBe true
    }

    @Test
    fun `retained earnings must be a permanent functional currency account`() {
        shouldThrow<ValidationException> { generator.generate(EntryId.random(), period, emptyList(), sales, NOW) }
        val eurEquity = Fixtures.account("3910", AccountType.EQUITY, EUR)
        shouldThrow<ValidationException> { generator.generate(EntryId.random(), period, emptyList(), eurEquity, NOW) }
    }
}
