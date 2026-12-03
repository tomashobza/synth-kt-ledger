plugins {
    id("ledger.integration-test")
    alias(libs.plugins.kotlin.spring)
}

description = "Postgres persistence for the ledger (Spring JDBC + Flyway)"

dependencies {
    api(project(":ledger-domain"))
    api(libs.spring.boot.starter.jdbc)
    implementation(libs.flyway.core)
    implementation(libs.flyway.postgresql)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.kotlin.reflect)
    runtimeOnly(libs.postgresql)
}
