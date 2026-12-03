package dev.ktledger.persistence

import dev.ktledger.domain.AccountNotPostableException
import dev.ktledger.domain.EntryAlreadyReversedException
import dev.ktledger.domain.EntryId
import dev.ktledger.domain.EntryNotFoundException
import dev.ktledger.domain.FxRateNotFoundException
import dev.ktledger.domain.PeriodClosedException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.fx.FxRate
import dev.ktledger.domain.money.Money
import dev.ktledger.persistence.repository.EntryQuery
import dev.ktledger.persistence.service.FxRateService
import dev.ktledger.persistence.service.PeriodService
import dev.ktledger.persistence.service.PostingService
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.util.Currency
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PostingServiceIT : IntegrationTestSupport() {
    @Autowired
    private lateinit var postingService: PostingService

    @Autowired
    private lateinit var fxRateService: FxRateService

    @Autowired
    private lateinit var periodService: PeriodService

    private fun eurRate(rate: String = "1.10") =
        fxRateService.upsert(
            listOf(FxRate(Currency.getInstance("EUR"), Currency.getInstance("USD"), BigDecimal(rate), LocalDate.parse("2026-01-01"))),
        )

    @Test
    fun `posts and reloads a multi currency entry`() {
        eurRate()
        val eurBank = account("1010", AccountType.ASSET, "EUR")
        val sales = account("4000", AccountType.INCOME)
        val result = postingService.post(draft("2026-03-10", debit(eurBank, "100.00"), credit(sales, "110.00")))

        result.replayed shouldBe false
        val loaded = postingService.get(result.entry.id)
        loaded shouldBe result.entry
        loaded.lines[0].amount shouldBe Money.of("100", "EUR")
        loaded.lines[0].functionalAmount shouldBe Money.of("110", "USD")
        loaded.lines[0].fxRate.compareTo(BigDecimal("1.1")) shouldBe 0
    }

    @Test
    fun `fails cleanly without an FX rate and writes nothing`() {
        val eurBank = account("1010", AccountType.ASSET, "EUR")
        val sales = account("4000", AccountType.INCOME)
        shouldThrow<FxRateNotFoundException> { postingService.post(draft("2026-03-10", debit(eurBank, "1"), credit(sales, "1.1"))) }
        postingService.find(EntryQuery()).total shouldBe 0
    }

    @Test
    fun `replays a request with the same idempotency key`() {
        val cash = account("1000", AccountType.ASSET)
        val sales = account("4000", AccountType.INCOME)
        val request = draft("2026-03-10", debit(cash, "5"), credit(sales, "5"))
        val first = postingService.post(request, "key-1")
        val second = postingService.post(request.copy(lines = request.lines.map { it.copy(amount = BigDecimal("5.000")) }), "key-1")
        second.replayed shouldBe true
        second.entry shouldBe first.entry
        postingService.find(EntryQuery()).total shouldBe 1
    }

    @Test
    fun `rejects a reused idempotency key with a different payload`() {
        val cash = account("1000", AccountType.ASSET)
        val sales = account("4000", AccountType.INCOME)
        postingService.post(draft("2026-03-10", debit(cash, "5"), credit(sales, "5")), "key-1")
        shouldThrow<IdempotencyKeyReusedException> {
            postingService.post(
                draft("2026-03-10", debit(cash, "6"), credit(sales, "6")),
                "key-1",
            )
        }
        shouldThrow<ValidationException> { postingService.post(draft("2026-03-10", debit(cash, "6"), credit(sales, "6")), " ") }
    }

    @Test
    fun `failed postings do not burn the idempotency key`() {
        val cash = account("1000", AccountType.ASSET)
        val sales = account("4000", AccountType.INCOME)
        shouldThrow<ValidationException> { postingService.post(draft("2026-03-10", debit(cash, "5"), debit(sales, "5")), "key-1") }
        postingService.post(draft("2026-03-10", debit(cash, "5"), credit(sales, "5")), "key-1").replayed shouldBe false
    }

    @Test
    fun `concurrent requests with one idempotency key create exactly one entry`() {
        val cash = account("1000", AccountType.ASSET)
        val sales = account("4000", AccountType.INCOME)
        val request = draft("2026-03-10", debit(cash, "5"), credit(sales, "5"))
        val threads = 8
        val barrier = CyclicBarrier(threads)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val results =
                pool
                    .invokeAll(List(threads) { Callable { barrier.await().let { postingService.post(request, "race") } } })
                    .map { it.get(30, TimeUnit.SECONDS) }
            results.map { it.entry.id }.toSet() shouldHaveSize 1
            results.count { !it.replayed } shouldBe 1
        } finally {
            pool.shutdownNow()
        }
        postingService.find(EntryQuery()).total shouldBe 1
    }

    @Test
    fun `closed accounts and closed periods reject postings`() {
        val cash = account("1000", AccountType.ASSET)
        val sales = account("4000", AccountType.INCOME)
        val unused = account("1100", AccountType.ASSET)
        account("3900", AccountType.EQUITY)
        accountService.close(unused.id, null)
        shouldThrow<AccountNotPostableException> { postingService.post(draft("2026-03-10", debit(unused, "1"), credit(sales, "1"))) }

        periodService.close(YearMonth.of(2026, 2))
        shouldThrow<PeriodClosedException> { postingService.post(draft("2026-02-27", debit(cash, "1"), credit(sales, "1"))) }
        shouldThrow<PeriodClosedException> { postingService.post(draft("2025-11-30", debit(cash, "1"), credit(sales, "1"))) }
        postingService.post(draft("2026-03-01", debit(cash, "1"), credit(sales, "1"))).replayed shouldBe false
    }

    @Test
    fun `reverses an entry exactly once`() {
        val cash = account("1000", AccountType.ASSET)
        val sales = account("4000", AccountType.INCOME)
        val original = postingService.post(draft("2026-03-10", debit(cash, "5"), credit(sales, "5"))).entry

        val reversal = postingService.reverse(original.id, LocalDate.parse("2026-03-12"), "Customer refund").entry
        reversal.reversalOf shouldBe original.id
        reversal.description shouldBe "Customer refund"
        reversal.lines.map { it.side } shouldContainExactly listOf(Side.CREDIT, Side.DEBIT)
        postingService.reversalOf(original.id) shouldBe reversal

        shouldThrow<EntryAlreadyReversedException> { postingService.reverse(original.id) }
        shouldThrow<ValidationException> { postingService.reverse(reversal.id) }
        shouldThrow<EntryNotFoundException> { postingService.reverse(EntryId.random()) }
    }

    @Test
    fun `reversal defaults to today and supports idempotency`() {
        val cash = account("1000", AccountType.ASSET)
        val sales = account("4000", AccountType.INCOME)
        val original = postingService.post(draft("2026-03-10", debit(cash, "5"), credit(sales, "5"))).entry
        val first = postingService.reverse(original.id, idempotencyKey = "rev-1")
        first.entry.entryDate shouldBe LocalDate.parse("2026-03-15")
        postingService.reverse(original.id, idempotencyKey = "rev-1").replayed shouldBe true
    }

    @Test
    fun `finds entries by date range and account with paging`() {
        val cash = account("1000", AccountType.ASSET)
        val bank = account("1010", AccountType.ASSET)
        val sales = account("4000", AccountType.INCOME)
        for (day in 1..9) postingService.post(draft("2026-03-0$day", debit(cash, "$day"), credit(sales, "$day")))
        postingService.post(draft("2026-03-05", debit(bank, "100"), credit(sales, "100")))

        val page = postingService.find(EntryQuery(from = LocalDate.parse("2026-03-03"), to = LocalDate.parse("2026-03-07"), limit = 3))
        page.total shouldBe 6
        page.entries.map { it.entryDate.dayOfMonth } shouldContainExactly listOf(3, 4, 5)
        postingService
            .find(EntryQuery(accountId = bank.id))
            .entries
            .single()
            .lines[0]
            .accountId shouldBe bank.id
        postingService.find(EntryQuery(limit = 4, offset = 8)).entries shouldHaveSize 2

        shouldThrow<ValidationException> { postingService.find(EntryQuery(limit = 0)) }
        shouldThrow<ValidationException> { postingService.find(EntryQuery(offset = -1)) }
        shouldThrow<ValidationException> {
            postingService.find(EntryQuery(from = LocalDate.parse("2026-03-07"), to = LocalDate.parse("2026-03-03")))
        }
    }
}
