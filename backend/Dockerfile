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

FROM eclipse-temurin:21-jre-alpine AS media-worker
RUN apk add --no-cache ffmpeg && addgroup -S landfall && adduser -S landfall -G landfall
WORKDIR /app
COPY --from=build /workspace/backend/target/*.jar /tmp/app.jar
RUN java -Djarmode=tools -jar /tmp/app.jar extract --destination /app/worker && \
    rm -f /tmp/app.jar && \
    mkdir -p /tmp/media-worker && \
    chown -R landfall:landfall /app /tmp/media-worker
USER landfall
ENTRYPOINT ["java", "-Xmx96m", "-cp", "/app/worker/app.jar:/app/worker/lib/*", "com.landfall.worker.MediaWorkerMain"]

FROM eclipse-temurin:21-jre-alpine AS api
RUN addgroup -S landfall && adduser -S landfall -G landfall
WORKDIR /app
COPY --from=build /workspace/backend/target/*.jar /app/app.jar
USER landfall
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
