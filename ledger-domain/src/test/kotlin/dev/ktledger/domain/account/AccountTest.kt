package dev.ktledger.domain.account

import dev.ktledger.domain.AccountStateException
import dev.ktledger.domain.Fixtures
import dev.ktledger.domain.Fixtures.NOW
import dev.ktledger.domain.ValidationException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class AccountTest {
    @Test
    fun `account types know their normal side and whether they close into equity`() {
        AccountType.ASSET.normalSide shouldBe Side.DEBIT
        AccountType.EXPENSE.normalSide shouldBe Side.DEBIT
        AccountType.LIABILITY.normalSide shouldBe Side.CREDIT
        AccountType.EQUITY.normalSide shouldBe Side.CREDIT
        AccountType.INCOME.normalSide shouldBe Side.CREDIT
        AccountType.entries.filter { it.temporary } shouldBe listOf(AccountType.INCOME, AccountType.EXPENSE)
        Side.DEBIT.opposite() shouldBe Side.CREDIT
        Side.CREDIT.opposite() shouldBe Side.DEBIT
    }

    @ParameterizedTest
    @ValueSource(strings = ["100", "1000", "1000-01", "4000-EU-01", "1234567890"])
    fun `accepts valid account codes`(code: String) {
        AccountCode(code).value shouldBe code
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "10", "abc", "1000-", "1000-eu", "12345678901", "1000-A-B-C-D", " 1000"])
    fun `rejects invalid account codes`(code: String) {
        shouldThrow<ValidationException> { AccountCode(code) }
    }

    @Test
    fun `name must be present and bounded`() {
        shouldThrow<ValidationException> { Fixtures.account("1000", AccountType.ASSET, name = " ") }
        shouldThrow<ValidationException> { Fixtures.account("1000", AccountType.ASSET, name = "x".repeat(201)) }
    }

    @Test
    fun `account cannot be its own parent`() {
        val account = Fixtures.account("1000", AccountType.ASSET)
        shouldThrow<ValidationException> { account.copy(parentId = account.id) }
    }

    @Test
    fun `rename trims and touches updatedAt`() {
        val later = NOW.plusSeconds(60)
        val renamed = Fixtures.account("1000", AccountType.ASSET).rename("  Cash  ", later)
        renamed.name shouldBe "Cash"
        renamed.updatedAt shouldBe later
    }

    @Test
    fun `closing requires a zero balance and can be undone`() {
        val account = Fixtures.account("1000", AccountType.ASSET)
        shouldThrow<AccountStateException> { account.close(balanceIsZero = false, at = NOW) }
        val closed = account.close(balanceIsZero = true, at = NOW)
        closed.isActive shouldBe false
        shouldThrow<AccountStateException> { closed.close(true, NOW) }
        shouldThrow<AccountStateException> { closed.rename("Other", NOW) }
        closed.reopen(NOW).isActive shouldBe true
        shouldThrow<AccountStateException> { account.reopen(NOW) }
    }
}

class ChartOfAccountsRulesTest {
    private val root = Fixtures.account("1000", AccountType.ASSET)
    private val child = Fixtures.account("1100", AccountType.ASSET).copy(parentId = root.id)

    @Test
    fun `accepts a parent of the same type`() {
        ChartOfAccountsRules.validateParent(child, root) { null }
    }

    @Test
    fun `top level accounts need no parent`() {
        ChartOfAccountsRules.validateParent(root, null) { null }
    }

    @Test
    fun `rejects missing, closed or differently typed parents`() {
        shouldThrow<ValidationException> { ChartOfAccountsRules.validateParent(child, null) { null } }
        shouldThrow<ValidationException> {
            ChartOfAccountsRules.validateParent(child, root.close(true, NOW)) { null }
        }
        val liability = Fixtures.account("2000", AccountType.LIABILITY)
        shouldThrow<ValidationException> {
            ChartOfAccountsRules.validateParent(child.copy(parentId = liability.id), liability) { null }
        }
    }

    @Test
    fun `rejects hierarchy cycles`() {
        val looped = root.copy(parentId = child.id)
        val byId = mapOf(root.id to looped, child.id to child)
        shouldThrow<ValidationException> { ChartOfAccountsRules.validateParent(child, looped) { byId[it] } }
            .message shouldBe "Account hierarchy would contain a cycle at 1100"
    }
}
