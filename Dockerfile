# ---- Build stage ----
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build

COPY pom.xml .
COPY src ./src

RUN mvn -B -DskipTests package

# ---- Runtime stage ----
FROM eclipse-temurin:17-jre-jammy
WORKDIR /app

RUN mkdir -p /app/uploads
COPY --from=build /build/target/helperr-backend.jar /app/helperr-backend.jar

ENV PORT=3001
ENV UPLOADS_DIR=/app/uploads
ENV TZ=Asia/Kolkata

EXPOSE 3001

CMD ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/helperr-backend.jar"]
