plugins {
    id("ledger.integration-test")
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
}

description = "REST API for the ledger service"

dependencies {
    implementation(project(":ledger-persistence"))
    implementation(libs.spring.boot.starter.web)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.jackson.datatype.jsr310)
    implementation(libs.kotlin.reflect)
    implementation(libs.springdoc.webmvc.ui)

    testImplementation(libs.spring.boot.starter.test) {
        exclude(module = "mockito-core")
    }
    testImplementation(libs.springmockk)
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("kt-ledger.jar")
}

springBoot {
    buildInfo {
        // note: a build timestamp would change the runtime classpath on every build and defeat the build cache for tests
        excludes.set(setOf("time"))
    }
}
