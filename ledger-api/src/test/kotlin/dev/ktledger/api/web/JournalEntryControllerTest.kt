package dev.ktledger.api.web

import com.ninjasquad.springmockk.MockkBean
import dev.ktledger.domain.AccountId
import dev.ktledger.domain.EntryId
import dev.ktledger.domain.PeriodClosedException
import dev.ktledger.domain.UnbalancedEntryException
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.journal.JournalEntryDraft
import dev.ktledger.persistence.IdempotencyKeyReusedException
import dev.ktledger.persistence.repository.EntryPage
import dev.ktledger.persistence.repository.EntryQuery
import dev.ktledger.persistence.service.PostingResult
import dev.ktledger.persistence.service.PostingService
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
import java.math.BigDecimal
import java.time.LocalDate

@WebMvcTest(JournalEntryController::class)
@Import(FixedClockConfiguration::class)
class JournalEntryControllerTest {
    @Autowired
    private lateinit var mvc: MockMvc

    @MockkBean
    private lateinit var postings: PostingService

    private val cash = WebFixtures.account("1000")
    private val sales = WebFixtures.account("4000", AccountType.INCOME)

    private val body =
        """
        {"entryDate":"2026-03-10","description":"Sale","reference":"INV-7","lines":[
          {"accountId":"${cash.id}","side":"DEBIT","amount":"10.00","memo":"till"},
          {"accountId":"${sales.id}","side":"CREDIT","amount":10}
        ]}
        """.trimIndent()

    @Test
    fun `posts an entry and maps the request into a draft`() {
        val draft = slot<JournalEntryDraft>()
        val entry = WebFixtures.entry(cash, sales)
        every { postings.post(capture(draft), "abc") } returns PostingResult(entry, replayed = false)

        mvc
            .post("/api/v1/journal-entries") {
                contentType = MediaType.APPLICATION_JSON
                header("Idempotency-Key", "abc")
                content = body
            }.andExpect {
                status { isCreated() }
                header { string("Location", "http://localhost/api/v1/journal-entries/${entry.id}") }
                jsonPath("$.totalDebit.amount") { value("10.00") }
                jsonPath("$.lines[0].side") { value("DEBIT") }
                jsonPath("$.lines[0].fxRate") { value("1") }
            }
        draft.captured.lines[0].accountId shouldBe cash.id
        draft.captured.lines[0].memo shouldBe "till"
        draft.captured.lines[1]
            .amount
            .compareTo(BigDecimal.TEN) shouldBe 0
        draft.captured.lines[1].side shouldBe Side.CREDIT
        draft.captured.reference shouldBe "INV-7"
    }

    @Test
    fun `a replay answers 200 with a marker header`() {
        every { postings.post(any(), "abc") } returns PostingResult(WebFixtures.entry(cash, sales), replayed = true)
        mvc
            .post("/api/v1/journal-entries") {
                contentType = MediaType.APPLICATION_JSON
                header("Idempotency-Key", "abc")
                content = body
            }.andExpect {
                status { isOk() }
                header { string("Idempotent-Replayed", "true") }
            }
    }

    @Test
    fun `domain rule violations are 422 problems`() {
        every { postings.post(any(), null) } throws UnbalancedEntryException("10.00 USD", "9.00 USD")
        mvc
            .post("/api/v1/journal-entries") {
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.andExpect {
                status { isUnprocessableEntity() }
                jsonPath("$.code") { value("unbalanced-entry") }
            }

        every { postings.post(any(), "k") } throws IdempotencyKeyReusedException("k")
        mvc
            .post("/api/v1/journal-entries") {
                contentType = MediaType.APPLICATION_JSON
                header("Idempotency-Key", "k")
                content = body
            }.andExpect { status { isUnprocessableEntity() } }
    }

    @Test
    fun `request level validation runs before the service`() {
        mvc
            .post("/api/v1/journal-entries") {
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"entryDate":"2026-03-10","description":"","lines":[{"accountId":"${cash.id}","side":"DEBIT","amount":"-1"}]}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.violations.length()") { value(3) }
            }
    }

    @Test
    fun `lists entries with paging metadata`() {
        val entry = WebFixtures.entry(cash, sales)
        every { postings.find(EntryQuery(LocalDate.parse("2026-03-01"), null, AccountId(cash.id.value), 10, 20)) } returns
            EntryPage(listOf(entry), 21)
        mvc.get("/api/v1/journal-entries?from=2026-03-01&accountId=${cash.id}&limit=10&offset=20").andExpect {
            status { isOk() }
            jsonPath("$.total") { value(21) }
            jsonPath("$.items[0].id") { value(entry.id.toString()) }
            jsonPath("$.limit") { value(10) }
        }
    }

    @Test
    fun `reverse accepts an optional body`() {
        val entry = WebFixtures.entry(cash, sales)
        val reversal = entry.reversal(EntryId.random(), entry.entryDate, FixedClockConfiguration.NOW)
        every { postings.reverse(entry.id, null, null, null) } returns PostingResult(reversal, replayed = false)
        mvc.post("/api/v1/journal-entries/${entry.id}/reverse").andExpect {
            status { isCreated() }
            jsonPath("$.reversalOf") { value(entry.id.toString()) }
        }

        every { postings.reverse(entry.id, LocalDate.parse("2026-03-01"), "fix", null) } throws PeriodClosedException("2026-03")
        mvc
            .post("/api/v1/journal-entries/${entry.id}/reverse") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"entryDate":"2026-03-01","description":"fix"}"""
            }.andExpect { status { isUnprocessableEntity() } }
    }
}
