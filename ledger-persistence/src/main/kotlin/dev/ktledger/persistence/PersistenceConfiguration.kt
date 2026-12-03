package dev.ktledger.persistence

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import java.time.Clock
import java.time.Duration

@Configuration(proxyBeanMethods = false)
@ComponentScan
@EnableConfigurationProperties(LedgerProperties::class)
class PersistenceConfiguration {
    // note: Postgres timestamptz keeps microseconds; a micro-tick clock makes returned values equal re-read ones
    @Bean
    @ConditionalOnMissingBean
    fun clock(): Clock = Clock.tick(Clock.systemUTC(), Duration.ofNanos(NANOS_PER_MICRO))

    private companion object {
        const val NANOS_PER_MICRO = 1_000L
    }
}
