package dev.ktledger.api

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod

class LedgerApiIT : ApiIntegrationTest() {
    @Test
    fun `full bookkeeping flow from chart of accounts to trial balance`() {
        val cash = createAccount("1000", "ASSET")
        val eurBank = createAccount("1010", "ASSET", "EUR")
        val capital = createAccount("3000", "EQUITY")
        createAccount("3900", "EQUITY", name = "Retained earnings")
        val sales = createAccount("4000", "INCOME")
        val rent = createAccount("5000", "EXPENSE")

        call(
            HttpMethod.PUT,
            "/api/v1/fx-rates",
            mapOf("rates" to listOf(mapOf("base" to "EUR", "quote" to "USD", "rate" to "1.10", "effectiveDate" to "2026-01-01"))),
        ).status shouldBe 200

        post("/api/v1/journal-entries", entry("2026-01-02", "Owner investment", dr(cash, "10000"), cr(capital, "10000"))).status shouldBe
            201
        val eurSale = post("/api/v1/journal-entries", entry("2026-02-10", "EU sale", dr(eurBank, "1000"), cr(sales, "1100")))
        eurSale.status shouldBe 201
        eurSale.json["lines"][0]["functionalAmount"]["amount"].asText() shouldBe "1100.00"
        post("/api/v1/journal-entries", entry("2026-02-20", "Office rent", dr(rent, "400"), cr(cash, "400"))).status shouldBe 201

        val balance = get("/api/v1/accounts/$cash/balance?asOf=2026-02-28")
        balance.json["balance"]["amount"].asText() shouldBe "9600.00"
        get("/api/v1/accounts/$eurBank/balance").json["balance"]["currency"].asText() shouldBe "EUR"

        val trial = get("/api/v1/reports/trial-balance?asOf=2026-02-28")
        trial.status shouldBe 200
        trial.json["balanced"].asBoolean() shouldBe true
        trial.json["totalDebit"].asText() shouldBe "11100.00"

        val statement = get("/api/v1/accounts/$cash/statement?from=2026-02-01&to=2026-02-28")
        statement.json["opening"].asText() shouldBe "10000.00"
        statement.json["closing"].asText() shouldBe "9600.00"

        post("/api/v1/periods/2026-01/close").status shouldBe 200
        val february = post("/api/v1/periods/2026-02/close")
        february.status shouldBe 200
        february.json["status"].asText() shouldBe "CLOSED"
        february.headers.eTag shouldBe "\"1\""

        get("/api/v1/accounts/$sales/balance?asOf=2026-02-28").json["balance"]["amount"].asText() shouldBe "0.00"
        val closed = post("/api/v1/journal-entries", entry("2026-02-27", "Late invoice", dr(cash, "1"), cr(sales, "1")))
        closed.status shouldBe 422
        closed.json["code"].asText() shouldBe "period-closed"
        closed.headers.contentType.toString() shouldBe "application/problem+json"

        get("/api/v1/periods").json.size() shouldBe 2
    }

    @Test
    fun `idempotency key replays and rejects payload changes`() {
        val cash = createAccount("1000", "ASSET")
        val sales = createAccount("4000", "INCOME")
        val request = entry("2026-03-01", "Sale", dr(cash, "25"), cr(sales, "25"))
        val key = mapOf("Idempotency-Key" to "order-42")

        val first = post("/api/v1/journal-entries", request, key)
        first.status shouldBe 201
        first.headers.location.toString() shouldContain first.json["id"].asText()
        val replay = post("/api/v1/journal-entries", request, key)
        replay.status shouldBe 200
        replay.headers.getFirst("Idempotent-Replayed") shouldBe "true"
        replay.json["id"] shouldBe first.json["id"]

        val changed = post("/api/v1/journal-entries", entry("2026-03-01", "Sale", dr(cash, "26"), cr(sales, "26")), key)
        changed.status shouldBe 422
        changed.json["code"].asText() shouldBe "idempotency-key-reused"
        get("/api/v1/journal-entries").json["total"].asInt() shouldBe 1
    }

    @Test
    fun `optimistic locking through ETag and If-Match`() {
        val cash = createAccount("1000", "ASSET")
        val etag = get("/api/v1/accounts/$cash").headers.eTag!!
        val renamed = call(HttpMethod.PATCH, "/api/v1/accounts/$cash", mapOf("name" to "Main cash"), mapOf("If-Match" to etag))
        renamed.status shouldBe 200
        renamed.headers.eTag shouldBe "\"1\""
        val stale = call(HttpMethod.PATCH, "/api/v1/accounts/$cash", mapOf("name" to "Stale"), mapOf("If-Match" to etag))
        stale.status shouldBe 409
        stale.json["code"].asText() shouldBe "version-conflict"
        get("/api/v1/accounts/by-code/1000").json["name"].asText() shouldBe "Main cash"
    }

    @Test
    fun `validation and rule errors are problem documents`() {
        val cash = createAccount("1000", "ASSET")
        val sales = createAccount("4000", "INCOME")
        val unbalanced = post("/api/v1/journal-entries", entry("2026-03-01", "Oops", dr(cash, "10"), cr(sales, "9")))
        unbalanced.status shouldBe 422
        unbalanced.json["type"].asText() shouldBe "https://kt-ledger.dev/problems/unbalanced-entry"

        val precision = post("/api/v1/journal-entries", entry("2026-03-01", "Too precise", dr(cash, "1.001"), cr(sales, "1.001")))
        precision.status shouldBe 400
        precision.json["violations"][0].asText() shouldContain "decimal places"

        val duplicate = post("/api/v1/accounts", mapOf("code" to "1000", "name" to "Again", "type" to "ASSET", "currency" to "USD"))
        duplicate.status shouldBe 409

        val badCode = post("/api/v1/accounts", mapOf("code" to "1", "name" to "Bad", "type" to "ASSET", "currency" to "USD"))
        badCode.status shouldBe 400

        val unknownCurrency = post("/api/v1/accounts", mapOf("code" to "1200", "name" to "Zed", "type" to "ASSET", "currency" to "ZZZ"))
        unknownCurrency.status shouldBe 400

        get("/api/v1/periods/2026-13").status shouldBe 400
        get("/api/v1/journal-entries?limit=0").status shouldBe 400
    }

