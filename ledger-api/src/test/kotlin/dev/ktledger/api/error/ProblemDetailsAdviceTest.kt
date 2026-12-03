package dev.ktledger.api.error

import dev.ktledger.domain.AccountNotFoundException
import dev.ktledger.domain.PeriodClosedException
import dev.ktledger.domain.UnbalancedEntryException
import dev.ktledger.domain.ValidationException
import dev.ktledger.persistence.AccountCodeTakenException
import dev.ktledger.persistence.IdempotencyKeyReusedException
import dev.ktledger.persistence.VersionConflictException
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import java.net.URI

class ProblemDetailsAdviceTest {
    private val advice = ProblemDetailsAdvice()

    @Test
    fun `maps ledger errors to statuses and stable problem types`() {
        advice.handleLedger(AccountNotFoundException("x")).status shouldBe 404
        advice.handleLedger(UnbalancedEntryException("1", "2")).status shouldBe 422
        advice.handleLedger(PeriodClosedException("2026-01")).status shouldBe 422
        advice.handleLedger(AccountCodeTakenException("1000")).status shouldBe 409
        advice.handleLedger(VersionConflictException("Account", 1, 2)).status shouldBe 409
        advice.handleLedger(IdempotencyKeyReusedException("k")).status shouldBe 422

        val problem = advice.handleLedger(PeriodClosedException("2026-01"))
        problem.type shouldBe URI.create("https://kt-ledger.dev/problems/period-closed")
        problem.title shouldBe "Period closed"
        problem.properties?.get("code") shouldBe "period-closed"
    }

    @Test
    fun `validation problems list every violation`() {
        val problem = advice.handleLedger(ValidationException(listOf("a is bad", "b is bad")))
        problem.status shouldBe 400
        problem.properties?.get("violations") shouldBe listOf("a is bad", "b is bad")
    }

    @Test
    fun `unexpected errors do not leak details`() {
        val problem = advice.handleUnexpected(IllegalStateException("secret connection string"))
        problem.status shouldBe HttpStatus.INTERNAL_SERVER_ERROR.value()
        problem.detail shouldBe "An unexpected error occurred"
    }
}
