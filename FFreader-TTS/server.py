"""
FFreader speech service: turns text into MP3 with Piper (https://github.com/OHF-Voice/piper1-gpl).

Free, offline neural voices. A voice is downloaded from Hugging Face the first time it is used
and kept in TTS_DATA_DIR, so only the voices people pick take up disk space.

    GET  /health                 {"status": "ok"}
    GET  /voices                 every voice in the catalog
    POST /synthesize             {"text", "voice", "speaker"?, "lengthScale"?} -> audio/mpeg
                                 X-Duration-Seconds: length of the audio

Standard library HTTP server on purpose: one endpoint does the work, and Piper is the bottleneck.
"""

import json
import logging
import os
import re
import threading
import time
from collections import OrderedDict
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.request import urlopen

import lameenc
from piper import PiperVoice, SynthesisConfig
from piper.config import PhonemeType
from piper.download_voices import VOICES_JSON, download_voice

DATA_DIR = Path(os.environ.get("TTS_DATA_DIR", "/data"))
VOICES_DIR = DATA_DIR / "voices"
CATALOG_FILE = DATA_DIR / "voices.json"
PORT = int(os.environ.get("TTS_PORT", "5002"))
# Piper already uses several cores per request; more parallel requests only queue for CPU.
MAX_PARALLEL = int(os.environ.get("TTS_MAX_PARALLEL", "2"))
MAX_LOADED_VOICES = int(os.environ.get("TTS_MAX_LOADED_VOICES", "3"))
MAX_BODY_BYTES = 1024 * 1024
MAX_TEXT_CHARS = 20_000
CATALOG_MAX_AGE_SECONDS = 7 * 24 * 3600
# 48 kbit/s mono MP3: clear speech at about 21 MB per hour.
MP3_BITRATE = 48
PARAGRAPH_PAUSE_SECONDS = 0.45

# A good voice per language; others fall back to the first "medium" one.
DEFAULT_VOICES = {
    "en": "en_US-lessac-medium",
    "uk": "uk_UA-tetiana-high",
    "pl": "pl_PL-gosia-medium",
    "de": "de_DE-thorsten-medium",
    "fr": "fr_FR-siwis-medium",
    "es": "es_ES-davefx-medium",
    "it": "it_IT-paola-medium",
    "pt": "pt_BR-faber-medium",
    "cs": "cs_CZ-jirka-medium",
    "nl": "nl_NL-pim-medium",
    "tr": "tr_TR-dfki-medium",
    "ru": "ru_RU-irina-medium",
}
QUALITY_ORDER = {"medium": 0, "high": 1, "low": 2, "x_low": 3}

log = logging.getLogger("ffreader-tts")

_catalog_lock = threading.Lock()
_catalog: dict | None = None
_voices_lock = threading.Lock()
_loaded: "OrderedDict[str, PiperVoice]" = OrderedDict()
_voice_locks: dict[str, threading.Lock] = {}
_synthesis_slots = threading.BoundedSemaphore(MAX_PARALLEL)


class ServiceError(Exception):
    def __init__(self, status: HTTPStatus, message: str):
        super().__init__(message)
        self.status = status


# ---- catalog ---------------------------------------------------------------


def catalog() -> dict:
    """The Piper voice catalog, cached on disk and refreshed weekly."""
    global _catalog
    with _catalog_lock:
        if _catalog is not None:
            return _catalog
        fresh = CATALOG_FILE.exists() and time.time() - CATALOG_FILE.stat().st_mtime < CATALOG_MAX_AGE_SECONDS
        if not fresh:
            try:
                with urlopen(VOICES_JSON, timeout=30) as response:
                    data = response.read()
                json.loads(data)  # Never cache a broken download.
                DATA_DIR.mkdir(parents=True, exist_ok=True)
                tmp = CATALOG_FILE.with_suffix(".tmp")
                tmp.write_bytes(data)
                tmp.replace(CATALOG_FILE)
            except Exception as e:  # noqa: BLE001 - any failure falls back to the cached copy
                if not CATALOG_FILE.exists():
                    raise ServiceError(HTTPStatus.SERVICE_UNAVAILABLE,
                                       f"Could not download the voice catalog: {e}") from e
                log.warning("Using the cached voice catalog; refresh failed: %s", e)
        _catalog = json.loads(CATALOG_FILE.read_text(encoding="utf-8"))
        return _catalog


