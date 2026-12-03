package dev.ktledger.domain.journal

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.AccountNotFoundException
import dev.ktledger.domain.AccountNotPostableException
import dev.ktledger.domain.CurrencyMismatchException
import dev.ktledger.domain.EntryId
import dev.ktledger.domain.Fixtures
import dev.ktledger.domain.Fixtures.DAY
import dev.ktledger.domain.Fixtures.EUR
import dev.ktledger.domain.Fixtures.JPY
import dev.ktledger.domain.Fixtures.NOW
import dev.ktledger.domain.Fixtures.USD
import dev.ktledger.domain.Fixtures.rate
import dev.ktledger.domain.FxRateNotFoundException
import dev.ktledger.domain.UnbalancedEntryException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.money.Money
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.YearMonth

class JournalEntryFactoryTest {
    private val cash = Fixtures.account("1000", AccountType.ASSET)
    private val eurBank = Fixtures.account("1010", AccountType.ASSET, EUR)
    private val jpyBank = Fixtures.account("1020", AccountType.ASSET, JPY)
    private val revenue = Fixtures.account("4000", AccountType.INCOME)
    private val eurRevenue = Fixtures.account("4010", AccountType.INCOME, EUR)
    private val accounts = listOf(cash, eurBank, jpyBank, revenue, eurRevenue).associateBy { it.id }
    private val rates = Fixtures.book(rate(EUR, USD, "1.10"), rate(USD, JPY, "150"))
    private val factory = JournalEntryFactory(USD)

    private fun line(
        account: Account,
        side: Side,
        amount: String,
        memo: String? = null,
    ) = LineDraft(account.id, side, BigDecimal(amount), memo = memo)

    private fun draft(vararg lines: LineDraft) = JournalEntryDraft(DAY, "Sale", lines.toList(), reference = "INV-1")

    private fun create(
        draft: JournalEntryDraft,
        lookup: (AccountId) -> Account? = accounts::get,
    ) = factory.create(EntryId.random(), draft, lookup, rates, NOW)

    @Test
    fun `creates a balanced single currency entry`() {
        val entry = create(draft(line(cash, Side.DEBIT, "100.00"), line(revenue, Side.CREDIT, "100", memo = "  ")))
        entry.lines shouldHaveSize 2
        entry.totalDebits() shouldBe Money.of("100", "USD")
        entry.totalCredits() shouldBe Money.of("100", "USD")
        entry.lines.all { it.fxRate == BigDecimal.ONE } shouldBe true
        entry.lines[1].memo shouldBe null
        entry.period shouldBe YearMonth.of(2026, 3)
        entry.reference shouldBe "INV-1"
        entry.touches(cash.id) shouldBe true
        entry.touches(eurBank.id) shouldBe false
    }

    @Test
    fun `rejects an unbalanced single currency entry`() {
        val error =
            shouldThrow<UnbalancedEntryException> { create(draft(line(cash, Side.DEBIT, "100"), line(revenue, Side.CREDIT, "99.99"))) }
        error.debits shouldBe "100.00 USD"
        error.credits shouldBe "99.99 USD"
    }

    @Test
    fun `foreign single currency entries must balance natively and convert both sides`() {
        val entry = create(draft(line(eurBank, Side.DEBIT, "10.01"), line(eurRevenue, Side.CREDIT, "10.01")))
        entry.lines.map { it.functionalAmount } shouldBe listOf(Money.of("11.01", "USD"), Money.of("11.01", "USD"))
        entry.lines.first().fxRate shouldBe BigDecimal("1.10")
    }

    @Test
    fun `balances multi currency entries in the functional currency`() {
        val entry = create(draft(line(eurBank, Side.DEBIT, "100"), line(revenue, Side.CREDIT, "110")))
        entry.totalDebits() shouldBe Money.of("110", "USD")
    }

