# ─────────────────────────────────────────────────────────────────────────────
# Unified Full-Stack Dockerfile for Heroku Container Stack (heroku.yml)
# Builds React 18 SPA (frontend) + Spring Boot 3.3 API (backend) into one dyno.
# ─────────────────────────────────────────────────────────────────────────────

# Stage 1: Build React SPA
FROM node:20-alpine AS frontend-builder
WORKDIR /frontend
COPY frontend/package.json frontend/package-lock.json* ./
RUN npm install --no-audit
COPY frontend/ .
RUN npm run build

# Stage 2: Build Spring Boot JAR with bundled frontend static assets
FROM eclipse-temurin:21-jdk-alpine AS backend-builder
WORKDIR /backend
COPY backend/pom.xml .
COPY backend/.mvn/ .mvn/
COPY backend/mvnw .
RUN chmod +x mvnw && ./mvnw dependency:go-offline -q

COPY backend/src/ src/
COPY --from=frontend-builder /frontend/dist/ src/main/resources/static/
RUN ./mvnw package -DskipTests -q

# Stage 3: Slim runtime (respects Heroku dynamic $PORT)
FROM eclipse-temurin:21-jre-alpine AS runtime
RUN addgroup -S appgroup && adduser -S appuser -G appgroup
WORKDIR /app

COPY --from=backend-builder /backend/target/*.jar app.jar
RUN chown appuser:appgroup app.jar

USER appuser
ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -Djava.security.egd=file:/dev/./urandom"
EXPOSE 8080

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -Dserver.port=${PORT:-8080} -Dspring.profiles.active=${SPRING_PROFILES_ACTIVE:-prod} -jar app.jar"]
