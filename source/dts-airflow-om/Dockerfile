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

# The managed API imports every workflow, including classification, at startup.
# These imports are not covered by the upstream SDK's base requirements. Keep
# their dependencies and NLP model in the image, never install them at a site.
# S10DC-180: the model wheel is an offline build dependency
# (builds/offline-deps.manifest). dts-build.sh stages the checksum-verified file
# into offline-deps/ of this image's build context; the build never downloads it.
# AIRFLOW_MODEL_URL is only an explicit fetch source for builds/offline-deps.sh.
COPY --chown=airflow:0 offline-deps/en_core_web_md-3.7.1-py3-none-any.whl /tmp/en_core_web_md-3.7.1-py3-none-any.whl
RUN printf '%s\n' '6a0f857a2b4d219c6fa17d455f82430b365bf53171a2d919b9376e5dc9be032e  /tmp/en_core_web_md-3.7.1-py3-none-any.whl' | sha256sum -c - \
 && python -m pip install --no-cache-dir \
    --default-timeout=${PIP_DEFAULT_TIMEOUT} \
    --retries=${PIP_RETRIES} \
    "apache-airflow==${AIRFLOW_VERSION}" \
    'openmetadata-ingestion[dbt,elasticsearch,postgres]==1.11.5.0' \
    cachetools==5.5.2 \
    numpy==1.26.4 \
    pandas==2.2.3 \
    presidio-analyzer==2.2.358 \
    spacy==3.7.5 \
    /tmp/en_core_web_md-3.7.1-py3-none-any.whl \
 && python -m pip check \
 && python -c 'from metadata.workflow.metadata import MetadataWorkflow; from openmetadata_managed_apis.workflows.ingestion.registry import build_registry; import spacy; spacy.load("en_core_web_md")' \
 && rm /tmp/en_core_web_md-3.7.1-py3-none-any.whl

# S10DC-180: sites are offline. dbt must not try to send anonymous usage events.
ENV DBT_SEND_ANONYMOUS_USAGE_STATS=false \
    DO_NOT_TRACK=1
