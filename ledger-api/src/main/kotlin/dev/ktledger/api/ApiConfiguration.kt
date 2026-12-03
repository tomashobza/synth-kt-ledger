package dev.ktledger.api

import dev.ktledger.persistence.PersistenceConfiguration
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.info.License
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import

// note: kept off the @SpringBootApplication class so @WebMvcTest slices do not pull in the JDBC layer
@Configuration(proxyBeanMethods = false)
@Import(PersistenceConfiguration::class)
class ApiConfiguration {
    @Bean
    fun openApi(): OpenAPI =
        OpenAPI().info(
            Info()
                .title("kt-ledger API")
                .description("Double-entry accounting ledger: accounts, journal entries, FX rates, balances and period close.")
                .version("v1")
                .license(License().name("MIT")),
        )
}