    @Test
    fun `reversal through the API`() {
        val cash = createAccount("1000", "ASSET")
        val sales = createAccount("4000", "INCOME")
        val original = post("/api/v1/journal-entries", entry("2026-03-01", "Sale", dr(cash, "25"), cr(sales, "25"))).json["id"].asText()
        val reversal = post("/api/v1/journal-entries/$original/reverse", mapOf("description" to "Refund"))
        reversal.status shouldBe 201
        reversal.json["reversalOf"].asText() shouldBe original
        reversal.json["entryDate"].asText() shouldBe "2026-03-15"
        post("/api/v1/journal-entries/$original/reverse").status shouldBe 409
        get("/api/v1/accounts/$cash/balance").json["balance"]["amount"].asText() shouldBe "0.00"
    }

    @Test
    fun `fx quotes and stale lookups`() {
        call(
            HttpMethod.PUT,
            "/api/v1/fx-rates",
            mapOf(
                "rates" to
                    listOf(
                        mapOf("base" to "EUR", "quote" to "USD", "rate" to "1.10", "effectiveDate" to "2026-03-01"),
                        mapOf("base" to "GBP", "quote" to "USD", "rate" to "1.25", "effectiveDate" to "2026-03-01"),
                    ),
            ),
        ).status shouldBe 200
        val quote = get("/api/v1/fx-rates/quote?from=EUR&to=GBP&on=2026-03-10")
        quote.json["rate"].asText() shouldBe "0.88"
        quote.json["path"].map { it.asText() } shouldBe listOf("EUR", "USD", "GBP")
        get("/api/v1/fx-rates/quote?from=EUR&to=USD&on=2026-02-01").status shouldBe 422
        get("/api/v1/fx-rates?base=EUR").json.size() shouldBe 1
    }

    @Test
    fun `csv exports`() {
        val cash = createAccount("1000", "ASSET")
        val sales = createAccount("4000", "INCOME", name = "Sales, retail")
        post("/api/v1/journal-entries", entry("2026-03-01", "=HYPERLINK(\"evil\")", dr(cash, "25"), cr(sales, "25")))

        val trial = get("/api/v1/reports/trial-balance.csv?asOf=2026-03-31")
        trial.status shouldBe 200
        trial.headers.contentType.toString() shouldStartWith "text/csv"
        trial.headers.contentDisposition.filename shouldBe "trial-balance-2026-03-31.csv"
        trial.body.lines()[0] shouldBe "code,name,type,debit,credit,native_balance,native_currency\r".trimEnd('\r')
        trial.body shouldContain "4000,\"Sales, retail\",INCOME,0.00,25.00,25.00,USD"
        trial.body shouldContain "TOTAL,,,25.00,25.00,,USD"

        val journal = get("/api/v1/reports/journal.csv?from=2026-03-01&to=2026-03-31")
        journal.body
            .lines()
            .filter { it.isNotBlank() }
            .size shouldBe 3
        journal.body shouldContain "'=HYPERLINK"

        val statement = get("/api/v1/reports/accounts/$cash/statement.csv?from=2026-03-01&to=2026-03-31")
        statement.body shouldContain "2026-03-01,,Opening balance,,,0.00,"
        statement.body shouldContain "DEBIT,25.00,25.00"

        get("/api/v1/reports/journal.csv?from=2026-03-31&to=2026-03-01").status shouldBe 400
    }

    @Test
    fun `chart of accounts csv import is all or nothing`() {
        val csv = "code,name,type,currency,parent_code\r\n1000,Assets,ASSET,USD,\r\n1010,\"Cash, petty\",ASSET,USD,1000\r\n"
        val imported = call(HttpMethod.POST, "/api/v1/accounts/import", csv, mapOf("Content-Type" to "text/csv"))
        imported.status shouldBe 201
        imported.json[1]["parentId"] shouldBe imported.json[0]["id"]

        val broken = "code,name,type,currency,parent_code\n2000,Loans,LIABILITY,USD,\n2010,Bad,LIABILITY,USD,1000\n"
        val failed = call(HttpMethod.POST, "/api/v1/accounts/import", broken, mapOf("Content-Type" to "text/csv"))
        failed.status shouldBe 400
        failed.json["detail"].asText() shouldContain "row 2"
        get("/api/v1/accounts").json.size() shouldBe 2
    }

    @Test
    fun `operational endpoints`() {
        val health = get("/actuator/health")
        health.status shouldBe 200
        health.json["status"].asText() shouldBe "UP"
        health.json["components"]["db"]["status"].asText() shouldBe "UP"
        get("/actuator/health/readiness").status shouldBe 200

        val docs = get("/v3/api-docs")
        docs.status shouldBe 200
        docs.json["info"]["title"].asText() shouldBe "kt-ledger API"
        docs.json["paths"].has("/api/v1/journal-entries") shouldBe true
        get("/swagger-ui/index.html").status shouldBe 200
    }
}
