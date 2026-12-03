package dev.ktledger.persistence.service

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.AccountNotFoundException
import dev.ktledger.domain.AccountStateException
import dev.ktledger.domain.LedgerException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.AccountCode
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.account.ChartOfAccountsRules
import dev.ktledger.persistence.LedgerProperties
import dev.ktledger.persistence.VersionConflictException
import dev.ktledger.persistence.repository.AccountFilter
import dev.ktledger.persistence.repository.AccountRepository
import dev.ktledger.persistence.repository.JournalRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.util.Currency

data class NewAccount(
    val code: AccountCode,
    val name: String,
    val type: AccountType,
    val currency: Currency,
    val parentId: AccountId? = null,
)

/** One row of a chart-of-accounts import; the parent is referenced by code. */
data class ChartRow(
    val code: AccountCode,
    val name: String,
    val type: AccountType,
    val currency: Currency,
    val parentCode: AccountCode? = null,
)

@Service
@Transactional
class AccountService(
    private val accounts: AccountRepository,
    private val journal: JournalRepository,
    private val properties: LedgerProperties,
    private val clock: Clock,
) {
    fun create(command: NewAccount): Account {
        val now = clock.instant()
        val account =
            Account(
                id = AccountId.random(),
                code = command.code,
                name = command.name.trim(),
                type = command.type,
                currency = command.currency,
                parentId = command.parentId,
                createdAt = now,
            )
        ChartOfAccountsRules.validateParent(account, command.parentId?.let(accounts::findById), accounts::findById)
        return accounts.insert(account)
    }

    /**
     * Creates all rows or none. Parents may be existing accounts or rows earlier in the same import;
     * failures name the 1-based row so large files can be fixed quickly.
     */
    fun importChart(rows: List<ChartRow>): List<Account> {
        if (rows.isEmpty()) throw ValidationException("Import contains no accounts")
        if (rows.size > MAX_IMPORT_ROWS) throw ValidationException("Import is limited to $MAX_IMPORT_ROWS accounts")
        val created = mutableMapOf<AccountCode, Account>()
        return rows.mapIndexed { index, row ->
            try {
                val parent =
                    row.parentCode?.let { code ->
                        created[code] ?: accounts.findByCode(code) ?: throw AccountNotFoundException(code.value)
                    }
                create(NewAccount(row.code, row.name, row.type, row.currency, parent?.id)).also { created[it.code] = it }
            } catch (e: LedgerException) {
                throw ValidationException("row ${index + 1}: ${e.message}", e)
            }
        }
    }

    @Transactional(readOnly = true)
    fun get(id: AccountId): Account = accounts.findById(id) ?: throw AccountNotFoundException(id.toString())

    @Transactional(readOnly = true)
    fun getByCode(code: AccountCode): Account = accounts.findByCode(code) ?: throw AccountNotFoundException(code.value)

    @Transactional(readOnly = true)
    fun list(filter: AccountFilter = AccountFilter()): List<Account> = accounts.findAll(filter)

    fun rename(
        id: AccountId,
        name: String,
        expectedVersion: Long?,
    ): Account = accounts.update(current(id, expectedVersion).rename(name.also(Account::validateName), clock.instant()))

    fun close(
        id: AccountId,
        expectedVersion: Long?,
    ): Account {
        val account = current(id, expectedVersion)
        if (account.code.value == properties.retainedEarningsAccountCode) {
            throw AccountStateException("The retained earnings account ${account.code} cannot be closed")
        }
        if (accounts.hasChildren(id)) throw AccountStateException("Account ${account.code} still has active child accounts")
        val totals = journal.totalsByAccount(properties.currency, LocalDate.MAX, accountIds = listOf(id))[id]
        val isZero = totals == null || (totals.debit == totals.credit && totals.functionalDebit == totals.functionalCredit)
        return accounts.update(account.close(isZero, clock.instant()))
    }

    fun reopen(
        id: AccountId,
        expectedVersion: Long?,
    ): Account = accounts.update(current(id, expectedVersion).reopen(clock.instant()))

    private fun current(
        id: AccountId,
        expectedVersion: Long?,
    ): Account {
        val account = accounts.lockForUpdate(id) ?: throw AccountNotFoundException(id.toString())
        if (expectedVersion != null && expectedVersion != account.version) {
            throw VersionConflictException("Account ${account.code}", expectedVersion, account.version)
        }
        return account
    }

    companion object {
        const val MAX_IMPORT_ROWS = 5_000
    }
}
