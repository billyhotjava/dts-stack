FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    DTS_NODE_AGENT_HOST=0.0.0.0 \
    DTS_NODE_AGENT_PORT=9108

WORKDIR /app
COPY agent.py /app/agent.py
RUN chmod +x /app/agent.py

EXPOSE 9108
HEALTHCHECK --interval=15s --timeout=3s --retries=3 \
  CMD python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:9108/healthz', timeout=2)" || exit 1

ENTRYPOINT ["python3", "/app/agent.py"]
