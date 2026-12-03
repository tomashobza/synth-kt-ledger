package dev.ktledger.domain.journal

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.EntryId
import dev.ktledger.domain.UnbalancedEntryException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.money.Money
import dev.ktledger.domain.money.sum
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.Currency

/**
 * One leg of a journal entry. [amount] is in the account's currency, [functionalAmount] is the same
 * value in the ledger's functional currency at [fxRate]. Both are non-negative and [side] gives the sign;
 * only period-closing entries may carry a zero on one of them, to clear FX residue left on an account.
 */
data class JournalLine(
    val accountId: AccountId,
    val side: Side,
    val amount: Money,
    val functionalAmount: Money,
    val fxRate: BigDecimal,
    val memo: String? = null,
) {
    init {
        if (amount.isNegative || functionalAmount.isNegative) {
            throw ValidationException("Line amounts must not be negative, got $amount / $functionalAmount")
        }
        if (amount.isZero && functionalAmount.isZero) throw ValidationException("Line amount must not be zero")
    }

    /** Amount signed so that debits are positive; handy for summing balances. */
    val signedFunctional: Money get() = if (side == Side.DEBIT) functionalAmount else -functionalAmount
    val signedAmount: Money get() = if (side == Side.DEBIT) amount else -amount
}

/** A posted, balanced, immutable journal entry. */
data class JournalEntry(
    val id: EntryId,
    val entryDate: LocalDate,
    val description: String,
    val lines: List<JournalLine>,
    val functionalCurrency: Currency,
    val postedAt: Instant,
    val reference: String? = null,
    val reversalOf: EntryId? = null,
) {
    init {
        if (lines.size < 2) throw ValidationException("A journal entry needs at least two lines")
        if (lines.any { it.functionalAmount.currency != functionalCurrency }) {
            throw ValidationException("All functional amounts must be in ${functionalCurrency.currencyCode}")
        }
        val debits = totalDebits()
        val credits = totalCredits()
        if (debits != credits) throw UnbalancedEntryException(debits.toString(), credits.toString())
    }

    val period: YearMonth get() = YearMonth.from(entryDate)

    fun totalDebits(): Money = lines.filter { it.side == Side.DEBIT }.map { it.functionalAmount }.sum(functionalCurrency)

    fun totalCredits(): Money = lines.filter { it.side == Side.CREDIT }.map { it.functionalAmount }.sum(functionalCurrency)

    fun touches(accountId: AccountId): Boolean = lines.any { it.accountId == accountId }

    /**
     * Mirror entry that cancels this one. It reuses the original functional amounts rather than
     * re-converting, so the reversal nets to exactly zero even if FX rates have moved since.
     */
    fun reversal(
        id: EntryId,
        entryDate: LocalDate,
        postedAt: Instant,
        description: String = "Reversal of ${this.id}: ${this.description}",
    ): JournalEntry {
        if (reversalOf != null) throw ValidationException("Entry ${this.id} is itself a reversal and cannot be reversed again")
        if (entryDate.isBefore(this.entryDate)) throw ValidationException("Reversal cannot be dated before the original entry")
        return copy(
            id = id,
            entryDate = entryDate,
            description = description.take(JournalEntryDraft.MAX_DESCRIPTION_LENGTH),
            lines = lines.map { it.copy(side = it.side.opposite()) },
            postedAt = postedAt,
            reference = reference,
            reversalOf = this.id,
        )
    }
}
