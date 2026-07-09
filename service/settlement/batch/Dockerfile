FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

COPY build/libs/settlement-batch.jar app.jar

ENV SPRING_PROFILES_ACTIVE=prod

ENTRYPOINT ["java", "-jar", "app.jar"]
