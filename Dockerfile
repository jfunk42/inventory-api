FROM maven:3.9.9-eclipse-temurin-17-alpine AS build
WORKDIR /app
COPY pom.xml .
COPY src src
COPY migrations migrations
RUN mvn -B -ntp package

FROM eclipse-temurin:17-jre-alpine
RUN addgroup -S inventory && adduser -S -G inventory -h /app inventory
WORKDIR /app
COPY --from=build --chown=inventory:inventory /app/target/inventory-api-1.0.0.jar app.jar
USER inventory
ENV PORT=8080 DATABASE_MODE=d1
EXPOSE 8080
CMD ["java", "-XX:MaxRAMPercentage=70", "-jar", "app.jar"]
