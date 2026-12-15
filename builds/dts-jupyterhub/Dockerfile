ARG BASE_IMAGE=python:3.11-slim
FROM ${BASE_IMAGE}

ENV PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1

RUN apt-get update && apt-get install -y --no-install-recommends \
      nodejs npm curl ca-certificates \
    && npm install -g configurable-http-proxy@4.6.2 \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /etc/jupyterhub
COPY requirements.txt /etc/jupyterhub/requirements.txt
RUN pip install -r /etc/jupyterhub/requirements.txt

COPY dts_spawner.py dts_authenticator.py jupyterhub_config.py /etc/jupyterhub/

EXPOSE 8000 8081
CMD ["jupyterhub", "-f", "/etc/jupyterhub/jupyterhub_config.py"]
