package dev.ktledger.domain.fx

import dev.ktledger.domain.Fixtures.DAY
import dev.ktledger.domain.Fixtures.EUR
import dev.ktledger.domain.Fixtures.GBP
import dev.ktledger.domain.Fixtures.JPY
import dev.ktledger.domain.Fixtures.USD
import dev.ktledger.domain.Fixtures.rate
import dev.ktledger.domain.FxRateNotFoundException
import dev.ktledger.domain.FxRateStaleException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.money.Money
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class FxRateBookTest {
    @Test
    fun `same currency converts at one`() {
        val quote = FxRateBook(emptyList()).quote(USD, USD, DAY)
        quote.rate shouldBe BigDecimal.ONE
        quote.path shouldContainExactly listOf(USD)
    }

    @Test
    fun `uses the latest rate effective on or before the date`() {
        val book =
            FxRateBook(
                listOf(
                    rate(EUR, USD, "1.05", DAY.minusDays(10)),
                    rate(EUR, USD, "1.10", DAY.minusDays(2)),
                    rate(EUR, USD, "1.20", DAY.plusDays(1)),
                ),
            )
        book.quote(EUR, USD, DAY).rate shouldBe BigDecimal("1.10")
        book.quote(EUR, USD, DAY).effectiveDate shouldBe DAY.minusDays(2)
        book.quote(EUR, USD, DAY.minusDays(5)).rate shouldBe BigDecimal("1.05")
        book.quote(EUR, USD, DAY.plusDays(3)).rate shouldBe BigDecimal("1.20")
        shouldThrow<FxRateNotFoundException> { book.quote(EUR, USD, DAY.minusDays(11)) }
    }

    @Test
    fun `inverts a rate quoted the other way round`() {
        val book = FxRateBook(listOf(rate(USD, JPY, "150")))
        book.quote(JPY, USD, DAY).rate.shouldBeEqualComparingTo(BigDecimal("0.00666666666666666667"))
        book.convert(Money.of("15000", "JPY"), USD, DAY) shouldBe Money.of("100.00", "USD")
    }

    @Test
    fun `triangulates through the pivot currency`() {
        val book = FxRateBook(listOf(rate(EUR, USD, "1.10", DAY.minusDays(3)), rate(GBP, USD, "1.25")), pivot = USD)
        val quote = book.quote(EUR, GBP, DAY)
        quote.rate.shouldBeEqualComparingTo(BigDecimal("0.88"))
        quote.path shouldContainExactly listOf(EUR, USD, GBP)
        quote.effectiveDate shouldBe DAY.minusDays(3)
    }

    @Test
    fun `does not triangulate without a pivot`() {
        val book = FxRateBook(listOf(rate(EUR, USD, "1.10"), rate(GBP, USD, "1.25")))
        shouldThrow<FxRateNotFoundException> { book.quote(EUR, GBP, DAY) }
    }

    @Test
    fun `rejects stale rates when a maximum age is configured`() {
        val book = FxRateBook(listOf(rate(EUR, USD, "1.10", DAY.minusDays(8))), maxAgeDays = 7)
        shouldThrow<FxRateStaleException> { book.quote(EUR, USD, DAY) }
        book.quote(EUR, USD, DAY.minusDays(1)).rate shouldBe BigDecimal("1.10")
    }

    @Test
    fun `conversion rounds to the target currency`() {
        val book = FxRateBook(listOf(rate(EUR, USD, "1.0857")))
        book.convert(Money.of("10.01", "EUR"), USD, DAY) shouldBe Money.of("10.87", "USD")
        book.convert(Money.of("10.01", "USD"), USD, DAY) shouldBe Money.of("10.01", "USD")
    }

    @Test
    fun `validates rate invariants`() {
        shouldThrow<ValidationException> { rate(USD, USD, "1") }
        shouldThrow<ValidationException> { rate(EUR, USD, "0") }
        shouldThrow<ValidationException> { rate(EUR, USD, "-1.1") }
        shouldThrow<ValidationException> { rate(EUR, USD, "1234567890123") }
    }
}