    @Test
    fun `absorbs a sub cent conversion residual into the largest line on the heavy side`() {
        // 1 JPY = 0.006667 USD: three lines of 1 JPY round to 0.01 each, 0.03 total vs 0.02 credited
        val entry =
            create(
                draft(
                    line(jpyBank, Side.DEBIT, "1"),
                    line(jpyBank, Side.DEBIT, "1"),
                    line(jpyBank, Side.DEBIT, "1"),
                    line(revenue, Side.CREDIT, "0.02"),
                ),
            )
        entry.totalDebits() shouldBe Money.of("0.02", "USD")
        entry.lines[0].functionalAmount shouldBe Money.of("0.00", "USD")
        entry.lines[0].amount shouldBe Money.of("1", "JPY")
        entry.lines[1].functionalAmount shouldBe Money.of("0.01", "USD")
    }

    @Test
    fun `refuses residuals larger than one minor unit per line`() {
        shouldThrow<UnbalancedEntryException> { create(draft(line(eurBank, Side.DEBIT, "100"), line(revenue, Side.CREDIT, "109.90"))) }
    }

    @Test
    fun `collects header violations`() {
        val bad =
            JournalEntryDraft(
                DAY,
                " ",
                listOf(line(cash, Side.DEBIT, "0"), line(revenue, Side.CREDIT, "-1", memo = "m".repeat(201))),
                reference = "r".repeat(101),
            )
        val error = shouldThrow<ValidationException> { create(bad) }
        error.violations shouldContain "description must not be blank"
        error.violations shouldContain "lines[0].amount must be positive"
        error.violations shouldContain "lines[1].amount must be positive"
        error.violations shouldContain "lines[1].memo must be at most 200 characters"
        error.violations shouldContain "reference must be at most 100 characters"
    }

    @Test
    fun `needs at least two lines on both sides and at most the line limit`() {
        shouldThrow<ValidationException> { create(draft(line(cash, Side.DEBIT, "1"))) }
        shouldThrow<ValidationException> { create(draft(line(cash, Side.DEBIT, "1"), line(revenue, Side.DEBIT, "1"))) }
            .message shouldContain "one debit and one credit"
        val many = List(501) { line(cash, if (it % 2 == 0) Side.DEBIT else Side.CREDIT, "1") }
        shouldThrow<ValidationException> { create(JournalEntryDraft(DAY, "Bulk", many)) }.message shouldContain "at most 500"
    }

    @Test
    fun `rejects unknown, closed or mismatched accounts`() {
        val unknown = LineDraft(AccountId.random(), Side.CREDIT, BigDecimal.ONE)
        shouldThrow<AccountNotFoundException> { create(draft(line(cash, Side.DEBIT, "1"), unknown)) }

        val closed = revenue.close(true, NOW)
        shouldThrow<AccountNotPostableException> {
            create(draft(line(cash, Side.DEBIT, "1"), line(closed, Side.CREDIT, "1"))) { if (it == closed.id) closed else accounts[it] }
        }

        val wrongCurrency = line(revenue, Side.CREDIT, "1").copy(currency = EUR)
        shouldThrow<CurrencyMismatchException> { create(draft(line(cash, Side.DEBIT, "1"), wrongCurrency)) }
    }

    @Test
    fun `rejects amounts finer than the account currency allows`() {
        shouldThrow<ValidationException> { create(draft(line(jpyBank, Side.DEBIT, "1.5"), line(revenue, Side.CREDIT, "0.01"))) }
            .message shouldContain "lines[0]"
    }

    @Test
    fun `fails when no FX rate is available`() {
        val gbp = Fixtures.account("1030", AccountType.ASSET, Fixtures.GBP)
        shouldThrow<FxRateNotFoundException> {
            create(draft(line(gbp, Side.DEBIT, "1"), line(revenue, Side.CREDIT, "1.25"))) { if (it == gbp.id) gbp else accounts[it] }
        }
    }
}
