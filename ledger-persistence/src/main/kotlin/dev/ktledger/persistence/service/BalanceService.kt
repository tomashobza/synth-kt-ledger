package dev.ktledger.persistence.service

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.AccountNotFoundException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.balance.AccountBalance
import dev.ktledger.domain.balance.AccountStatement
import dev.ktledger.domain.balance.LineTotals
import dev.ktledger.domain.balance.TrialBalance
import dev.ktledger.persistence.LedgerProperties
import dev.ktledger.persistence.repository.AccountRepository
import dev.ktledger.persistence.repository.EntryQuery
import dev.ktledger.persistence.repository.JournalRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
// note: REPEATABLE READ gives every report one snapshot, so totals cannot mix rows from concurrent postings
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class BalanceService(
    private val accounts: AccountRepository,
    private val journal: JournalRepository,
    private val properties: LedgerProperties,
) {
    fun balance(
        id: AccountId,
        asOf: LocalDate,
    ): AccountBalance {
        val account = accounts.findById(id) ?: throw AccountNotFoundException(id.toString())
        val totals = journal.totalsByAccount(properties.currency, asOf, accountIds = listOf(id))[id]
        return AccountBalance(account, asOf, totals ?: LineTotals.zero(account.currency, properties.currency))
    }

    fun trialBalance(
        asOf: LocalDate,
        includeZero: Boolean = false,
    ): TrialBalance {
        val totals = journal.totalsByAccount(properties.currency, asOf)
        val balances =
            accounts.findAll().map { account ->
                AccountBalance(account, asOf, totals[account.id] ?: LineTotals.zero(account.currency, properties.currency))
            }
        return TrialBalance.from(asOf, properties.currency, balances, includeZero)
    }

    fun statement(
        id: AccountId,
        from: LocalDate,
        to: LocalDate,
    ): AccountStatement {
        if (from.isAfter(to)) throw ValidationException("from must not be after to")
        val opening = balance(id, from.minusDays(1))
        // shortcut: statements load every entry in the range at once; page through the journal API for bigger ranges
        val page = journal.find(EntryQuery(from = from, to = to, accountId = id, limit = MAX_STATEMENT_ENTRIES))
        if (page.total > MAX_STATEMENT_ENTRIES) {
            throw ValidationException("Statement range has ${page.total} entries; narrow it to at most $MAX_STATEMENT_ENTRIES")
        }
        return AccountStatement.build(opening.account, from, to, opening.balance, page.entries)
    }

    companion object {
        const val MAX_STATEMENT_ENTRIES = 10_000
    }
}
