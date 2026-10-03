FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

ARG SETTLEMENT_JAR=settlement-batch.jar
COPY build/libs/${SETTLEMENT_JAR} app.jar

ENV SPRING_PROFILES_ACTIVE=prod

ENTRYPOINT ["java", "-jar", "app.jar"]
