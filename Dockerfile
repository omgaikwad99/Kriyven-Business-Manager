# syntax=docker/dockerfile:1
# One image serves the PWA and the API (the PWA is bundled into Spring Boot's static resources).

FROM node:22-alpine AS web
WORKDIR /web
COPY web/package.json web/package-lock.json ./
RUN npm ci
COPY web/ ./
RUN npm run build

FROM eclipse-temurin:21-jdk AS api
WORKDIR /src
COPY docs/configuration-schema.md docs/configuration-schema.md
COPY api/gradlew api/settings.gradle api/build.gradle api/
COPY api/gradle api/gradle
RUN sed -i 's/\r$//' api/gradlew && chmod +x api/gradlew && cd api && ./gradlew --no-daemon --quiet dependencies > /dev/null
COPY api/src api/src
COPY --from=web /web/dist api/src/main/resources/static
RUN cd api && ./gradlew --no-daemon bootJar -x test

FROM eclipse-temurin:21-jre
RUN groupadd --system kriyven && useradd --system --gid kriyven --uid 10001 kriyven
WORKDIR /app
COPY --from=api /src/api/build/libs/kriyven-api.jar /app/kriyven-api.jar
USER kriyven
EXPOSE 8080
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -Duser.timezone=UTC"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/kriyven-api.jar"]
