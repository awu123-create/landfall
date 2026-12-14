FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /workspace/backend

ARG MVNW_REPOURL=""
ARG MAVEN_MIRROR_URL=""

COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw
COPY src src
RUN --mount=type=cache,target=/root/.m2 \
    if [ -n "$MAVEN_MIRROR_URL" ]; then \
      mkdir -p /root/.m2 && \
      printf '<settings><mirrors><mirror><id>central-mirror</id><url>%s</url><mirrorOf>central</mirrorOf></mirror></mirrors></settings>\n' "$MAVEN_MIRROR_URL" > /root/.m2/settings.xml; \
    else \
      rm -f /root/.m2/settings.xml; \
    fi && \
    MVNW_REPOURL="$MVNW_REPOURL" ./mvnw -B package -Dmaven.test.skip=true -Dspotless.check.skip=true -Dcheckstyle.skip=true \
    -Daether.connector.http.retryHandler.count=5

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S landfall && adduser -S landfall -G landfall
WORKDIR /app
COPY --from=build /workspace/backend/target/*.jar /app/app.jar
USER landfall
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
