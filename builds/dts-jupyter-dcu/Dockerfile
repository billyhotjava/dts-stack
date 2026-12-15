# Must be overridden during offline build with the vendor-verified Hygon BW100 DTK + PyTorch base image
# matching the host DCU kernel driver version (F6/S2/T01).
ARG BASE_DCU_IMAGE=hygon-bw100-dtk-pytorch:offline-base
FROM ${BASE_DCU_IMAGE}

ENV PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1 \
    HOME=/home/jovyan

RUN id -u jovyan >/dev/null 2>&1 || useradd -m -s /bin/bash -u 1000 jovyan \
    && mkdir -p /home/jovyan/work /home/jovyan/datasets /etc/jupyter /opt/dts-python \
    && chown -R 1000:1000 /home/jovyan

COPY requirements.txt /opt/dts-python/requirements.txt
RUN python3 -m pip install --no-deps -r /opt/dts-python/requirements.txt || python3 -m pip install -r /opt/dts-python/requirements.txt

COPY jupyter_server_config.py /etc/jupyter/jupyter_server_config.py
COPY dts_env.py /opt/dts-python/dts_env.py

ENV PYTHONPATH=/opt/dts-python:${PYTHONPATH}
USER jovyan
WORKDIR /home/jovyan

EXPOSE 8888
CMD ["jupyterhub-singleuser", "--config=/etc/jupyter/jupyter_server_config.py"]
