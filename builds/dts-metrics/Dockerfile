ARG RUNTIME_BASE_IMAGE=eclipse-temurin:21-jre
# syntax=docker/dockerfile:1

FROM maven:3.9.9-eclipse-temurin-21 AS build
ENV JAVA_HOME=/opt/java/openjdk \
    PATH="/opt/java/openjdk/bin:${PATH}"

ARG MAVEN_MIRROR_URL=https://maven.aliyun.com/repository/public
ARG ENABLE_MAVEN_BUILD=false

WORKDIR /workspace
COPY . .
RUN set -eu; \
    if [ -f pom.xml ] && [ -d dts-metrics ]; then \
        echo "pom.xml" > /workspace/.build-pom; \
    elif [ -f source/pom.xml ] && [ -d source/dts-metrics ]; then \
        for module in dts-metrics; do \
            if [ -d "source/${module}" ] && [ ! -e "${module}" ]; then \
                ln -s "source/${module}" "${module}"; \
            fi; \
        done; \
        echo "source/pom.xml" > /workspace/.build-pom; \
    else \
        echo >&2 "Missing source modules. Run build with repository root as context, e.g.:"; \
        echo >&2 "  docker build -f builds/dts-metrics/Dockerfile ."; \
        exit 1; \
    fi
RUN mkdir -p /root/.m2 && \
    printf '%s\n' \
      '<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="http://maven.apache.org/SETTINGS/1.0.0 https://maven.apache.org/xsd/settings-1.0.0.xsd">' \
      '  <mirrors>' \
      '    <mirror>' \
      '      <id>mirror-default</id>' \
      '      <mirrorOf>*</mirrorOf>' \
      '      <url>__MIRROR_URL__</url>' \
      '    </mirror>' \
      '  </mirrors>' \
      '</settings>' > /root/.m2/settings.xml
RUN set -eux; \
    BUILD_POM=$(cat /workspace/.build-pom); \
    if [ "${ENABLE_MAVEN_BUILD}" = "true" ]; then \
      sed -i "s|__MIRROR_URL__|${MAVEN_MIRROR_URL}|g" /root/.m2/settings.xml; \
      mvn -s /root/.m2/settings.xml -q -DskipTests -f "$BUILD_POM" -pl dts-metrics -am package; \
    else \
      echo "Skipping Maven build; using prebuilt jar from /workspace/builds/dts-metrics"; \
      mkdir -p /workspace/dts-metrics/target; \
      test -f /workspace/builds/dts-metrics/dts-metrics.jar; \
      cp /workspace/builds/dts-metrics/dts-metrics.jar /workspace/dts-metrics/target/dts-metrics-prebuilt.jar; \
    fi
RUN set -eux; \
    mkdir -p /workspace/dist; \
    if [ -f /workspace/dts-metrics/target/dts-metrics-prebuilt.jar ]; then \
      cp /workspace/dts-metrics/target/dts-metrics-prebuilt.jar /workspace/dist/app.jar; \
    else \
      JAR=$(find /workspace/dts-metrics/target -maxdepth 1 -type f -name '*.jar' ! -name '*.original' | head -n 1); \
      test -n "${JAR:-}"; \
      cp "$JAR" /workspace/dist/app.jar; \
    fi

FROM ${RUNTIME_BASE_IMAGE} AS runtime
ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    JAVA_OPTS="-Djava.security.egd=file:/dev/./urandom -XX:MaxRAMPercentage=75.0"
WORKDIR /app
COPY --from=build /workspace/dist/app.jar /app/app.jar
RUN chmod 0644 /app/app.jar
EXPOSE 8084
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