def default_voices(entries: dict) -> dict[str, str]:
    by_language: dict[str, list[str]] = {}
    for key, entry in entries.items():
        by_language.setdefault(entry["language"]["family"], []).append(key)
    defaults = {}
    for language, keys in by_language.items():
        preferred = DEFAULT_VOICES.get(language)
        if preferred in entries:
            defaults[language] = preferred
        else:
            defaults[language] = sorted(keys, key=lambda k: (QUALITY_ORDER.get(entries[k]["quality"], 9), k))[0]
    return defaults


def list_voices() -> list[dict]:
    entries = catalog()
    defaults = default_voices(entries)
    voices = []
    for key in sorted(entries):
        entry = entries[key]
        language = entry["language"]
        speakers = sorted(entry.get("speaker_id_map") or {}, key=lambda s: entry["speaker_id_map"][s])
        voices.append({
            "id": key,
            "language": language["family"],
            "locale": language["code"],
            "languageName": language.get("name_english"),
            "nativeLanguageName": language.get("name_native"),
            "country": language.get("country_english"),
            "name": entry["name"],
            "quality": entry["quality"],
            "speakers": speakers,
            "isDefault": defaults.get(language["family"]) == key,
            "installed": (VOICES_DIR / f"{key}.onnx").exists(),
        })
    return voices


# ---- synthesis -------------------------------------------------------------


def load_voice(key: str) -> PiperVoice:
    if key not in catalog():
        raise ServiceError(HTTPStatus.NOT_FOUND, f"Unknown voice '{key}'")
    with _voices_lock:
        if key in _loaded:
            _loaded.move_to_end(key)
            return _loaded[key]
        lock = _voice_locks.setdefault(key, threading.Lock())
    # One download per voice, without blocking requests for other voices.
    with lock:
        with _voices_lock:
            if key in _loaded:
                return _loaded[key]
        model = VOICES_DIR / f"{key}.onnx"
        if not model.exists() or not model.with_suffix(".onnx.json").exists():
            log.info("Downloading voice %s", key)
            VOICES_DIR.mkdir(parents=True, exist_ok=True)
            try:
                download_voice(key, VOICES_DIR)
            except Exception as e:  # noqa: BLE001
                # A half-written model would fail to load on every later request.
                model.unlink(missing_ok=True)
                raise ServiceError(HTTPStatus.SERVICE_UNAVAILABLE, f"Could not download voice '{key}': {e}") from e
        voice = PiperVoice.load(model)
        with _voices_lock:
            _loaded[key] = voice
            while len(_loaded) > MAX_LOADED_VOICES:
                _loaded.popitem(last=False)
        return voice


def prepare(text: str, voice: PiperVoice) -> list[str]:
    """Paragraphs to speak. Character-based voices only know lowercase letters."""
    paragraphs = [re.sub(r"\s+", " ", p).strip() for p in text.split("\n")]
    paragraphs = [p for p in paragraphs if p]
    if voice.config.phoneme_type == PhonemeType.TEXT:
        paragraphs = [p.lower() for p in paragraphs]
    return paragraphs


def synthesize(text: str, key: str, speaker: str | None, length_scale: float | None) -> tuple[bytes, float]:
    voice = load_voice(key)
    speaker_id = None
    if speaker:
        speaker_map = voice.config.speaker_id_map or {}
        if speaker not in speaker_map:
            raise ServiceError(HTTPStatus.BAD_REQUEST, f"Voice '{key}' has no speaker '{speaker}'")
        speaker_id = speaker_map[speaker]
    config = SynthesisConfig(speaker_id=speaker_id, length_scale=length_scale)
    rate = voice.config.sample_rate
    pause = b"\x00\x00" * int(rate * PARAGRAPH_PAUSE_SECONDS)

    pcm = bytearray()
    with _synthesis_slots:
        for paragraph in prepare(text, voice):
            for chunk in voice.synthesize(paragraph, config):
                pcm += chunk.audio_int16_bytes
            pcm += pause

    encoder = lameenc.Encoder()
    encoder.set_bit_rate(MP3_BITRATE)
    encoder.set_in_sample_rate(rate)
    encoder.set_channels(1)
    encoder.set_quality(2)
    mp3 = bytes(encoder.encode(bytes(pcm)) + encoder.flush())
    return mp3, len(pcm) / 2 / rate


