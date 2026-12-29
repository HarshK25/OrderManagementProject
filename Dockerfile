# ─────────────────────────────────────────────────────────────────────────────
# Backend Dockerfile for Heroku Container Stack (heroku.yml)
# Frontend is hosted separately on Cloudflare Workers (VITE_API_BASE_URL).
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

# Stage 2: Slim JRE runtime tuned for 512MB container (Heroku Basic dyno)
FROM eclipse-temurin:21-jre-alpine AS runtime
RUN addgroup -S appgroup && adduser -S appuser -G appgroup
WORKDIR /app

COPY --from=builder /backend/target/*.jar app.jar
RUN printf '#!/bin/sh\nexec java -Xms128m -Xmx240m -XX:MaxMetaspaceSize=120m -XX:ReservedCodeCacheSize=40m -XX:MaxDirectMemorySize=32m -Xss256k -XX:+UseSerialGC -Djava.security.egd=file:/dev/./urandom -Dspring.jmx.enabled=false -Dserver.port="${PORT:-8080}" -Dspring.profiles.active="${SPRING_PROFILES_ACTIVE:-prod}" -jar /app/app.jar\n' > /app/start.sh && \
    chmod +x /app/start.sh && \
    chown -R appuser:appgroup /app

USER appuser
EXPOSE 8080

CMD ["/app/start.sh"]
