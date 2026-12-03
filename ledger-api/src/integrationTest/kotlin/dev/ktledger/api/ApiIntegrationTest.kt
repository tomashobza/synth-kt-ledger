package dev.ktledger.api

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.web.client.RestClient
import org.testcontainers.containers.PostgreSQLContainer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@TestConfiguration(proxyBeanMethods = false)
class ApiTestConfiguration {
    @Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer<*> = PostgreSQLContainer("postgres:17-alpine")

    @Bean
    @Primary
    fun fixedClock(): Clock = Clock.fixed(Instant.parse("2026-03-15T12:00:00Z"), ZoneOffset.UTC)
}

data class ApiResponse(
    val status: Int,
    val headers: HttpHeaders,
    val body: String,
    private val mapper: ObjectMapper,
) {
    val json: JsonNode get() = mapper.readTree(body)
}

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ApiTestConfiguration::class)
abstract class ApiIntegrationTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    protected lateinit var mapper: ObjectMapper

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    private val client: RestClient by lazy {
        RestClient
            .builder()
            .baseUrl("http://localhost:$port")
            .requestFactory(JdkClientHttpRequestFactory())
            .defaultStatusHandler({ true }) { _, _ -> }
            .build()
    }

    @BeforeEach
    fun cleanDatabase() {
        jdbcTemplate.execute(
            "TRUNCATE idempotency_keys, accounting_periods, journal_lines, journal_entries, fx_rates, accounts RESTART IDENTITY CASCADE",
        )
    }

    protected fun call(
        method: HttpMethod,
        path: String,
        body: Any? = null,
        headers: Map<String, String> = emptyMap(),
    ): ApiResponse {
        val spec = client.method(method).uri(path).headers { h -> headers.forEach(h::set) }
        if (body != null) {
            if (HttpHeaders.CONTENT_TYPE !in headers) spec.contentType(MediaType.APPLICATION_JSON)
            spec.body(if (body is String) body else mapper.writeValueAsString(body))
        }
        return spec.exchange { _, response ->
            ApiResponse(response.statusCode.value(), response.headers, response.bodyTo(String::class.java) ?: "", mapper)
        }!!
    }

    protected fun get(path: String) = call(HttpMethod.GET, path)

    protected fun post(
        path: String,
        body: Any? = null,
        headers: Map<String, String> = emptyMap(),
    ) = call(HttpMethod.POST, path, body, headers)

    protected fun createAccount(
        code: String,
        type: String,
        currency: String = "USD",
        name: String = "Account $code",
    ): String {
        val response = post("/api/v1/accounts", mapOf("code" to code, "name" to name, "type" to type, "currency" to currency))
        check(response.status == 201) { "account $code: ${response.body}" }
        return response.json["id"].asText()
    }

    protected fun entry(
        date: String,
        description: String,
        vararg lines: Triple<String, String, String>,
    ) = mapOf(
        "entryDate" to date,
        "description" to description,
        "lines" to lines.map { (account, side, amount) -> mapOf("accountId" to account, "side" to side, "amount" to amount) },
    )

    protected fun dr(
        account: String,
        amount: String,
    ) = Triple(account, "DEBIT", amount)

    protected fun cr(
        account: String,
        amount: String,
    ) = Triple(account, "CREDIT", amount)
}
