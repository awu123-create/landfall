FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /workspace/backend

COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw
COPY src src
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B package -Dmaven.test.skip=true -Dspotless.check.skip=true -Dcheckstyle.skip=true \
    -Daether.connector.http.retryHandler.count=5

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S landfall && adduser -S landfall -G landfall
WORKDIR /app
COPY --from=build /workspace/backend/target/*.jar /app/app.jar
USER landfall
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
