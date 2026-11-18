# Addax ETL engine — pre-built release (pure Java, platform-independent).
# No platform-specific directives — runs natively on ARM64 or AMD64.
# S10DC-180: the release tarball is an offline build dependency
# (builds/offline-deps.manifest). dts-build.sh stages the checksum-verified file
# into offline-deps/ of this build context; the build never downloads it.
# ADDAX_RELEASE_URL is only an explicit fetch source for builds/offline-deps.sh.

# Compile with Java 17 on Jammy: this native compiler also works with the
# legacy Docker ARM64 seccomp profile; modern glibc/JDK 21 builders do not.
ARG ADDAX_JDK_IMAGE=eclipse-temurin:17-jdk-jammy@sha256:43f4431cc895d37ceb115e2e1f160545ec45caee9c1cb4246fc6bb879d58aeda
FROM alpine:3.20 AS addax-source

ARG ADDAX_VERSION=6.3.0
ARG ADDAX_SHA256=3fa1000c5293c9c4c9ee06f78f5aa4e2bf590a107ab0cbeb4a051c8f458fbf28

# COPY, not ADD: ADD would unpack a local tarball before its checksum is verified.
COPY offline-deps/addax-${ADDAX_VERSION}.tar.gz /tmp/addax.tar.gz

RUN echo "${ADDAX_SHA256}  /tmp/addax.tar.gz" | sha256sum -c - \
 && tar -xzof /tmp/addax.tar.gz -C /opt/ \
 && mv /opt/addax-${ADDAX_VERSION} /opt/addax \
 && rm /tmp/addax.tar.gz

# BusyBox extraction avoids GNU tar syscalls rejected by the legacy ARM64
# seccomp profile. Only the validated engine tree crosses into the compiler.
FROM ${ADDAX_JDK_IMAGE} AS addax-builder
ARG ADDAX_VERSION=6.3.0
COPY --from=addax-source /opt/addax /opt/addax

