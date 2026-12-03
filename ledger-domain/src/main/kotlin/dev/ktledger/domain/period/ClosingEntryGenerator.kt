package dev.ktledger.domain.period

import dev.ktledger.domain.EntryId
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.balance.AccountBalance
import dev.ktledger.domain.journal.JournalEntry
import dev.ktledger.domain.journal.JournalLine
import dev.ktledger.domain.money.Money
import dev.ktledger.domain.money.sum
import java.math.BigDecimal
import java.time.Instant
import java.util.Currency

/**
 * Builds the entry that zeroes income and expense accounts into retained earnings at period end.
 *
 * Lines carry the accounts' historic functional balances instead of re-converting at closing rates,
 * so temporary accounts end at exactly zero in both their own and the functional currency.
 */
class ClosingEntryGenerator(
    private val functionalCurrency: Currency,
) {
    fun generate(
        id: EntryId,
        period: AccountingPeriod,
        balances: List<AccountBalance>,
        retainedEarnings: Account,
        postedAt: Instant,
    ): JournalEntry? {
        if (retainedEarnings.type.temporary) throw ValidationException("Retained earnings account must not be income or expense")
        if (retainedEarnings.currency != functionalCurrency) {
            throw ValidationException("Retained earnings account must be in ${functionalCurrency.currencyCode}")
        }
        val lines = balances.filter { it.account.type.temporary }.sortedBy { it.account.code.value }.flatMap(::clearingLines)
        if (lines.isEmpty()) return null

        val net = lines.map { it.signedFunctional }.sum(functionalCurrency)
        val allLines =
            if (net.isZero) {
                lines
            } else {
                val side = if (net.isPositive) Side.CREDIT else Side.DEBIT
                lines + JournalLine(retainedEarnings.id, side, net.abs(), net.abs(), BigDecimal.ONE, "Net result ${period.period}")
            }
        if (allLines.size < 2) return null
        return JournalEntry(
            id = id,
            entryDate = period.lastDay,
            description = "Period close ${period.period}",
            lines = allLines,
            functionalCurrency = functionalCurrency,
            postedAt = postedAt,
            reference = "CLOSE-${period.period}",
        )
    }

    private fun clearingLines(balance: AccountBalance): List<JournalLine> {
        val account = balance.account
        val nativeNet = balance.totals.debit - balance.totals.credit
        val functionalNet = balance.netFunctionalDebit
        if (nativeNet.isZero && functionalNet.isZero) return emptyList()

        val nativeSide = if (nativeNet.isPositive) Side.CREDIT else Side.DEBIT
        val functionalSide = if (functionalNet.isPositive) Side.CREDIT else Side.DEBIT
        val memo = "Close ${account.code}"
        // note: native and functional nets can point opposite ways after large FX swings; one line cannot carry both
        if (nativeNet.isZero || functionalNet.isZero || nativeSide == functionalSide) {
            val side = if (functionalNet.isZero) nativeSide else functionalSide
            return listOf(JournalLine(account.id, side, nativeNet.abs(), functionalNet.abs(), rate(nativeNet, functionalNet), memo))
        }
        return listOf(
            JournalLine(account.id, nativeSide, nativeNet.abs(), Money.zero(functionalCurrency), BigDecimal.ZERO, memo),
            JournalLine(account.id, functionalSide, Money.zero(account.currency), functionalNet.abs(), BigDecimal.ZERO, memo),
        )
    }

    private fun rate(
        native: Money,
        functional: Money,
    ): BigDecimal =
        if (native.isZero) {
            BigDecimal.ZERO
        } else {
            functional.amount.abs().divide(native.amount.abs(), Money.DIVISION_SCALE, java.math.RoundingMode.HALF_EVEN)
        }
}
