FROM python:3.12-slim

RUN pip install --no-cache-dir piper-tts==1.8.0 lameenc==1.9.0 "edge-tts>=7.0,<8" \
    && useradd --create-home tts \
    && mkdir /data \
    && chown tts:tts /data

COPY server.py /app/server.py

USER tts
ENV TTS_DATA_DIR=/data \
    TTS_PORT=5002 \
    PYTHONUNBUFFERED=1
EXPOSE 5002
HEALTHCHECK --interval=15s --timeout=5s --start-period=10s \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:5002/health', timeout=4)"
CMD ["python", "/app/server.py"]