RUN chmod +x /opt/addax/bin/*.sh \
 && sed -i 's/if \[ ! -r "${JOB_FILE}" \]/if false/' /opt/addax/bin/addax.sh \
 && sed -i 's/if \[ ! -w "${LOG_DIR}" \]/if false/' /opt/addax/bin/addax.sh \
 && mkdir -p /opt/addax/log && chmod 777 /opt/addax/log

COPY patches/main/com/wgzhao/addax/plugin/reader/excelreader/ExcelHelper.java /tmp/addax-patch/main/com/wgzhao/addax/plugin/reader/excelreader/ExcelHelper.java
COPY patches/main/com/wgzhao/addax/plugin/reader/excelreader/ExcelReader.java /tmp/addax-patch/main/com/wgzhao/addax/plugin/reader/excelreader/ExcelReader.java
COPY patches/main/com/yuzhi/dts/addax/reader/csv/DtsCsvReader.java /tmp/addax-patch/main/com/yuzhi/dts/addax/reader/csv/DtsCsvReader.java
COPY patches/resources/dtscsvreader/plugin.json /opt/addax/plugin/reader/dtscsvreader/plugin.json
COPY patches/main/com/wgzhao/addax/plugin/writer/postgresqlwriter/PostgresqlWriter.java /tmp/addax-patch/main/com/wgzhao/addax/plugin/writer/postgresqlwriter/PostgresqlWriter.java
COPY patches/test/ExcelHelperSparseCellTest.java /tmp/addax-patch/test/ExcelHelperSparseCellTest.java
COPY patches/test/DtsCsvReaderTest.java /tmp/addax-patch/test/DtsCsvReaderTest.java
COPY patches/test/PostgresqlWriterTemporalLiteralTest.java /tmp/addax-patch/test/PostgresqlWriterTemporalLiteralTest.java

RUN mkdir -p /tmp/addax-patch/classes /tmp/addax-patch/test-classes \
 && javac -proc:none --release 17 -encoding UTF-8 \
      -cp "/opt/addax/lib/*:/opt/addax/shared/*:/opt/addax/plugin/reader/excelreader/excelreader-${ADDAX_VERSION}.jar:/opt/addax/plugin/reader/txtfilereader/*:/opt/addax/plugin/writer/postgresqlwriter/*" \
      -d /tmp/addax-patch/classes \
      /tmp/addax-patch/main/com/wgzhao/addax/plugin/reader/excelreader/ExcelHelper.java \
      /tmp/addax-patch/main/com/wgzhao/addax/plugin/reader/excelreader/ExcelReader.java \
      /tmp/addax-patch/main/com/yuzhi/dts/addax/reader/csv/DtsCsvReader.java \
      /tmp/addax-patch/main/com/wgzhao/addax/plugin/writer/postgresqlwriter/PostgresqlWriter.java \
 && javac -proc:none --release 17 -encoding UTF-8 \
      -cp "/tmp/addax-patch/classes:/opt/addax/lib/*:/opt/addax/shared/*:/opt/addax/plugin/reader/excelreader/excelreader-${ADDAX_VERSION}.jar:/opt/addax/plugin/reader/txtfilereader/*" \
      -d /tmp/addax-patch/test-classes \
      /tmp/addax-patch/test/ExcelHelperSparseCellTest.java \
      /tmp/addax-patch/test/DtsCsvReaderTest.java \
      /tmp/addax-patch/test/PostgresqlWriterTemporalLiteralTest.java \
 && jar --create \
      --file "/opt/addax/plugin/reader/dtscsvreader/dtscsvreader-${ADDAX_VERSION}.jar" \
      -C /tmp/addax-patch/classes com/yuzhi/dts/addax/reader/csv \
 && cp "/opt/addax/plugin/reader/txtfilereader/txtfilereader-${ADDAX_VERSION}.jar" "/opt/addax/plugin/reader/dtscsvreader/" \
 && jar --update \
      --file "/opt/addax/plugin/reader/excelreader/excelreader-${ADDAX_VERSION}.jar" \
      -C /tmp/addax-patch/classes \
      com/wgzhao/addax/plugin/reader/excelreader \
 && jar --update \
      --file "/opt/addax/plugin/writer/postgresqlwriter/postgresqlwriter-${ADDAX_VERSION}.jar" \
      -C /tmp/addax-patch/classes \
      com/wgzhao/addax/plugin/writer/postgresqlwriter \
 && java \
      -cp "/tmp/addax-patch/test-classes:/opt/addax/lib/*:/opt/addax/shared/*:/opt/addax/plugin/reader/excelreader/excelreader-${ADDAX_VERSION}.jar" \
      com.yuzhi.dts.addax.patch.ExcelHelperSparseCellTest \
 && java \
      -cp "/tmp/addax-patch/test-classes:/opt/addax/lib/*:/opt/addax/shared/*:/opt/addax/plugin/reader/dtscsvreader/*" \
      com.yuzhi.dts.addax.patch.DtsCsvReaderTest \
 && java \
      -cp "/tmp/addax-patch/test-classes:/opt/addax/lib/*:/opt/addax/shared/*:/opt/addax/plugin/reader/excelreader/excelreader-${ADDAX_VERSION}.jar:/opt/addax/plugin/writer/postgresqlwriter/postgresqlwriter-${ADDAX_VERSION}.jar" \
      com.yuzhi.dts.addax.patch.PostgresqlWriterTemporalLiteralTest

FROM ${ADDAX_JDK_IMAGE}

LABEL com.yuzhi.dts.ingestion.runtime-contract="1"

ARG ADDAX_RUNNER_JAR=addax-env-runner.jar

# S10DC-174: keep the JVM default zone equal to conf/core.json common.column.timeZone (PRC), so
# Addax's text<->date conversions and the JDBC drivers render dates in the same zone for every
# reader/writer pair. Offset-less text into timestamptz is interpreted in this zone (the platform's
# Asia/Shanghai convention); PostgreSQL date/timestamp targets bind text literally (writer overlay).
ENV TZ=Asia/Shanghai

COPY --from=addax-builder /opt/addax /opt/addax
COPY ${ADDAX_RUNNER_JAR} /opt/addax/addax-env-runner.jar
RUN java --list-modules | grep -q '^jdk.random@' && chmod 0644 /opt/addax/addax-env-runner.jar

WORKDIR /opt/addax

ENTRYPOINT ["/opt/addax/bin/addax.sh"]
