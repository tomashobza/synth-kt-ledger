package dev.ktledger.persistence

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.AccountNotFoundException
import dev.ktledger.domain.AccountStateException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.AccountCode
import dev.ktledger.domain.account.AccountStatus
import dev.ktledger.domain.account.AccountType
import dev.ktledger.persistence.repository.AccountFilter
import dev.ktledger.persistence.repository.AccountRepository
import dev.ktledger.persistence.service.ChartRow
import dev.ktledger.persistence.service.NewAccount
import dev.ktledger.persistence.service.PostingService
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.Currency

class AccountServiceIT : IntegrationTestSupport() {
    @Autowired
    private lateinit var repository: AccountRepository

    @Autowired
    private lateinit var postingService: PostingService

    @Test
    fun `creates and reads back an account`() {
        val created = account("1000", AccountType.ASSET, "EUR")
        val loaded = accountService.get(created.id)
        loaded shouldBe created
        loaded.currency shouldBe Currency.getInstance("EUR")
        accountService.getByCode(AccountCode("1000")).id shouldBe created.id
    }

    @Test
    fun `account codes are unique`() {
        account("1000", AccountType.ASSET)
        shouldThrow<AccountCodeTakenException> { account("1000", AccountType.LIABILITY) }
    }

    @Test
    fun `unknown accounts are reported`() {
        shouldThrow<AccountNotFoundException> { accountService.get(AccountId.random()) }
        shouldThrow<AccountNotFoundException> { accountService.getByCode(AccountCode("999")) }
    }

    @Test
    fun `lists with filters ordered by code`() {
        val cash = account("1000", AccountType.ASSET)
        account("2000", AccountType.LIABILITY)
        val bank = account("1010", AccountType.ASSET, parent = cash)
        accountService.list().map { it.code.value } shouldContainExactly listOf("1000", "1010", "2000")
        accountService.list(AccountFilter(type = AccountType.ASSET)).map { it.code.value } shouldContainExactly listOf("1000", "1010")
        accountService.list(AccountFilter(parentId = cash.id)).map { it.id } shouldContainExactly listOf(bank.id)
        accountService.list(AccountFilter(status = AccountStatus.CLOSED)) shouldBe emptyList()
    }

    @Test
    fun `child accounts must match their parent type`() {
        val cash = account("1000", AccountType.ASSET)
        shouldThrow<ValidationException> { account("2100", AccountType.LIABILITY, parent = cash) }
        shouldThrow<ValidationException> {
            accountService.create(
                NewAccount(AccountCode("1100"), "Orphan", AccountType.ASSET, Currency.getInstance("USD"), AccountId.random()),
            )
        }
    }

    @Test
    fun `rename increments the version and rejects stale versions`() {
        val created = account("1000", AccountType.ASSET)
        val renamed = accountService.rename(created.id, "Petty cash", expectedVersion = 0)
        renamed.version shouldBe 1
        accountService.get(created.id).name shouldBe "Petty cash"
        shouldThrow<VersionConflictException> { accountService.rename(created.id, "Again", expectedVersion = 0) }
        accountService.rename(created.id, "Again", expectedVersion = null).version shouldBe 2
    }

    @Test
    fun `repository update is guarded by the version column`() {
        val created = account("1000", AccountType.ASSET)
        repository.update(created.rename("First writer", Instant.now()))
        shouldThrow<VersionConflictException> { repository.update(created.rename("Second writer", Instant.now())) }
        accountService.get(created.id).name shouldBe "First writer"
    }

    @Test
    fun `closing requires a zero balance and no active children`() {
        val cash = account("1000", AccountType.ASSET)
        val equity = account("3000", AccountType.EQUITY)
        val child = account("1010", AccountType.ASSET, parent = cash)
        shouldThrow<AccountStateException> { accountService.close(cash.id, null) }

        postingService.post(draft("2026-03-01", debit(child, "10"), credit(equity, "10")))
        shouldThrow<AccountStateException> { accountService.close(child.id, null) }

        postingService.post(draft("2026-03-02", debit(equity, "10"), credit(child, "10")))
        accountService.close(child.id, null).status shouldBe AccountStatus.CLOSED
        accountService.close(cash.id, null).status shouldBe AccountStatus.CLOSED
        accountService.reopen(cash.id, null).status shouldBe AccountStatus.ACTIVE
    }

    @Test
    fun `imports a chart of accounts with parents defined in the same file`() {
        val usd = Currency.getInstance("USD")
        account("1000", AccountType.ASSET)
        val imported =
            accountService.importChart(
                listOf(
                    ChartRow(AccountCode("1100"), "Receivables", AccountType.ASSET, usd, AccountCode("1000")),
                    ChartRow(AccountCode("1110"), "Trade receivables", AccountType.ASSET, usd, AccountCode("1100")),
                    ChartRow(AccountCode("4000"), "Sales", AccountType.INCOME, usd),
                ),
            )
        imported.map { it.code.value } shouldContainExactly listOf("1100", "1110", "4000")
        imported[1].parentId shouldBe imported[0].id
    }

    @Test
    fun `a failing import row rolls back the whole import`() {
        val usd = Currency.getInstance("USD")
        val error =
            shouldThrow<ValidationException> {
                accountService.importChart(
                    listOf(
                        ChartRow(AccountCode("1000"), "Cash", AccountType.ASSET, usd),
                        ChartRow(AccountCode("2100"), "Bad parent", AccountType.LIABILITY, usd, AccountCode("1000")),
                    ),
                )
            }
        error.message shouldBe "row 2: Parent account 1000 is ASSET but child is LIABILITY"
        accountService.list() shouldBe emptyList()
        shouldThrow<ValidationException> { accountService.importChart(emptyList()) }
        shouldThrow<ValidationException> {
            accountService.importChart(listOf(ChartRow(AccountCode("1100"), "Orphan", AccountType.ASSET, usd, AccountCode("9999"))))
        }.message shouldBe "row 1: Account 9999 does not exist"
    }

    @Test
    fun `retained earnings cannot be closed`() {
        val retained = account("3900", AccountType.EQUITY)
        shouldThrow<AccountStateException> { accountService.close(retained.id, null) }
    }
}
