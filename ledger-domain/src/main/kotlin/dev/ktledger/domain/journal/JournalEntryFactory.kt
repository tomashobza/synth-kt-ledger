package dev.ktledger.domain.journal

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.AccountNotFoundException
import dev.ktledger.domain.AccountNotPostableException
import dev.ktledger.domain.CurrencyMismatchException
import dev.ktledger.domain.EntryId
import dev.ktledger.domain.UnbalancedEntryException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.fx.FxRateBook
import dev.ktledger.domain.money.Money
import dev.ktledger.domain.money.sum
import java.math.BigDecimal
import java.time.Instant
import java.util.Currency

/**
 * Turns a [JournalEntryDraft] into a balanced [JournalEntry].
 *
 * Every line must balance per transaction currency when the entry uses one currency. For
 * multi-currency entries only the functional-currency totals must balance; a residual of up to one
 * minor unit per line, caused by converting each line separately, is absorbed by the largest line on
 * the heavier side instead of failing the posting.
 */
class JournalEntryFactory(
    private val functionalCurrency: Currency,
) {
    fun create(
        id: EntryId,
        draft: JournalEntryDraft,
        accounts: (AccountId) -> Account?,
        rates: FxRateBook,
        postedAt: Instant,
    ): JournalEntry {
        validateHeader(draft)
        val resolved = draft.lines.mapIndexed { index, line -> resolveLine(index, line, accounts) }
        requireBothSides(resolved)
        requireBalancedPerCurrency(resolved)

        val converted =
            resolved.map { (line, money) ->
                val quote = rates.quote(money.currency, functionalCurrency, draft.entryDate)
                JournalLine(
                    accountId = line.accountId,
                    side = line.side,
                    amount = money,
                    functionalAmount = Money.of(money.amount.multiply(quote.rate), functionalCurrency),
                    fxRate = quote.rate,
                    memo = line.memo?.trim()?.ifEmpty { null },
                )
            }
        return JournalEntry(
            id = id,
            entryDate = draft.entryDate,
            description = draft.description.trim(),
            lines = absorbConversionResidual(converted),
            functionalCurrency = functionalCurrency,
            postedAt = postedAt,
            reference = draft.reference?.trim()?.ifEmpty { null },
        )
    }

    private fun validateHeader(draft: JournalEntryDraft) {
        val violations = mutableListOf<String>()
        if (draft.description.isBlank()) violations += "description must not be blank"
        if (draft.description.length > JournalEntryDraft.MAX_DESCRIPTION_LENGTH) {
            violations += "description must be at most ${JournalEntryDraft.MAX_DESCRIPTION_LENGTH} characters"
        }
        if ((draft.reference?.length ?: 0) > JournalEntryDraft.MAX_REFERENCE_LENGTH) {
            violations += "reference must be at most ${JournalEntryDraft.MAX_REFERENCE_LENGTH} characters"
        }
        if (draft.lines.size < 2) violations += "an entry needs at least two lines"
        if (draft.lines.size > JournalEntryDraft.MAX_LINES) violations += "an entry may have at most ${JournalEntryDraft.MAX_LINES} lines"
        draft.lines.forEachIndexed { index, line ->
            if (line.amount.signum() <= 0) violations += "lines[$index].amount must be positive"
            if ((line.memo?.length ?: 0) > JournalEntryDraft.MAX_MEMO_LENGTH) {
                violations += "lines[$index].memo must be at most ${JournalEntryDraft.MAX_MEMO_LENGTH} characters"
            }
        }
        if (violations.isNotEmpty()) throw ValidationException(violations)
    }

    private fun resolveLine(
        index: Int,
        line: LineDraft,
        accounts: (AccountId) -> Account?,
    ): Pair<LineDraft, Money> {
        val account = accounts(line.accountId) ?: throw AccountNotFoundException(line.accountId.toString())
        if (!account.isActive) throw AccountNotPostableException(account.code.value, "account is closed")
        if (line.currency != null && line.currency != account.currency) {
            throw CurrencyMismatchException(account.currency.currencyCode, line.currency.currencyCode)
        }
        val money =
            try {
                Money.ofExact(line.amount, account.currency)
            } catch (e: ValidationException) {
                throw ValidationException("lines[$index]: ${e.message}", e)
            }
        return line to money
    }

    private fun requireBothSides(lines: List<Pair<LineDraft, Money>>) {
        val sides = lines.map { it.first.side }.toSet()
        if (sides.size < 2) throw ValidationException("an entry needs at least one debit and one credit line")
    }

    private fun requireBalancedPerCurrency(lines: List<Pair<LineDraft, Money>>) {
        val currencies = lines.map { it.second.currency }.toSet()
        if (currencies.size != 1) return
        val currency = currencies.single()
        val debits = lines.filter { it.first.side == Side.DEBIT }.map { it.second }.sum(currency)
        val credits = lines.filter { it.first.side == Side.CREDIT }.map { it.second }.sum(currency)
        if (debits != credits) throw UnbalancedEntryException(debits.toString(), credits.toString())
    }

    private fun absorbConversionResidual(lines: List<JournalLine>): List<JournalLine> {
        val debits = lines.filter { it.side == Side.DEBIT }.map { it.functionalAmount }.sum(functionalCurrency)
        val credits = lines.filter { it.side == Side.CREDIT }.map { it.functionalAmount }.sum(functionalCurrency)
        val residual = debits - credits
        if (residual.isZero) return lines

        val minorUnit = BigDecimal.ONE.movePointLeft(Money.scaleOf(functionalCurrency))
        val tolerance = minorUnit.multiply(lines.size.toBigDecimal())
        if (residual.amount.abs() > tolerance) throw UnbalancedEntryException(debits.toString(), credits.toString())

        val heavier = if (residual.isPositive) Side.DEBIT else Side.CREDIT
        val target = lines.withIndex().filter { it.value.side == heavier }.maxBy { it.value.functionalAmount.amount }
        val adjusted = target.value.functionalAmount - residual.abs()
        if (adjusted.isNegative) throw UnbalancedEntryException(debits.toString(), credits.toString())
        return lines.toMutableList().also { it[target.index] = target.value.copy(functionalAmount = adjusted) }
    }
}
