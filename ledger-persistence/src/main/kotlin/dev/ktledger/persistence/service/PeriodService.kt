package dev.ktledger.persistence.service

import dev.ktledger.domain.EntryId
import dev.ktledger.domain.PeriodCloseException
import dev.ktledger.domain.account.AccountCode
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.balance.AccountBalance
import dev.ktledger.domain.period.AccountingPeriod
import dev.ktledger.domain.period.ClosingEntryGenerator
import dev.ktledger.domain.period.PeriodRules
import dev.ktledger.persistence.LedgerProperties
import dev.ktledger.persistence.VersionConflictException
import dev.ktledger.persistence.repository.AccountRepository
import dev.ktledger.persistence.repository.JournalRepository
import dev.ktledger.persistence.repository.PeriodRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth

@Service
@Transactional
class PeriodService(
    private val periods: PeriodRepository,
    private val accounts: AccountRepository,
    private val journal: JournalRepository,
    private val properties: LedgerProperties,
    private val clock: Clock,
) {
    private val generator = ClosingEntryGenerator(properties.currency)

    @Transactional(readOnly = true)
    fun list(): List<AccountingPeriod> = periods.findAll()

    @Transactional(readOnly = true)
    fun get(period: YearMonth): AccountingPeriod = periods.find(period) ?: AccountingPeriod.open(period)

    /** Posts the closing entry for [period] and marks it closed, atomically. */
    fun close(
        period: YearMonth,
        expectedVersion: Long? = null,
    ): AccountingPeriod {
        val target = periods.lockForClose(period)
        checkVersion(target, expectedVersion)
        PeriodRules.validateClose(target, periods.find(period.minusMonths(1)), journal.firstEntryMonth(), LocalDate.now(clock))

        val retained =
            accounts.findByCode(AccountCode(properties.retainedEarningsAccountCode))
                ?: throw PeriodCloseException("Retained earnings account ${properties.retainedEarningsAccountCode} does not exist")
        if (retained.type != AccountType.EQUITY) {
            throw PeriodCloseException("Retained earnings account ${retained.code} must be an equity account")
        }
        val temporary = accounts.findAll().filter { it.type.temporary }
        val totals = journal.totalsByAccount(properties.currency, target.lastDay, target.firstDay, temporary.map { it.id })
        val balances = temporary.mapNotNull { account -> totals[account.id]?.let { AccountBalance(account, target.lastDay, it) } }
        val closing = generator.generate(EntryId.random(), target, balances, retained, clock.instant())
        closing?.let(journal::insert)
        return periods.update(target.close(clock.instant(), closing?.id))
    }

    /** Reopens the latest closed period and reverses its closing entry so it can be closed again later. */
    fun reopen(
        period: YearMonth,
        expectedVersion: Long? = null,
    ): AccountingPeriod {
        val target = periods.lockForClose(period)
        checkVersion(target, expectedVersion)
        PeriodRules.validateReopen(target, periods.find(period.plusMonths(1)))
        target.closingEntryId?.let { id ->
            val closing = journal.findById(id) ?: error("Closing entry $id of period $period is missing")
            journal.insert(closing.reversal(EntryId.random(), target.lastDay, clock.instant(), "Reopen ${target.period}"))
        }
        return periods.update(target.reopen())
    }

    private fun checkVersion(
        period: AccountingPeriod,
        expectedVersion: Long?,
    ) {
        if (expectedVersion != null && expectedVersion != period.version) {
            throw VersionConflictException("Period ${period.period}", expectedVersion, period.version)
        }
    }
}
