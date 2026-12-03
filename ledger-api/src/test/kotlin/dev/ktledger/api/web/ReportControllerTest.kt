package dev.ktledger.api.web

import com.ninjasquad.springmockk.MockkBean
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.balance.AccountBalance
import dev.ktledger.domain.balance.LineTotals
import dev.ktledger.domain.balance.TrialBalance
import dev.ktledger.domain.money.Money
import dev.ktledger.persistence.repository.EntryPage
import dev.ktledger.persistence.service.AccountService
import dev.ktledger.persistence.service.BalanceService
import dev.ktledger.persistence.service.PostingService
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch
import java.time.LocalDate
import java.util.Currency

@WebMvcTest(ReportController::class)
@Import(FixedClockConfiguration::class)
class ReportControllerTest {
    @Autowired
    private lateinit var mvc: MockMvc

    @MockkBean
    private lateinit var balances: BalanceService

    @MockkBean
    private lateinit var postings: PostingService

    @MockkBean
    private lateinit var accounts: AccountService

    private val cash = WebFixtures.account("1000")
    private val sales = WebFixtures.account("4000", AccountType.INCOME)
    private val today = LocalDate.parse("2026-03-15")

    private fun trial(): TrialBalance {
        val usd = Currency.getInstance("USD")

        fun totals(
            d: String,
            c: String,
        ) = LineTotals(Money.of(d, "USD"), Money.of(c, "USD"), Money.of(d, "USD"), Money.of(c, "USD"))
        return TrialBalance.from(
            today,
            usd,
            listOf(AccountBalance(cash, today, totals("10", "0")), AccountBalance(sales, today, totals("0", "10"))),
        )
    }

    @Test
    fun `trial balance json defaults to today`() {
        every { balances.trialBalance(today, false) } returns trial()
        mvc.get("/api/v1/reports/trial-balance").andExpect {
            status { isOk() }
            jsonPath("$.balanced") { value(true) }
            jsonPath("$.rows[1].credit") { value("10.00") }
        }
    }

    @Test
    fun `trial balance csv streams rows and a total`() {
        every { balances.trialBalance(today, true) } returns trial()
        val async = mvc.get("/api/v1/reports/trial-balance.csv?includeZero=true").andReturn()
        val result = mvc.perform(asyncDispatch(async)).andReturn()
        result.response.contentType shouldBe "text/csv;charset=UTF-8"
        result.response.contentAsString shouldBe
            "code,name,type,debit,credit,native_balance,native_currency\r\n" +
            "1000,Account 1000,ASSET,10.00,0.00,10.00,USD\r\n" +
            "4000,Account 4000,INCOME,0.00,10.00,10.00,USD\r\n" +
            "TOTAL,,,10.00,10.00,,USD\r\n"
    }

    @Test
    fun `journal csv pages until every entry is written`() {
        val from = LocalDate.parse("2026-03-01")
        val entries = List(3) { WebFixtures.entry(cash, sales, "${it + 1}") }
        every { accounts.list() } returns listOf(cash, sales)
        every { postings.find(match { it.offset == 0L }) } returns EntryPage(entries.take(2), 3)
        every { postings.find(match { it.offset == 2L }) } returns EntryPage(entries.drop(2), 3)

        val async = mvc.get("/api/v1/reports/journal.csv?from=2026-03-01&to=2026-03-31").andReturn()
        val body =
            mvc
                .perform(asyncDispatch(async))
                .andReturn()
                .response.contentAsString
        body.lines().filter { it.isNotBlank() }.size shouldBe 7
        verify(exactly = 2) { postings.find(match { it.from == from }) }
    }
}
