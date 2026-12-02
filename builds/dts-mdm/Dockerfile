# syntax=docker/dockerfile:1
ARG RUNTIME_BASE_IMAGE=eclipse-temurin:21-jre
# ---------- build stage ----------
# Build stage uses Maven 3.9.9 with Temurin JDK 21 (cross-platform x86_64 / arm64)
FROM maven:3.9.9-eclipse-temurin-21 AS build
ENV JAVA_HOME=/opt/java/openjdk \
    PATH="/opt/java/openjdk/bin:${PATH}"

ARG UBUNTU_PORTS_MIRROR=https://mirrors.aliyun.com/ubuntu-ports
ARG UBUNTU_ARCHIVE_MIRROR=https://mirrors.aliyun.com/ubuntu
RUN set -eux; \
    ARCH=$(dpkg --print-architecture); \
    case "$ARCH" in \
      arm*|aarch64) MIRROR="${UBUNTU_PORTS_MIRROR}";; \
      *) MIRROR="${UBUNTU_ARCHIVE_MIRROR}";; \
    esac; \
    MIRROR="${MIRROR%/}"; \
    printf '%s\n' \
      "Types: deb" \
      "URIs: ${MIRROR}/" \
      "Suites: noble noble-updates noble-backports" \
      "Components: main universe restricted multiverse" \
      "Trusted: yes" \
      "" \
      "Types: deb" \
      "URIs: ${MIRROR}/" \
      "Suites: noble-security" \
      "Components: main universe restricted multiverse" \
      "Trusted: yes" \
      > /etc/apt/sources.list.d/ubuntu.sources; \
    cat /etc/apt/sources.list.d/ubuntu.sources
RUN printf '%s\n' \
      'APT::Get::AllowUnauthenticated "true";' \
      'Acquire::AllowInsecureRepositories "true";' \
      'Acquire::AllowDowngradeToInsecureRepositories "true";' \
      'Acquire::https::Verify-Peer "false";' \
      'Acquire::https::Verify-Host "false";' \
      > /etc/apt/apt.conf.d/99allow-insecure
ARG MAVEN_MIRROR_URL=https://maven.aliyun.com/repository/public
ARG DEBIAN_FRONTEND=noninteractive
ARG ENABLE_MAVEN_BUILD=false

