# Avoid unrelated providers whose old dependency pins conflict with the
# OpenMetadata SDK. Keep the Airflow major/minor version and API unchanged.
ARG AIRFLOW_BASE_IMAGE=apache/airflow:slim-2.9.3-python3.12
FROM ${AIRFLOW_BASE_IMAGE}

ARG PIP_INDEX_URL=
ARG PIP_TRUSTED_HOST=
ARG PIP_DEFAULT_TIMEOUT=300
ARG PIP_RETRIES=10
ARG HTTP_PROXY=
ARG HTTPS_PROXY=
ARG NO_PROXY=

ENV PIP_INDEX_URL=${PIP_INDEX_URL}
ENV PIP_TRUSTED_HOST=${PIP_TRUSTED_HOST}
ENV PIP_DEFAULT_TIMEOUT=${PIP_DEFAULT_TIMEOUT}
ENV PIP_RETRIES=${PIP_RETRIES}

RUN python -m pip install --no-cache-dir \
    --default-timeout=${PIP_DEFAULT_TIMEOUT} \
    --retries=${PIP_RETRIES} \
    "apache-airflow==${AIRFLOW_VERSION}" \
    opentelemetry-exporter-otlp==1.37.0 \
    dbt-core==1.10.22 \
    dbt-adapters==1.24.5 \
    dbt-common==1.38.0 \
    openmetadata-managed-apis==1.11.5.0 \
    openmetadata-ingestion==1.11.5.0 \
    collate-data-diff==0.11.6 \
    snowflake-connector-python==3.13.1 \
    'cryptography>=42,<45' \
    docker==6.1.3 \
    psycopg2-binary==2.9.11 \
 && python -m pip check

# Addax DAGs import DockerOperator. Preserve the provider version used by the
# original Airflow image and use its Python 3.12 / requests-compatible SDK.
RUN python -m pip install --no-cache-dir \
    --default-timeout=${PIP_DEFAULT_TIMEOUT} \
    --retries=${PIP_RETRIES} \
    "apache-airflow==${AIRFLOW_VERSION}" \
    apache-airflow-providers-docker==3.12.2 \
    docker==7.1.0 \
 && python -m pip check \
 && python -c 'from airflow.providers.docker.operators.docker import DockerOperator'
