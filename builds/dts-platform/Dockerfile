ARG RUNTIME_BASE_IMAGE=eclipse-temurin:21-jre
# ---------- build stage ----------
# Build stage uses Maven 3.9.9 with Temurin JDK 21
# Use official Maven with Temurin JDK 21 for cross-platform builds
# syntax=docker/dockerfile:1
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
    # Follow the base image release: noble sources on a newer base pull cross-release packages that fail to configure.
    . /etc/os-release; SUITE="${VERSION_CODENAME:-noble}"; \
    printf '%s\n' \
      "Types: deb" \
      "URIs: ${MIRROR}/" \
      "Suites: ${SUITE} ${SUITE}-updates ${SUITE}-backports" \
      "Components: main universe restricted multiverse" \
      "Trusted: yes" \
      "" \
      "Types: deb" \
      "URIs: ${MIRROR}/" \
      "Suites: ${SUITE}-security" \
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
    if [ -f pom.xml ] && [ -d dts-platform ] && [ -d dts-common ]; then \
        echo "pom.xml" > /workspace/.build-pom; \
    elif [ -f source/pom.xml ] && [ -d source/dts-platform ] && [ -d source/dts-common ]; then \
        for module in dts-common dts-platform dts-admin; do \
            if [ -d "source/${module}" ] && [ ! -e "${module}" ]; then \
                ln -s "source/${module}" "${module}"; \
            fi; \
        done; \
        echo "source/pom.xml" > /workspace/.build-pom; \
    else \
        echo >&2 "Missing source modules. Run build with repository root as context, e.g.:"; \
        echo >&2 "  docker build -f builds/dts-platform/Dockerfile ."; \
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
      mvn -s /root/.m2/settings.xml -q -DskipTests -f "$BUILD_POM" -pl dts-platform -am clean package; \
    else \
      # Offline/locked-down fallback: use prebuilt jar from builds/
      echo "Skipping Maven build; using prebuilt jar from /workspace/builds/dts-platform"; \
      mkdir -p /workspace/dts-platform/target; \
      test -f /workspace/builds/dts-platform/dts-platform.jar; \
      cp /workspace/builds/dts-platform/dts-platform.jar /workspace/dts-platform/target/dts-platform-prebuilt.jar; \
    fi

# Normalize artifact name to a deterministic jar path for the runtime stage
RUN set -eux; \
    mkdir -p /workspace/dist; \
    if [ -f /workspace/dts-platform/target/dts-platform-prebuilt.jar ]; then \
      cp /workspace/dts-platform/target/dts-platform-prebuilt.jar /workspace/dist/app.jar; \
    else \
      JAR=$(find /workspace/dts-platform/target -maxdepth 1 -type f -name '*.jar' ! -name '*.original' | head -n 1); \
      test -n "${JAR:-}"; \
      cp "$JAR" /workspace/dist/app.jar; \
    fi

# Package the context-free checker from the exact same app.jar; JDK tools are already in this build stage.
RUN sh /workspace/builds/dts-platform/build-model-checker.sh /workspace/dist/app.jar /workspace/dist/dts-dbt-check.zip

# ---------- runtime stage ----------
# Runtime stage uses Temurin JRE 21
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
    # Follow the base image release: noble sources on a newer base pull cross-release packages that fail to configure.
    . /etc/os-release; SUITE="${VERSION_CODENAME:-noble}"; \
    printf '%s\n' \
      "Types: deb" \
      "URIs: ${MIRROR}/" \
      "Suites: ${SUITE} ${SUITE}-updates ${SUITE}-backports" \
      "Components: main universe restricted multiverse" \
      "Trusted: yes" \
      "" \
      "Types: deb" \
      "URIs: ${MIRROR}/" \
      "Suites: ${SUITE}-security" \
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
    JAVA_OPTS="-Djava.security.egd=file:/dev/./urandom -XX:MaxRAMPercentage=75.0"
RUN set -eux; \
    apt-get -o Acquire::AllowInsecureRepositories=true -o Acquire::AllowDowngradeToInsecureRepositories=true update || true; \
    # Install only what the base lacks: re-configuring its tzdata needs debconf, which fails under the legacy builder on ARM.
    apt-get install -y --no-install-recommends --no-upgrade tzdata ca-certificates curl python3; \
    python3 --version; \
    cp /usr/share/zoneinfo/$TZ /etc/localtime; \
    echo $TZ > /etc/timezone; \
    rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /workspace/dist/app.jar /app/app.jar
COPY --from=build /workspace/dist/dts-dbt-check.zip /app/offline/dts-dbt-check.zip
COPY --from=build /workspace/dist/dts-dbt-check.zip.sha256 /app/offline/dts-dbt-check.zip.sha256
RUN chmod 0644 /app/app.jar
COPY builds/dts-platform/dts-model-check /usr/local/bin/dts-model-check
RUN chmod 0755 /usr/local/bin/dts-model-check
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
