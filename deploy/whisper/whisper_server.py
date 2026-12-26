"""
本地 Whisper 转写服务（容器/本地通用版），供 InterviewReplay 的 LocalWhisperAsrClient 调用。

POST /transcribe   {"url": "http://minio:9000/..."}
返回                {"segments": [{"startMs": 0, "endMs": 1234, "text": "..."}]}
GET  /health       健康检查

环境变量：
  WHISPER_MODEL   模型名或本地模型目录（默认 small）
  WHISPER_PORT    监听端口（默认 9100）
  WHISPER_HOST    监听地址（默认 0.0.0.0，容器内需要）
  FFMPEG_BIN      ffmpeg 可执行文件路径（默认 ffmpeg，走 PATH）
"""
import json
import os
import subprocess
import tempfile
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import numpy as np
from faster_whisper import WhisperModel

MODEL_NAME = os.environ.get("WHISPER_MODEL", "small")
HOST = os.environ.get("WHISPER_HOST", "0.0.0.0")
PORT = int(os.environ.get("WHISPER_PORT", "9100"))
FFMPEG_BIN = os.environ.get("FFMPEG_BIN", "ffmpeg")

print(f"loading model {MODEL_NAME} ...", flush=True)
model = WhisperModel(MODEL_NAME, device="cpu", compute_type="int8")
print("model loaded", flush=True)


def load_audio(path: str) -> np.ndarray:
    """用 ffmpeg 解码成 16k 单声道 float32 PCM，绕过 av 版本兼容问题。"""
    raw = path + ".f32"
    subprocess.run(
        [FFMPEG_BIN, "-y", "-v", "error", "-i", path, "-ar", "16000", "-ac", "1", "-f", "f32le", raw],
        check=True,
    )
    try:
        return np.fromfile(raw, dtype=np.float32)
    finally:
        if os.path.exists(raw):
            os.remove(raw)


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/health":
            self._json(200, {"status": "ok", "model": MODEL_NAME})
        else:
            self._json(404, {"error": "not found"})

    def do_POST(self):
        if self.path != "/transcribe":
            self._json(404, {"error": "not found"})
            return
        path = None
        try:
            body = json.loads(self._read_body() or b"{}")
            url = body["url"]
            with urllib.request.urlopen(url, timeout=120) as resp, \
                    tempfile.NamedTemporaryFile(suffix=".mp3", delete=False) as f:
                f.write(resp.read())
                path = f.name
            segments, info = model.transcribe(
                load_audio(path),
                language="zh",
                beam_size=5,
                vad_filter=True,
                initial_prompt="以下是普通话的句子。",
            )
            out = [
                {
                    "startMs": int(s.start * 1000),
                    "endMs": int(s.end * 1000),
                    "text": s.text.strip(),
                }
                for s in segments
                if s.text.strip()
            ]
            self._json(200, {"segments": out, "language": info.language})
        except Exception as e:  # noqa: BLE001
            self._json(500, {"error": str(e)})
        finally:
            if path and os.path.exists(path):
                os.remove(path)

    def _read_body(self):
        te = (self.headers.get("Transfer-Encoding") or "").lower()
        if "chunked" in te:
            data = b""
            while True:
                line = self.rfile.readline().strip()
                if not line:
                    continue
                size = int(line, 16)
                if size == 0:
                    self.rfile.readline()
                    break
                data += self.rfile.read(size)
                self.rfile.readline()
            return data
        length = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(length) if length > 0 else b""

    def _json(self, code, obj):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, fmt, *args):
        print("%s - %s" % (self.address_string(), fmt % args), flush=True)


if __name__ == "__main__":
    server = ThreadingHTTPServer((HOST, PORT), Handler)
    print(f"whisper server listening on {HOST}:{PORT}", flush=True)
    server.serve_forever()
