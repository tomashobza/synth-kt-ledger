package dev.ktledger.persistence

import dev.ktledger.domain.FxRateNotFoundException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.fx.FxRate
import dev.ktledger.persistence.service.FxRateService
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Currency

class FxRateServiceIT : IntegrationTestSupport() {
    @Autowired
    private lateinit var service: FxRateService

    private val usd = Currency.getInstance("USD")
    private val eur = Currency.getInstance("EUR")
    private val gbp = Currency.getInstance("GBP")

    private fun rate(
        base: Currency,
        quote: Currency,
        value: String,
        date: String,
    ) = FxRate(base, quote, BigDecimal(value), LocalDate.parse(date))

    @Test
    fun `upsert replaces a rate for the same pair and date`() {
        service.upsert(listOf(rate(eur, usd, "1.10", "2026-03-01"), rate(eur, usd, "1.05", "2026-02-01")))
        service.upsert(listOf(rate(eur, usd, "1.11", "2026-03-01")))
        service.list(eur, usd).map { it.rate.toPlainString() } shouldContainExactly listOf("1.11", "1.05")
        service.list() shouldHaveSize 2
    }

    @Test
    fun `quotes historic, inverse and triangulated rates`() {
        service.upsert(
            listOf(rate(eur, usd, "1.10", "2026-03-01"), rate(eur, usd, "1.05", "2026-02-01"), rate(gbp, usd, "1.25", "2026-02-01")),
        )
        service.quote(eur, usd, LocalDate.parse("2026-02-15")).rate.compareTo(BigDecimal("1.05")) shouldBe 0
        service.quote(usd, gbp, LocalDate.parse("2026-03-15")).rate.compareTo(BigDecimal("0.8")) shouldBe 0
        service.quote(eur, gbp, LocalDate.parse("2026-03-15")).path shouldContainExactly listOf(eur, usd, gbp)
        shouldThrow<FxRateNotFoundException> { service.quote(eur, usd, LocalDate.parse("2026-01-15")) }
    }

    @Test
    fun `rejects empty and duplicate batches`() {
        shouldThrow<ValidationException> { service.upsert(emptyList()) }
        shouldThrow<ValidationException> {
            service.upsert(
                listOf(rate(eur, usd, "1.1", "2026-03-01"), rate(eur, usd, "1.2", "2026-03-01")),
            )
        }
    }
}
