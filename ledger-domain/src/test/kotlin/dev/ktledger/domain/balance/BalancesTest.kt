package dev.ktledger.domain.balance

import dev.ktledger.domain.EntryId
import dev.ktledger.domain.Fixtures
import dev.ktledger.domain.Fixtures.DAY
import dev.ktledger.domain.Fixtures.EUR
import dev.ktledger.domain.Fixtures.NOW
import dev.ktledger.domain.Fixtures.USD
import dev.ktledger.domain.Fixtures.rate
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.journal.JournalEntry
import dev.ktledger.domain.journal.JournalEntryDraft
import dev.ktledger.domain.journal.JournalEntryFactory
import dev.ktledger.domain.journal.LineDraft
import dev.ktledger.domain.money.Money
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class BalancesTest {
    private val cash = Fixtures.account("1000", AccountType.ASSET)
    private val eurBank = Fixtures.account("1010", AccountType.ASSET, EUR)
    private val loan = Fixtures.account("2000", AccountType.LIABILITY)
    private val capital = Fixtures.account("3000", AccountType.EQUITY)
    private val sales = Fixtures.account("4000", AccountType.INCOME)
    private val rent = Fixtures.account("5000", AccountType.EXPENSE)
    private val unused = Fixtures.account("5100", AccountType.EXPENSE)
    private val all = listOf(cash, eurBank, loan, capital, sales, rent, unused)
    private val factory = JournalEntryFactory(USD)
    private val rates = Fixtures.book(rate(EUR, USD, "1.10", LocalDate.parse("2026-01-01")))

    private fun post(
        date: LocalDate,
        vararg legs: Triple<Account, Side, String>,
    ): JournalEntry =
        factory.create(
            EntryId.random(),
            JournalEntryDraft(date, "Entry on $date", legs.map { (a, s, amt) -> LineDraft(a.id, s, BigDecimal(amt)) }),
            all.associateBy { it.id }::get,
            rates,
            NOW,
        )

    private val entries =
        listOf(
            post(DAY.minusDays(10), Triple(cash, Side.DEBIT, "1000"), Triple(capital, Side.CREDIT, "1000")),
            post(DAY.minusDays(5), Triple(cash, Side.DEBIT, "500"), Triple(loan, Side.CREDIT, "500")),
            post(DAY.minusDays(3), Triple(cash, Side.DEBIT, "300"), Triple(sales, Side.CREDIT, "300")),
            post(DAY.minusDays(1), Triple(rent, Side.DEBIT, "200"), Triple(cash, Side.CREDIT, "200")),
            post(DAY, Triple(eurBank, Side.DEBIT, "100"), Triple(sales, Side.CREDIT, "110")),
            post(DAY.plusDays(1), Triple(cash, Side.DEBIT, "999"), Triple(sales, Side.CREDIT, "999")),
        )

    private fun balance(
        account: Account,
        asOf: LocalDate = DAY,
    ) = BalanceCalculator.balance(account, entries, asOf, USD)

    @Test
    fun `balances are positive on the normal side`() {
        balance(cash).balance shouldBe Money.of("1600", "USD")
        balance(loan).balance shouldBe Money.of("500", "USD")
        balance(capital).balance shouldBe Money.of("1000", "USD")
        balance(sales).balance shouldBe Money.of("410", "USD")
        balance(rent).balance shouldBe Money.of("200", "USD")
    }

    @Test
    fun `respects the as of date`() {
        balance(cash, DAY.minusDays(6)).balance shouldBe Money.of("1000", "USD")
        balance(cash, DAY.minusDays(11)).balance.isZero shouldBe true
        balance(cash, DAY.plusDays(1)).balance shouldBe Money.of("2599", "USD")
    }

    @Test
    fun `foreign accounts report native and functional balances`() {
        val eur = balance(eurBank)
        eur.balance shouldBe Money.of("100", "EUR")
        eur.functionalBalance shouldBe Money.of("110", "USD")
        eur.netFunctionalDebit shouldBe Money.of("110", "USD")
    }

    @Test
    fun `a credit balance on a debit normal account is negative`() {
        val overdrawn = post(DAY, Triple(rent, Side.DEBIT, "5000"), Triple(cash, Side.CREDIT, "5000"))
        BalanceCalculator.balance(cash, entries + overdrawn, DAY, USD).balance shouldBe Money.of("-3400", "USD")
    }

    @Test
    fun `trial balance balances and skips zero rows by default`() {
        val trial = TrialBalance.from(DAY, USD, all.map { balance(it) })
        trial.isBalanced shouldBe true
        trial.totalDebit shouldBe Money.of("1910", "USD")
        trial.rows.map { it.account.code.value } shouldBe listOf("1000", "1010", "2000", "3000", "4000", "5000")
        trial.rows.first { it.account == loan }.credit shouldBe Money.of("500", "USD")
        trial.rows
            .first { it.account == loan }
            .debit.isZero shouldBe true
        trial.rows.first { it.account == eurBank }.nativeBalance shouldBe Money.of("100", "EUR")

        TrialBalance.from(DAY, USD, all.map { balance(it) }, includeZero = true).rows shouldHaveSize 7
    }

    @Test
    fun `statement carries opening, running and closing balances`() {
        val statement = AccountStatement.build(cash, DAY.minusDays(5), DAY, Money.of("1000", "USD"), entries)
        statement.lines.map { it.runningBalance.amount.toPlainString() } shouldBe listOf("1500.00", "1800.00", "1600.00")
        statement.lines.last().side shouldBe Side.CREDIT
        statement.closing shouldBe Money.of("1600", "USD")
    }

    @Test
    fun `empty statement closes at the opening balance and rejects inverted ranges`() {
        val opening = Money.of("7", "USD")
        AccountStatement.build(unused, DAY, DAY, opening, entries).closing shouldBe opening
        shouldThrow<ValidationException> { AccountStatement.build(cash, DAY, DAY.minusDays(1), opening, entries) }
    }

    @Test
    fun `line totals add up`() {
        val one = LineTotals(Money.of("1", "EUR"), Money.of("2", "EUR"), Money.of("3", "USD"), Money.of("4", "USD"))
        (one + one).functionalCredit shouldBe Money.of("8", "USD")
        LineTotals.zero(EUR, USD).debit shouldBe Money.zero(EUR)
    }
}