# ---- HTTP ------------------------------------------------------------------


class Handler(BaseHTTPRequestHandler):
    server_version = "ffreader-tts"
    protocol_version = "HTTP/1.1"

    def do_GET(self):  # noqa: N802
        try:
            if self.path == "/health":
                self.send_json({"status": "ok"})
            elif self.path == "/voices":
                self.send_json(list_voices())
            else:
                raise ServiceError(HTTPStatus.NOT_FOUND, "Not found")
        except ServiceError as e:
            self.send_json({"error": str(e)}, e.status)

    def do_POST(self):  # noqa: N802
        try:
            if self.path != "/synthesize":
                raise ServiceError(HTTPStatus.NOT_FOUND, "Not found")
            body = self.read_json()
            text, key = body.get("text"), body.get("voice")
            if not isinstance(text, str) or not text.strip():
                raise ServiceError(HTTPStatus.BAD_REQUEST, "'text' is required")
            if len(text) > MAX_TEXT_CHARS:
                raise ServiceError(HTTPStatus.BAD_REQUEST, f"'text' is longer than {MAX_TEXT_CHARS} characters")
            if not isinstance(key, str) or not key:
                raise ServiceError(HTTPStatus.BAD_REQUEST, "'voice' is required")
            length_scale = body.get("lengthScale")
            if length_scale is not None and not (isinstance(length_scale, (int, float)) and 0.5 <= length_scale <= 2):
                raise ServiceError(HTTPStatus.BAD_REQUEST, "'lengthScale' must be between 0.5 and 2")

            started = time.monotonic()
            mp3, duration = synthesize(text, key, body.get("speaker") or None, length_scale)
            log.info("%s: %d chars -> %.1f s of audio in %.1f s", key, len(text), duration, time.monotonic() - started)
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "audio/mpeg")
            self.send_header("Content-Length", str(len(mp3)))
            self.send_header("X-Duration-Seconds", f"{duration:.3f}")
            self.end_headers()
            self.wfile.write(mp3)
        except ServiceError as e:
            self.send_json({"error": str(e)}, e.status)
        except Exception as e:  # noqa: BLE001
            log.exception("Synthesis failed")
            self.send_json({"error": f"Synthesis failed: {e}"}, HTTPStatus.INTERNAL_SERVER_ERROR)

    def read_json(self) -> dict:
        try:
            body = json.loads(self.read_body() or b"{}")
        except ValueError as e:  # bad JSON, or text that is not UTF-8
            raise ServiceError(HTTPStatus.BAD_REQUEST, f"Invalid JSON: {e}") from e
        if not isinstance(body, dict):
            raise ServiceError(HTTPStatus.BAD_REQUEST, "Expected a JSON object")
        return body

    def read_body(self) -> bytes:
        """The request body, sent with a Content-Length or in chunks."""
        if "chunked" in (self.headers.get("Transfer-Encoding") or "").lower():
            parts = []
            total = 0
            while True:
                size = int(self.rfile.readline().split(b";")[0].strip() or b"0", 16)
                if size == 0:
                    # Trailers end with an empty line.
                    while self.rfile.readline().strip():
                        pass
                    return b"".join(parts)
                total += size
                if total > MAX_BODY_BYTES:
                    raise ServiceError(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, "Request body is too large")
                parts.append(self.rfile.read(size))
                self.rfile.readline()  # the CRLF after each chunk
        length = int(self.headers.get("Content-Length") or 0)
        if length > MAX_BODY_BYTES:
            raise ServiceError(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, "Request body is too large")
        return self.rfile.read(length)

    def send_json(self, value, status: HTTPStatus = HTTPStatus.OK):
        data = json.dumps(value, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, fmt, *args):
        log.debug("%s - %s", self.address_string(), fmt % args)


def main():
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    server = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
    server.daemon_threads = True
    log.info("Listening on port %d, voices in %s", PORT, VOICES_DIR)
    server.serve_forever()


if __name__ == "__main__":
    main()
