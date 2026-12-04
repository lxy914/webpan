# ---------- Stage 1: build frontend ----------
FROM node:22-alpine AS frontend
WORKDIR /app/frontend
COPY frontend/package*.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
# vite.config.js outputs to ../src/main/resources/static
RUN npm run build

# ---------- Stage 2: build backend ----------
FROM maven:3.9-eclipse-temurin-21 AS backend
WORKDIR /app
COPY pom.xml ./
RUN mvn -B -q dependency:go-offline
COPY src ./src
COPY --from=frontend /app/src/main/resources/static ./src/main/resources/static
RUN mvn -B -DskipTests package

# ---------- Stage 3: runtime ----------
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=backend /app/target/webpan-*.jar app.jar
ENV WEBPAN_DATA_DIR=/data
VOLUME ["/data"]
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
