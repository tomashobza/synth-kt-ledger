package dev.ktledger.api.web

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.EntryId
import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.AccountCode
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.journal.JournalEntry
import dev.ktledger.domain.journal.JournalLine
import dev.ktledger.domain.money.Money
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Currency

@TestConfiguration(proxyBeanMethods = false)
class FixedClockConfiguration {
    @Bean
    fun clock(): Clock = Clock.fixed(NOW, ZoneOffset.UTC)

    companion object {
        val NOW: Instant = Instant.parse("2026-03-15T12:00:00Z")
    }
}

object WebFixtures {
    fun account(
        code: String = "1000",
        type: AccountType = AccountType.ASSET,
        version: Long = 0,
    ) = Account(
        AccountId.random(),
        AccountCode(code),
        "Account $code",
        type,
        Currency.getInstance("USD"),
        version = version,
        createdAt = FixedClockConfiguration.NOW,
    )

    fun entry(
        debit: Account,
        credit: Account,
        amount: String = "10.00",
    ): JournalEntry {
        val money = Money.of(amount, "USD")
        return JournalEntry(
            EntryId.random(),
            LocalDate.parse("2026-03-10"),
            "Sale",
            listOf(
                JournalLine(debit.id, Side.DEBIT, money, money, BigDecimal.ONE),
                JournalLine(credit.id, Side.CREDIT, money, money, BigDecimal.ONE),
            ),
            Currency.getInstance("USD"),
            FixedClockConfiguration.NOW,
        )
    }
}
