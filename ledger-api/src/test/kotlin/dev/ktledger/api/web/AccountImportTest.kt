package dev.ktledger.api.web

import com.ninjasquad.springmockk.MockkBean
import dev.ktledger.domain.account.AccountCode
import dev.ktledger.domain.account.AccountType
import dev.ktledger.persistence.service.AccountService
import dev.ktledger.persistence.service.BalanceService
import dev.ktledger.persistence.service.ChartRow
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post

@WebMvcTest(AccountController::class)
@Import(FixedClockConfiguration::class)
class AccountImportTest {
    @Autowired
    private lateinit var mvc: MockMvc

    @MockkBean
    private lateinit var accounts: AccountService

    @MockkBean
    lateinit var balances: BalanceService

    private fun import(csv: String) =
        mvc.post("/api/v1/accounts/import") {
            contentType =
                org.springframework.http.MediaType
                    .parseMediaType("text/csv")
            content = csv
        }

    @Test
    fun `parses rows into chart rows`() {
        val rows = slot<List<ChartRow>>()
        every { accounts.importChart(capture(rows)) } answers { rows.captured.map { WebFixtures.account(it.code.value, it.type) } }

        import("code,name,type,currency,parent_code\n1000,Cash,asset,USD,\n1010,\"Bank, main\",ASSET,EUR,1000\n").andExpect {
            status { isCreated() }
            jsonPath("$.length()") { value(2) }
        }
        rows.captured[1].name shouldBe "Bank, main"
        rows.captured[1].parentCode shouldBe AccountCode("1000")
        rows.captured[0].type shouldBe AccountType.ASSET
        rows.captured[0].parentCode shouldBe null
    }

    @Test
    fun `rejects bad headers, column counts and types before touching the service`() {
        import("code,name\n1000,Cash\n").andExpect {
            status { isBadRequest() }
            jsonPath("$.detail") { value("CSV must start with the header code,name,type,currency,parent_code") }
        }
        import("code,name,type,currency,parent_code\n1000,Cash,ASSET\n").andExpect {
            status { isBadRequest() }
            jsonPath("$.detail") { value("row 1: expected 5 columns but found 3") }
        }
        import("code,name,type,currency,parent_code\n1000,Cash,ROCKET,USD,\n").andExpect {
            status { isBadRequest() }
            jsonPath("$.detail") { value("row 1: unknown account type 'ROCKET'") }
        }
        import("").andExpect { status { isBadRequest() } }
        verify(exactly = 0) { accounts.importChart(any()) }
    }
}
