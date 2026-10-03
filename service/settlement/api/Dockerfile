FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

ARG SETTLEMENT_JAR=settlement-api.jar
COPY build/libs/${SETTLEMENT_JAR} app.jar

ENV SPRING_PROFILES_ACTIVE=prod

VOLUME /app/logs

EXPOSE 9002

ENTRYPOINT ["java", "-jar", "app.jar"]
