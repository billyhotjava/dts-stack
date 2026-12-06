#
# Online build image for dts-analytics (mirrors the general approach used by other modules):
# - Build inside Docker with Maven
# - Produce a runnable runtime image with the built Spring Boot fat jar
#
# Recommended build context: repository root
#   docker build -t dts-analytics:TAG -f builds/dts-analytics/Dockerfile .
#

ARG BUILD_IMAGE_MAVEN=maven:3.9.9-eclipse-temurin-21
ARG RUNTIME_BASE_IMAGE=eclipse-temurin:21-jre

FROM ${BUILD_IMAGE_MAVEN} AS build

WORKDIR /workspace
COPY . .

# Ensure we were built with the correct context so module paths resolve.
RUN set -eux; \
    if [ -f /workspace/pom.xml ] && [ -d /workspace/dts-analytics ]; then \
      echo "/workspace/pom.xml" > /workspace/.build-pom; \
    elif [ -f /workspace/source/pom.xml ] && [ -d /workspace/source/dts-analytics ]; then \
      if [ ! -e /workspace/dts-analytics ]; then \
        ln -s source/dts-analytics /workspace/dts-analytics; \
      fi; \
      echo "/workspace/source/pom.xml" > /workspace/.build-pom; \
    else \
      echo >&2 "Missing source modules. Run build with repository root as context, e.g.:"; \
      echo >&2 "  docker build -f builds/dts-analytics/Dockerfile ."; \
      exit 1; \
    fi; \
    test -f /workspace/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/filter/RequestIdFilter.java; \
    test -f /workspace/dts-analytics/src/main/java/com/yuzhi/dts/analytics/domain/AnalyticsUser.java; \
    test -f /workspace/dts-analytics/src/main/java/com/yuzhi/dts/analytics/repository/AnalyticsUserRepository.java

ARG MAVEN_ARGS="-B -e -DskipTests"
ARG ENABLE_MAVEN_BUILD=false
RUN set -eux; \
    BUILD_POM=$(cat /workspace/.build-pom); \
    PREBUILT_JAR="/workspace/builds/dts-analytics/dts-analytics.jar"; \
    USE_MAVEN="${ENABLE_MAVEN_BUILD}"; \
    if [ ! -f "${PREBUILT_JAR}" ]; then \
      echo "[build] Prebuilt jar missing at ${PREBUILT_JAR}; forcing Maven build"; \
      USE_MAVEN="true"; \
    fi; \
    if [ "${USE_MAVEN}" = "true" ]; then \
      echo "[build] Building dts-analytics via Maven"; \
      mvn ${MAVEN_ARGS} -f "${BUILD_POM}" -pl dts-analytics -am package; \
    else \
      echo "[build] Using prebuilt jar from ${PREBUILT_JAR}"; \
      mkdir -p /workspace/dts-analytics/target; \
      cp "${PREBUILT_JAR}" /workspace/dts-analytics/target/dts-analytics-prebuilt.jar; \
    fi

RUN set -eux; \
    mkdir -p /workspace/dist; \
    if [ -f /workspace/dts-analytics/target/dts-analytics-prebuilt.jar ]; then \
      cp /workspace/dts-analytics/target/dts-analytics-prebuilt.jar /workspace/dist/app.jar; \
    else \
      JAR="$(find /workspace/dts-analytics/target -maxdepth 1 -type f -name '*.jar' ! -name '*.original' | head -n 1)"; \
      test -n "${JAR:-}"; \
      cp "${JAR}" /workspace/dist/app.jar; \
    fi

# Defensive check: fail fast if the copied artifact is not dts-analytics.
RUN set -eux; \
    test -f /workspace/dist/app.jar; \
    grep -aFq "com/yuzhi/dts/analytics/DtsAnalyticsApp.class" /workspace/dist/app.jar; \
    if grep -aFq "com/yuzhi/dts/ingestion/DtsIngestionApp.class" /workspace/dist/app.jar; then \
      echo >&2 "[build] ERROR: detected ingestion main class inside dts-analytics artifact"; \
      exit 1; \
    fi

FROM ${RUNTIME_BASE_IMAGE} AS runtime

ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    DEBIAN_FRONTEND=noninteractive \
    JAVA_OPTS="-Djava.security.egd=file:/dev/./urandom -XX:MaxRAMPercentage=75.0 -Duser.timezone=Asia/Shanghai"

WORKDIR /app
RUN set -eux; \
    apt-get update; \
    apt-get install -y --no-install-recommends tzdata ca-certificates curl; \
    cp /usr/share/zoneinfo/$TZ /etc/localtime; \
    echo $TZ > /etc/timezone; \
    rm -rf /var/lib/apt/lists/*
COPY --from=build /workspace/dist/app.jar /app/app.jar
RUN chmod 0644 /app/app.jar
COPY source/dts-platform-webapp/public/assets/geojson/ /opt/dts/assets/geojson/
RUN chmod -R a+rX /opt/dts/assets/geojson
COPY builds/dts-analytics/docker-entrypoint.sh /docker-entrypoint.sh
RUN chmod 0755 /docker-entrypoint.sh

EXPOSE 3000
ENTRYPOINT ["/docker-entrypoint.sh"]
