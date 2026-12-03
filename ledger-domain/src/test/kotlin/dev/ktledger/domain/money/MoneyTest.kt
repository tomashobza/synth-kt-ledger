package dev.ktledger.domain.money

import dev.ktledger.domain.CurrencyMismatchException
import dev.ktledger.domain.Fixtures.EUR
import dev.ktledger.domain.Fixtures.JPY
import dev.ktledger.domain.Fixtures.USD
import dev.ktledger.domain.ValidationException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal
import java.util.Currency

class MoneyTest {
    @Nested
    inner class Construction {
        @Test
        fun `scales amounts to the currency minor unit`() {
            Money.of("10", "USD").amount shouldBe BigDecimal("10.00")
            Money.of("10", "JPY").amount shouldBe BigDecimal("10")
            Money.of("1.5", "BHD").amount shouldBe BigDecimal("1.500")
        }

        @ParameterizedTest
        @CsvSource(
            "0.125, USD, 0.12",
            "0.135, USD, 0.14",
            "-0.125, USD, -0.12",
            "2.5, JPY, 2",
            "3.5, JPY, 4",
            "1.0005, BHD, 1.000",
        )
        fun `rounds half to even`(
            input: String,
            currency: String,
            expected: String,
        ) {
            Money.of(input, currency).amount shouldBe BigDecimal(expected)
        }

        @Test
        fun `pseudo currencies without minor units use four decimals`() {
            Money.of("1.123456", "XAU").amount shouldBe BigDecimal("1.1235")
        }

        @Test
        fun `rejects malformed and unknown currency codes`() {
            shouldThrow<ValidationException> { Money.currency("usd") }
            shouldThrow<ValidationException> { Money.currency("US") }
            shouldThrow<ValidationException> { Money.currency("ZZZ") }.message shouldContain "Unknown"
        }

        @Test
        fun `rejects non numeric amounts`() {
            shouldThrow<ValidationException> { Money.of("ten", "USD") }
        }

        @Test
        fun `ofExact refuses amounts finer than the minor unit`() {
            shouldThrow<ValidationException> { Money.ofExact(BigDecimal("1.001"), USD) }
            shouldThrow<ValidationException> { Money.ofExact(BigDecimal("1.5"), JPY) }
            Money.ofExact(BigDecimal("1.5000"), USD).amount shouldBe BigDecimal("1.50")
        }
    }

    @Nested
    inner class Arithmetic {
        @Test
        fun `adds and subtracts in the same currency`() {
            (Money.of("1.10", "USD") + Money.of("2.25", "USD")) shouldBe Money.of("3.35", "USD")
            (Money.of("1.10", "USD") - Money.of("2.25", "USD")) shouldBe Money.of("-1.15", "USD")
        }

        @Test
        fun `refuses to mix currencies`() {
            shouldThrow<CurrencyMismatchException> { Money.of("1", "USD") + Money.of("1", "EUR") }
            shouldThrow<CurrencyMismatchException> { Money.of("1", "USD") < Money.of("1", "EUR") }
        }

        @Test
        fun `multiplication rounds back to the currency scale`() {
            (Money.of("10.00", "USD") * BigDecimal("0.333")) shouldBe Money.of("3.33", "USD")
        }

        @Test
        fun `sign helpers and negation`() {
            val m = Money.of("-5", "EUR")
            m.isNegative shouldBe true
            (-m).isPositive shouldBe true
            m.abs() shouldBe Money.of("5", "EUR")
            Money.zero(EUR).isZero shouldBe true
        }

        @Test
        fun `sum of an empty list is zero in the requested currency`() {
            emptyList<Money>().sum(USD) shouldBe Money.zero(USD)
            listOf(Money.of("1", "USD"), Money.of("2", "USD")).sum(USD) shouldBe Money.of("3", "USD")
        }

        @Test
        fun `equality ignores scale differences and includes currency`() {
            Money.of("1", "USD") shouldBe Money.of("1.000", "USD")
            Money.of("1", "USD") shouldNotBe Money.of("1", "EUR")
            Money.of("1", "USD").hashCode() shouldBe Money.of("1.00", "USD").hashCode()
            Money.of("-12.5", "EUR").toString() shouldBe "-12.50 EUR"
        }
    }

    @Nested
    inner class Allocation {
        @Test
        fun `splits without losing cents`() {
            val parts = Money.of("100", "USD").allocate(List(3) { BigDecimal.ONE })
            parts.map { it.amount.toPlainString() } shouldContainExactly listOf("33.34", "33.33", "33.33")
            parts.sum(USD) shouldBe Money.of("100", "USD")
        }

        @Test
        fun `respects weights and gives leftovers to the largest remainders`() {
            val parts = Money.of("0.10", "USD").allocate(listOf(BigDecimal("1"), BigDecimal("2")))
            parts.map { it.amount.toPlainString() } shouldContainExactly listOf("0.03", "0.07")
            val tie = Money.of("0.05", "USD").allocate(listOf(BigDecimal("3"), BigDecimal("7")))
            tie.map { it.amount.toPlainString() } shouldContainExactly listOf("0.02", "0.03")
        }

        @Test
        fun `allocates negative amounts symmetrically`() {
            val parts = Money.of("-10", "JPY").allocate(List(3) { BigDecimal.ONE })
            parts.map { it.amount.toPlainString() } shouldContainExactly listOf("-4", "-3", "-3")
        }

        @Test
        fun `rejects degenerate ratios`() {
            val money = Money.of("1", "USD")
            shouldThrow<ValidationException> { money.allocate(emptyList()) }
            shouldThrow<ValidationException> { money.allocate(listOf(BigDecimal.ZERO)) }
            shouldThrow<ValidationException> { money.allocate(listOf(BigDecimal.ONE, BigDecimal("-1"))) }
        }

        @Test
        fun `allocation always sums to the original across many splits`() {
            val currency = Currency.getInstance("EUR")
            for (cents in listOf(1, 7, 99, 100, 1001, 123457)) {
                for (n in 1..7) {
                    val total = Money.of(BigDecimal(cents).movePointLeft(2), currency)
                    total.allocate(List(n) { BigDecimal(it + 1) }).sum(currency) shouldBe total
                }
            }
        }
    }
}
