FROM python:3.11-slim

RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/*

RUN pip install --no-cache-dir -i https://mirrors.aliyun.com/pypi/simple/ \
    faster-whisper==1.2.1 numpy

WORKDIR /app
COPY whisper_server.py /app/whisper_server.py

ENV WHISPER_MODEL=small \
    WHISPER_HOST=0.0.0.0 \
    WHISPER_PORT=9100

EXPOSE 9100
CMD ["python", "/app/whisper_server.py"]
