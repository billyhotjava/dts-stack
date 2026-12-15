ARG BASE_IMAGE=python:3.11-slim
FROM ${BASE_IMAGE}

ENV PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1 \
    HOME=/home/jovyan

RUN useradd -m -s /bin/bash -u 1000 jovyan \
    && mkdir -p /home/jovyan/work /home/jovyan/datasets /etc/jupyter /opt/dts-python \
    && chown -R 1000:1000 /home/jovyan

COPY requirements.txt /opt/dts-python/requirements.txt
RUN pip install -r /opt/dts-python/requirements.txt

COPY jupyter_server_config.py /etc/jupyter/jupyter_server_config.py
COPY dts_env.py /opt/dts-python/dts_env.py

ENV PYTHONPATH=/opt/dts-python
USER jovyan
WORKDIR /home/jovyan

EXPOSE 8888
CMD ["jupyterhub-singleuser", "--config=/etc/jupyter/jupyter_server_config.py"]
