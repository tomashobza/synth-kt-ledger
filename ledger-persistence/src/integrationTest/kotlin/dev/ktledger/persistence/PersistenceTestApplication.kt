package dev.ktledger.persistence

import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.testcontainers.containers.PostgreSQLContainer
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PersistenceConfiguration::class, PostgresTestConfiguration::class)
class PersistenceTestApplication

@TestConfiguration(proxyBeanMethods = false)
class PostgresTestConfiguration {
    @Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer<*> = PostgreSQLContainer("postgres:17-alpine")

    @Bean
    @Primary
    fun testClock(): TestClock = TestClock(Instant.parse("2026-03-15T12:00:00Z"))
}

/** Settable clock so period-close rules ("has the month ended?") are deterministic. */
class TestClock(
    @Volatile var now: Instant,
) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now
}
