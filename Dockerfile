FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn dependency:go-offline -B -ntp
COPY src ./src
RUN mvn package -DskipTests -B -ntp

FROM eclipse-temurin:17-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 app && useradd --uid 10001 --gid app --no-create-home app \
    && mkdir -p /app/data /app/backups && chown -R app:app /app && chmod 0700 /app/data /app/backups
WORKDIR /app
COPY --from=build /app/target/mapa-personal-1.0.0.jar /app/app.jar
USER 10001:10001
ENV BIND_ADDRESS=0.0.0.0 PORT=8082 BACKUP_CONTROL_SOCKET=/tmp/entre-sitios/control.sock
EXPOSE 8082
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 CMD curl --fail --silent http://127.0.0.1:8082/api/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
