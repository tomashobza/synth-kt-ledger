package dev.ktledger.api.web

import com.ninjasquad.springmockk.MockkBean
import dev.ktledger.domain.EntryId
import dev.ktledger.domain.FxRateNotFoundException
import dev.ktledger.domain.PeriodCloseException
import dev.ktledger.domain.fx.FxQuote
import dev.ktledger.domain.fx.FxRate
import dev.ktledger.domain.period.AccountingPeriod
import dev.ktledger.persistence.service.FxRateService
import dev.ktledger.persistence.service.PeriodService
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.slot
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.util.Currency

@WebMvcTest(PeriodController::class, FxRateController::class)
@Import(FixedClockConfiguration::class)
class PeriodAndFxControllerTest {
    @Autowired
    private lateinit var mvc: MockMvc

    @MockkBean
    private lateinit var periods: PeriodService

    @MockkBean
    private lateinit var fx: FxRateService

    private val usd = Currency.getInstance("USD")
    private val eur = Currency.getInstance("EUR")

    @Test
    fun `closes a period with If-Match and returns its new ETag`() {
        val feb = YearMonth.of(2026, 2)
        every { periods.close(feb, 2) } returns AccountingPeriod(feb, version = 3).close(FixedClockConfiguration.NOW, EntryId.random())
        mvc.post("/api/v1/periods/2026-02/close") { header("If-Match", "\"2\"") }.andExpect {
            status { isOk() }
            header { string("ETag", "\"3\"") }
            jsonPath("$.status") { value("CLOSED") }
            jsonPath("$.lastDay") { value("2026-02-28") }
        }
    }

    @Test
    fun `period rule violations and bad period strings`() {
        every { periods.close(YearMonth.of(2026, 3), null) } throws PeriodCloseException("Period 2026-03 has not ended yet")
        mvc.post("/api/v1/periods/2026-03/close").andExpect {
            status { isUnprocessableEntity() }
            jsonPath("$.code") { value("period-close-rejected") }
        }
        mvc.post("/api/v1/periods/March/close").andExpect { status { isBadRequest() } }
        mvc.post("/api/v1/periods/2026-03/reopen") { header("If-Match", "nope") }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `gets and lists periods`() {
        every { periods.get(YearMonth.of(2026, 4)) } returns AccountingPeriod.open(YearMonth.of(2026, 4))
        every { periods.list() } returns listOf(AccountingPeriod.open(YearMonth.of(2026, 1)))
        mvc.get("/api/v1/periods/2026-04").andExpect { jsonPath("$.status") { value("OPEN") } }
        mvc.get("/api/v1/periods").andExpect { jsonPath("$[0].period") { value("2026-01") } }
    }

    @Test
    fun `upserts rates`() {
        val batch = slot<List<FxRate>>()
        every { fx.upsert(capture(batch)) } answers { batch.captured }
        mvc
            .put("/api/v1/fx-rates") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"rates":[{"base":"EUR","quote":"USD","rate":"1.0842","effectiveDate":"2026-03-14"}]}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$[0].rate") { value("1.0842") }
            }
        batch.captured.single().rate shouldBe BigDecimal("1.0842")
    }

    @Test
    fun `validates rate payloads`() {
        mvc
            .put("/api/v1/fx-rates") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"rates":[{"base":"eur","quote":"USD","rate":"0","effectiveDate":"2026-03-14"}]}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.violations.length()") { value(2) }
            }
        mvc
            .put("/api/v1/fx-rates") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"rates":[]}"""
            }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `quotes default to today and unknown pairs are 422`() {
        every { fx.quote(eur, usd, LocalDate.parse("2026-03-15")) } returns
            FxQuote(eur, usd, BigDecimal("1.1"), LocalDate.parse("2026-03-14"), listOf(eur, usd))
        mvc.get("/api/v1/fx-rates/quote?from=EUR&to=USD").andExpect {
            status { isOk() }
            jsonPath("$.rate") { value("1.1") }
            jsonPath("$.path[1]") { value("USD") }
        }
        every { fx.quote(usd, eur, any()) } throws FxRateNotFoundException("USD", "EUR", "2026-03-15")
        mvc.get("/api/v1/fx-rates/quote?from=USD&to=EUR").andExpect { status { isUnprocessableEntity() } }
        mvc.get("/api/v1/fx-rates/quote?from=usd&to=EUR").andExpect { status { isBadRequest() } }
    }
}
