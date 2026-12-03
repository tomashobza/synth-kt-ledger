package dev.ktledger.domain.journal

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.EntryId
import dev.ktledger.domain.Fixtures.DAY
import dev.ktledger.domain.Fixtures.EUR
import dev.ktledger.domain.Fixtures.NOW
import dev.ktledger.domain.Fixtures.USD
import dev.ktledger.domain.UnbalancedEntryException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.money.Money
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class JournalEntryTest {
    private val a = AccountId.random()
    private val b = AccountId.random()

    private fun line(
        account: AccountId,
        side: Side,
        amount: String,
        functional: String = amount,
    ) = JournalLine(account, side, Money.of(amount, "USD"), Money.of(functional, "USD"), BigDecimal.ONE)

    private fun entry(vararg lines: JournalLine) = JournalEntry(EntryId.random(), DAY, "Test", lines.toList(), USD, NOW)

    @Test
    fun `enforces balance and size invariants on construction`() {
        shouldThrow<UnbalancedEntryException> { entry(line(a, Side.DEBIT, "1"), line(b, Side.CREDIT, "2")) }
        shouldThrow<ValidationException> { entry(line(a, Side.DEBIT, "1")) }
        shouldThrow<ValidationException> {
            JournalEntry(
                EntryId.random(),
                DAY,
                "x",
                listOf(
                    JournalLine(a, Side.DEBIT, Money.of("1", "EUR"), Money.of("1", "EUR"), BigDecimal.ONE),
                    JournalLine(b, Side.CREDIT, Money.of("1", "EUR"), Money.of("1", "EUR"), BigDecimal.ONE),
                ),
                USD,
                NOW,
            )
        }
    }

    @Test
    fun `lines reject zero and negative amounts`() {
        shouldThrow<ValidationException> { line(a, Side.DEBIT, "0") }
        shouldThrow<ValidationException> { line(a, Side.DEBIT, "-1") }
        shouldThrow<ValidationException> { line(a, Side.DEBIT, "1", functional = "-1") }
        line(a, Side.DEBIT, "1", functional = "0").functionalAmount.isZero shouldBe true
    }

    @Test
    fun `signed amounts follow the side`() {
        line(a, Side.DEBIT, "5").signedFunctional shouldBe Money.of("5", "USD")
        line(a, Side.CREDIT, "5").signedAmount shouldBe Money.of("-5", "USD")
    }

    @Test
    fun `reversal swaps sides and keeps functional amounts`() {
        val original =
            JournalEntry(
                EntryId.random(),
                DAY,
                "FX sale",
                listOf(
                    JournalLine(a, Side.DEBIT, Money.of("100", "EUR"), Money.of("110", "USD"), BigDecimal("1.1")),
                    JournalLine(b, Side.CREDIT, Money.of("110", "USD"), Money.of("110", "USD"), BigDecimal.ONE),
                ),
                USD,
                NOW,
                reference = "R1",
            )
        val reversal = original.reversal(EntryId.random(), DAY.plusDays(1), NOW.plusSeconds(1))
        reversal.reversalOf shouldBe original.id
        reversal.lines.map { it.side } shouldBe listOf(Side.CREDIT, Side.DEBIT)
        reversal.lines[0].functionalAmount shouldBe Money.of("110", "USD")
        reversal.lines[0].amount.currency shouldBe EUR
        reversal.description shouldStartWith "Reversal of ${original.id}"
        reversal.reference shouldBe "R1"
    }

    @Test
    fun `reversals cannot be backdated or reversed again`() {
        val original = entry(line(a, Side.DEBIT, "1"), line(b, Side.CREDIT, "1"))
        shouldThrow<ValidationException> { original.reversal(EntryId.random(), DAY.minusDays(1), NOW) }
        val reversal = original.reversal(EntryId.random(), DAY, NOW)
        shouldThrow<ValidationException> { reversal.reversal(EntryId.random(), DAY, NOW) }
    }

    @Test
    fun `long descriptions are truncated on reversal`() {
        val original = entry(line(a, Side.DEBIT, "1"), line(b, Side.CREDIT, "1")).copy(description = "d".repeat(500))
        original.reversal(EntryId.random(), DAY, NOW).description.length shouldBe 500
    }
}
