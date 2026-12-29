# ─────────────────────────────────────────────────────────────────────────────
# Backend Dockerfile for Heroku Container Stack (heroku.yml)
# Frontend is hosted separately on Cloudflare Pages (VITE_API_BASE_URL).
# ─────────────────────────────────────────────────────────────────────────────

# Stage 1: Build Spring Boot JAR (Maven + JDK 21)
FROM eclipse-temurin:21-jdk-alpine AS builder
WORKDIR /backend
COPY backend/pom.xml .
COPY backend/.mvn/ .mvn/
COPY backend/mvnw .
RUN chmod +x mvnw && ./mvnw dependency:go-offline -q

COPY backend/src/ src/
RUN ./mvnw package -DskipTests -q

# Stage 2: Slim JRE runtime (respects Heroku dynamic $PORT)
FROM eclipse-temurin:21-jre-alpine AS runtime
RUN addgroup -S appgroup && adduser -S appuser -G appgroup
WORKDIR /app

COPY --from=builder /backend/target/*.jar app.jar
RUN chown appuser:appgroup app.jar

USER appuser
ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -Djava.security.egd=file:/dev/./urandom"
EXPOSE 8080

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -Dserver.port=${PORT:-8080} -Dspring.profiles.active=${SPRING_PROFILES_ACTIVE:-prod} -jar app.jar"]
