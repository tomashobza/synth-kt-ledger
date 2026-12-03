package dev.ktledger.domain

import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.AccountCode
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.fx.FxRate
import dev.ktledger.domain.fx.FxRateBook
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Currency

object Fixtures {
    val USD: Currency = Currency.getInstance("USD")
    val EUR: Currency = Currency.getInstance("EUR")
    val JPY: Currency = Currency.getInstance("JPY")
    val GBP: Currency = Currency.getInstance("GBP")
    val NOW: Instant = Instant.parse("2026-03-15T10:00:00Z")
    val DAY: LocalDate = LocalDate.parse("2026-03-15")

    fun account(
        code: String,
        type: AccountType,
        currency: Currency = USD,
        name: String = "Account $code",
    ): Account = Account(AccountId.random(), AccountCode(code), name, type, currency, createdAt = NOW)

    fun rate(
        base: Currency,
        quote: Currency,
        rate: String,
        date: LocalDate = DAY.minusDays(1),
    ): FxRate = FxRate(base, quote, BigDecimal(rate), date)

    fun book(vararg rates: FxRate): FxRateBook = FxRateBook(rates.toList(), pivot = USD)
}
