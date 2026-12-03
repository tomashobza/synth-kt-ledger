package dev.ktledger.api.web

import com.ninjasquad.springmockk.MockkBean
import dev.ktledger.domain.AccountId
import dev.ktledger.domain.AccountNotFoundException
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.balance.AccountBalance
import dev.ktledger.domain.balance.LineTotals
import dev.ktledger.domain.money.Money
import dev.ktledger.persistence.AccountCodeTakenException
import dev.ktledger.persistence.VersionConflictException
import dev.ktledger.persistence.repository.AccountFilter
import dev.ktledger.persistence.service.AccountService
import dev.ktledger.persistence.service.BalanceService
import dev.ktledger.persistence.service.NewAccount
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import java.time.LocalDate
import java.util.Currency
import java.util.UUID

@WebMvcTest(AccountController::class)
@Import(FixedClockConfiguration::class)
class AccountControllerTest {
    @Autowired
    private lateinit var mvc: MockMvc

    @MockkBean
    private lateinit var accounts: AccountService

    @MockkBean
    private lateinit var balances: BalanceService

    @Test
    fun `creates an account and returns location and ETag`() {
        val command = slot<NewAccount>()
        every { accounts.create(capture(command)) } answers { WebFixtures.account(command.captured.code.value) }

        mvc
            .post("/api/v1/accounts") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"code":"1000","name":"Cash","type":"ASSET","currency":"USD"}"""
            }.andExpect {
                status { isCreated() }
                header { exists("Location") }
                header { string("ETag", "\"0\"") }
                jsonPath("$.code") { value("1000") }
                jsonPath("$.normalSide") { value("DEBIT") }
            }
        command.captured.currency shouldBe Currency.getInstance("USD")
    }

    @Test
    fun `bean validation failures become a problem with violations`() {
        mvc
            .post("/api/v1/accounts") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"code":"","name":"","type":"ASSET","currency":"usd"}"""
            }.andExpect {
                status { isBadRequest() }
                content { contentType(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.code") { value("validation-failed") }
                jsonPath("$.violations.length()") { value(3) }
            }
    }

    @Test
    fun `unknown enum values and missing fields are malformed requests`() {
        mvc
            .post("/api/v1/accounts") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"code":"1000","name":"Cash","type":"ROCKET","currency":"USD"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("malformed-request") }
            }
        mvc
            .post("/api/v1/accounts") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"code":"1000"}"""
            }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `duplicate codes conflict`() {
        every { accounts.create(any()) } throws AccountCodeTakenException("1000")
        mvc
            .post("/api/v1/accounts") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"code":"1000","name":"Cash","type":"ASSET","currency":"USD"}"""
            }.andExpect {
                status { isConflict() }
                jsonPath("$.type") { value("https://kt-ledger.dev/problems/account-code-taken") }
            }
    }

    @Test
    fun `unknown account is a 404 problem`() {
        val id = UUID.randomUUID()
        every { accounts.get(AccountId(id)) } throws AccountNotFoundException(id.toString())
        mvc.get("/api/v1/accounts/$id").andExpect {
            status { isNotFound() }
            jsonPath("$.status") { value(404) }
            jsonPath("$.detail") { value("Account $id does not exist") }
        }
    }

    @Test
    fun `malformed path ids are rejected`() {
        mvc.get("/api/v1/accounts/not-a-uuid").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("invalid-parameter") }
        }
    }

    @Test
    fun `lists with filters`() {
        every { accounts.list(AccountFilter(type = AccountType.INCOME)) } returns listOf(WebFixtures.account("4000", AccountType.INCOME))
        mvc.get("/api/v1/accounts?type=INCOME").andExpect {
            status { isOk() }
            jsonPath("$[0].code") { value("4000") }
            jsonPath("$[0].normalSide") { value("CREDIT") }
        }
    }

    @Test
    fun `rename forwards If-Match and maps stale versions to 409`() {
        val account = WebFixtures.account()
        every { accounts.rename(account.id, "Petty cash", 3) } returns account.copy(name = "Petty cash", version = 4)
        mvc
            .patch("/api/v1/accounts/${account.id}") {
                contentType = MediaType.APPLICATION_JSON
                header("If-Match", "\"3\"")
                content = """{"name":"Petty cash"}"""
            }.andExpect {
                status { isOk() }
                header { string("ETag", "\"4\"") }
                jsonPath("$.name") { value("Petty cash") }
            }

        every { accounts.rename(account.id, "Other", 1) } throws VersionConflictException("Account 1000", 1, 4)
        mvc
            .patch("/api/v1/accounts/${account.id}") {
                contentType = MediaType.APPLICATION_JSON
                header("If-Match", "\"1\"")
                content = """{"name":"Other"}"""
            }.andExpect { status { isConflict() } }
    }

    @Test
    fun `close and reopen`() {
        val account = WebFixtures.account()
        every { accounts.close(account.id, null) } returns account.close(true, FixedClockConfiguration.NOW)
        every { accounts.reopen(account.id, 1) } returns account
        mvc.post("/api/v1/accounts/${account.id}/close").andExpect { jsonPath("$.status") { value("CLOSED") } }
        mvc
            .post(
                "/api/v1/accounts/${account.id}/reopen",
            ) { header("If-Match", "\"1\"") }
            .andExpect { jsonPath("$.status") { value("ACTIVE") } }
    }

    @Test
    fun `balance defaults to today and serialises money as strings`() {
        val account = WebFixtures.account()
        val usd = Currency.getInstance("USD")
        val totals = LineTotals(Money.of("15", "USD"), Money.of("5", "USD"), Money.of("15", "USD"), Money.of("5", "USD"))
        every { balances.balance(account.id, LocalDate.parse("2026-03-15")) } returns
            AccountBalance(account, LocalDate.parse("2026-03-15"), totals)
        mvc.get("/api/v1/accounts/${account.id}/balance").andExpect {
            status { isOk() }
            jsonPath("$.balance.amount") { value("10.00") }
            jsonPath("$.balance.currency") { value(usd.currencyCode) }
            jsonPath("$.asOf") { value("2026-03-15") }
        }
        verify { balances.balance(account.id, LocalDate.parse("2026-03-15")) }
    }

    @Test
    fun `invalid dates are rejected`() {
        mvc.get("/api/v1/accounts/${UUID.randomUUID()}/balance?asOf=2026-13-01").andExpect { status { isBadRequest() } }
    }
}
