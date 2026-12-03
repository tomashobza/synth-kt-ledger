import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    id("ledger.kotlin-conventions")
    `jvm-test-suite`
}

val libs = the<VersionCatalogsExtension>().named("libs")

testing {
    suites {
        register<JvmTestSuite>("integrationTest") {
            useJUnitJupiter()
            dependencies {
                implementation(project())
                implementation(libs.findLibrary("spring-boot-starter-test").get())
                implementation(libs.findLibrary("spring-boot-testcontainers").get())
                implementation(libs.findLibrary("testcontainers-postgresql").get())
                implementation(libs.findLibrary("testcontainers-junit").get())
            }
            targets.all {
                testTask.configure {
                    shouldRunAfter(tasks.named("test"))
                    // note: Testcontainers needs a Docker daemon; DOCKER_HOST / ~/.testcontainers.properties decide which
                    systemProperty("spring.profiles.active", "integration")
                }
            }
        }
    }
}

configurations.named("integrationTestImplementation") {
    extendsFrom(configurations.implementation.get(), configurations.testImplementation.get())
}
configurations.named("integrationTestRuntimeOnly") {
    extendsFrom(configurations.runtimeOnly.get(), configurations.testRuntimeOnly.get())
}

tasks.named("check") {
    dependsOn(testing.suites.named("integrationTest"))
}
