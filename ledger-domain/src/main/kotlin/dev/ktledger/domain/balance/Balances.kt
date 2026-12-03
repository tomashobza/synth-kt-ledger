package dev.ktledger.domain.balance

import dev.ktledger.domain.EntryId
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.journal.JournalEntry
import dev.ktledger.domain.money.Money
import dev.ktledger.domain.money.sum
import java.time.LocalDate
import java.util.Currency

/** Debit and credit sums for one account, in its own currency and in the functional currency. */
data class LineTotals(
    val debit: Money,
    val credit: Money,
    val functionalDebit: Money,
    val functionalCredit: Money,
) {
    operator fun plus(other: LineTotals): LineTotals =
        LineTotals(
            debit + other.debit,
            credit + other.credit,
            functionalDebit + other.functionalDebit,
            functionalCredit + other.functionalCredit,
        )

    companion object {
        fun zero(
            currency: Currency,
            functionalCurrency: Currency,
        ): LineTotals =
            LineTotals(Money.zero(currency), Money.zero(currency), Money.zero(functionalCurrency), Money.zero(functionalCurrency))
    }
}

/**
 * Balance of one account as of a date. [balance] is expressed relative to the account type's
 * normal side, so a healthy asset or a healthy liability are both positive.
 */
data class AccountBalance(
    val account: Account,
    val asOf: LocalDate,
    val totals: LineTotals,
) {
    val balance: Money get() = normalised(totals.debit, totals.credit, account.type)
    val functionalBalance: Money get() = normalised(totals.functionalDebit, totals.functionalCredit, account.type)

    /** Raw debit-minus-credit in the functional currency, used where the normal side does not matter. */
    val netFunctionalDebit: Money get() = totals.functionalDebit - totals.functionalCredit

    companion object {
        fun normalised(
            debit: Money,
            credit: Money,
            type: AccountType,
        ): Money = if (type.normalSide == Side.DEBIT) debit - credit else credit - debit
    }
}

object BalanceCalculator {
    /** Sums the lines of [entries] that touch [account] and are dated on or before [asOf]. */
    fun balance(
        account: Account,
        entries: Iterable<JournalEntry>,
        asOf: LocalDate,
        functionalCurrency: Currency,
    ): AccountBalance {
        var totals = LineTotals.zero(account.currency, functionalCurrency)
        for (entry in entries) {
            if (entry.entryDate.isAfter(asOf)) continue
            for (line in entry.lines) {
                if (line.accountId != account.id) continue
                totals +=
                    if (line.side == Side.DEBIT) {
                        LineTotals(line.amount, Money.zero(account.currency), line.functionalAmount, Money.zero(functionalCurrency))
                    } else {
                        LineTotals(Money.zero(account.currency), line.amount, Money.zero(functionalCurrency), line.functionalAmount)
                    }
            }
        }
        return AccountBalance(account, asOf, totals)
    }
}

data class TrialBalanceRow(
    val account: Account,
    /** Functional-currency debit column; zero when the account has a credit balance. */
    val debit: Money,
    val credit: Money,
    val nativeBalance: Money,
)

/** Classic trial balance in the functional currency; it must always balance if the ledger is sound. */
data class TrialBalance(
    val asOf: LocalDate,
    val currency: Currency,
    val rows: List<TrialBalanceRow>,
) {
    val totalDebit: Money get() = rows.map { it.debit }.sum(currency)
    val totalCredit: Money get() = rows.map { it.credit }.sum(currency)
    val isBalanced: Boolean get() = totalDebit == totalCredit

    companion object {
        fun from(
            asOf: LocalDate,
            functionalCurrency: Currency,
            balances: List<AccountBalance>,
            includeZero: Boolean = false,
        ): TrialBalance {
            val rows =
                balances
                    .filter { includeZero || !it.netFunctionalDebit.isZero || !it.balance.isZero }
                    .sortedBy { it.account.code.value }
                    .map { balance ->
                        val net = balance.netFunctionalDebit
                        TrialBalanceRow(
                            account = balance.account,
                            debit = if (net.isPositive) net else Money.zero(functionalCurrency),
                            credit = if (net.isNegative) -net else Money.zero(functionalCurrency),
                            nativeBalance = balance.balance,
                        )
                    }
            return TrialBalance(asOf, functionalCurrency, rows)
        }
    }
}

data class StatementLine(
    val entryId: EntryId,
    val entryDate: LocalDate,
    val description: String,
    val side: Side,
    val amount: Money,
    val runningBalance: Money,
    val memo: String?,
)

/** Account activity between two dates with an opening balance and a running balance per line. */
data class AccountStatement(
    val account: Account,
    val from: LocalDate,
    val to: LocalDate,
    val opening: Money,
    val lines: List<StatementLine>,
) {
    val closing: Money get() = lines.lastOrNull()?.runningBalance ?: opening

    companion object {
        fun build(
            account: Account,
            from: LocalDate,
            to: LocalDate,
            opening: Money,
            entries: List<JournalEntry>,
        ): AccountStatement {
            if (from.isAfter(to)) throw ValidationException("Statement start $from is after end $to")
            var running = opening
            val lines =
                entries
                    .filter { !it.entryDate.isBefore(from) && !it.entryDate.isAfter(to) }
                    .sortedWith(compareBy<JournalEntry> { it.entryDate }.thenBy { it.postedAt })
                    .flatMap { entry ->
                        entry.lines.filter { it.accountId == account.id }.map { line ->
                            val delta = if (line.side == account.type.normalSide) line.amount else -line.amount
                            running += delta
                            StatementLine(entry.id, entry.entryDate, entry.description, line.side, line.amount, running, line.memo)
                        }
                    }
            return AccountStatement(account, from, to, opening, lines)
        }
    }
}