RUN apt-get -o Acquire::AllowInsecureRepositories=true -o Acquire::AllowDowngradeToInsecureRepositories=true update || true && \
    apt-get install -y --no-install-recommends --allow-unauthenticated ca-certificates && \
    rm -rf /var/lib/apt/lists/*
WORKDIR /workspace
COPY . .
RUN set -eu; \
    if [ -f pom.xml ] && [ -d dts-mdm ] && [ -d dts-common ]; then \
        echo "pom.xml" > /workspace/.build-pom; \
    elif [ -f source/pom.xml ] && [ -d source/dts-mdm ] && [ -d source/dts-common ]; then \
        for module in dts-common dts-mdm; do \
            if [ -d "source/${module}" ] && [ ! -e "${module}" ]; then \
                ln -s "source/${module}" "${module}"; \
            fi; \
        done; \
        echo "source/pom.xml" > /workspace/.build-pom; \
    else \
        echo >&2 "Missing source modules. Run build with repository root as context, e.g.:"; \
        echo >&2 "  docker build -f builds/dts-mdm/Dockerfile ."; \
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
      if grep -q '<module>dts-mdm</module>' "$BUILD_POM"; then \
        mvn -s /root/.m2/settings.xml -q -DskipTests -f "$BUILD_POM" -pl dts-mdm -am package; \
      else \
        mvn -s /root/.m2/settings.xml -q -DskipTests -f dts-common/pom.xml install; \
        mvn -s /root/.m2/settings.xml -q -DskipTests -f dts-mdm/pom.xml package; \
      fi; \
    else \
      # Offline/locked-down fallback: use prebuilt jar from builds/dts-mdm/
      echo "Skipping Maven build; using prebuilt jar from /workspace/builds/dts-mdm"; \
      mkdir -p /workspace/dts-mdm/target; \
      test -f /workspace/builds/dts-mdm/dts-mdm.jar; \
      cp /workspace/builds/dts-mdm/dts-mdm.jar /workspace/dts-mdm/target/dts-mdm-prebuilt.jar; \
    fi

# Normalize artifact name to a deterministic jar path for the runtime stage
RUN set -eux; \
    mkdir -p /workspace/dist; \
    if [ -f /workspace/dts-mdm/target/dts-mdm-prebuilt.jar ]; then \
      cp /workspace/dts-mdm/target/dts-mdm-prebuilt.jar /workspace/dist/app.jar; \
    else \
      JAR=$(find /workspace/dts-mdm/target -maxdepth 1 -type f -name '*.jar' ! -name '*.original' | head -n 1); \
      test -n "${JAR:-}"; \
      cp "$JAR" /workspace/dist/app.jar; \
    fi

# ---------- runtime stage ----------
# Runtime stage uses Temurin JRE 21 with non-root user and active /management/health check
FROM ${RUNTIME_BASE_IMAGE} AS runtime
ARG UBUNTU_PORTS_MIRROR=https://mirrors.aliyun.com/ubuntu-ports
ARG UBUNTU_ARCHIVE_MIRROR=https://mirrors.aliyun.com/ubuntu
RUN set -eux; \
    ARCH=$(dpkg --print-architecture); \
    case "$ARCH" in \
      arm*|aarch64) MIRROR="${UBUNTU_PORTS_MIRROR}";; \
      *) MIRROR="${UBUNTU_ARCHIVE_MIRROR}";; \
    esac; \
    MIRROR="${MIRROR%/}"; \
    printf '%s\n' \
      "Types: deb" \
      "URIs: ${MIRROR}/" \
      "Suites: noble noble-updates noble-backports" \
      "Components: main universe restricted multiverse" \
      "Trusted: yes" \
      "" \
      "Types: deb" \
      "URIs: ${MIRROR}/" \
      "Suites: noble-security" \
      "Components: main universe restricted multiverse" \
      "Trusted: yes" \
      > /etc/apt/sources.list.d/ubuntu.sources
RUN printf '%s\n' \
      'APT::Get::AllowUnauthenticated "true";' \
      'Acquire::AllowInsecureRepositories "true";' \
      'Acquire::AllowDowngradeToInsecureRepositories "true";' \
      'Acquire::https::Verify-Peer "false";' \
      'Acquire::https::Verify-Host "false";' \
      > /etc/apt/apt.conf.d/99allow-insecure
ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    DEBIAN_FRONTEND=noninteractive \
    JAVA_OPTS="-Djava.security.egd=file:/dev/./urandom -XX:MaxRAMPercentage=75.0 -Duser.timezone=Asia/Shanghai"
RUN set -eux; \
    apt-get -o Acquire::AllowInsecureRepositories=true -o Acquire::AllowDowngradeToInsecureRepositories=true update || true; \
    apt-get install -y --no-install-recommends tzdata ca-certificates curl; \
    cp /usr/share/zoneinfo/$TZ /etc/localtime; \
    echo $TZ > /etc/timezone; \
    rm -rf /var/lib/apt/lists/*; \
    groupadd --system --gid 10001 dts; \
    useradd --system --uid 10001 --gid dts --no-create-home --shell /sbin/nologin dts; \
    mkdir -p /app /logs/dts-mdm; \
    chown -R dts:dts /app /logs/dts-mdm

WORKDIR /app
COPY --from=build --chown=dts:dts /workspace/dist/app.jar /app/app.jar
RUN chmod 0644 /app/app.jar

USER dts:dts
EXPOSE 8089
HEALTHCHECK --interval=10s --timeout=5s --start-period=60s --retries=6 \
    CMD curl -fsS http://127.0.0.1:8089/management/health >/dev/null || exit 1
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
