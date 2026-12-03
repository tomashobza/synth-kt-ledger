# Runtime image for the boot jar built by `./gradlew :ledger-api:bootJar`
# (ledger-api/build/libs/kt-ledger.jar). The jar is unpacked into Spring Boot's
# layers so dependency layers stay cached between application rebuilds.
FROM eclipse-temurin:21-jre-alpine AS extract
WORKDIR /build
COPY ledger-api/build/libs/kt-ledger.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S ledger && adduser -S ledger -G ledger
WORKDIR /app
COPY --from=extract /build/extracted/dependencies/ ./
COPY --from=extract /build/extracted/spring-boot-loader/ ./
COPY --from=extract /build/extracted/snapshot-dependencies/ ./
COPY --from=extract /build/extracted/application/ ./
USER ledger
EXPOSE 9100
HEALTHCHECK --interval=10s --timeout=3s --start-period=30s \
  CMD wget -qO- http://localhost:9100/actuator/health/liveness || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "org.springframework.boot.loader.launch.JarLauncher"]
