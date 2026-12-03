package dev.ktledger.persistence

import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.AccountCode
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.journal.JournalEntryDraft
import dev.ktledger.domain.journal.LineDraft
import dev.ktledger.persistence.service.AccountService
import dev.ktledger.persistence.service.NewAccount
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency

@SpringBootTest(classes = [PersistenceTestApplication::class])
abstract class IntegrationTestSupport {
    @Autowired
    protected lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    protected lateinit var accountService: AccountService

    @Autowired
    protected lateinit var clock: TestClock

    @BeforeEach
    fun resetDatabase() {
        jdbcTemplate.execute(
            "TRUNCATE idempotency_keys, accounting_periods, journal_lines, journal_entries, fx_rates, accounts RESTART IDENTITY CASCADE",
        )
        clock.now = Instant.parse("2026-03-15T12:00:00Z")
    }

    protected fun account(
        code: String,
        type: AccountType,
        currency: String = "USD",
        parent: Account? = null,
    ): Account = accountService.create(NewAccount(AccountCode(code), "Account $code", type, Currency.getInstance(currency), parent?.id))

    protected fun draft(
        date: String,
        vararg lines: Triple<Account, Side, String>,
        description: String = "Entry $date",
    ) = JournalEntryDraft(
        LocalDate.parse(date),
        description,
        lines.map { (account, side, amount) -> LineDraft(account.id, side, BigDecimal(amount)) },
    )

    protected fun debit(
        account: Account,
        amount: String,
    ) = Triple(account, Side.DEBIT, amount)

    protected fun credit(
        account: Account,
        amount: String,
    ) = Triple(account, Side.CREDIT, amount)
}
