"""
FFreader speech service: turns text into MP3 with one of two engines.

- Piper (https://github.com/OHF-Voice/piper1-gpl): free, offline neural voices. A voice is
  downloaded from Hugging Face the first time it is used and kept in TTS_DATA_DIR.
- Microsoft Edge's online neural voices (https://github.com/rany2/edge-tts): free and close to
  human, in 70+ languages, but they need internet access, and the service behind them is the one
  Edge's "Read aloud" uses, which Microsoft could change. Turn them off with TTS_EDGE_ENABLED=false.
  When they can't be reached, only Piper's voices are offered.

    GET  /health                 {"status": "ok"}
    GET  /voices                 every voice of both engines
    POST /synthesize             {"text", "voice", "speaker"?, "lengthScale"?} -> audio/mpeg
                                 X-Duration-Seconds: length of the audio

Fan fiction is written for the eye, so the text is cleaned up before it is spoken: scene breaks
such as "* * *" or "xXx" are left out, "!!!!" and "Noooooo" are shortened, words in capitals are
read as words rather than spelled out, and links and formatting marks are dropped.

Standard library HTTP server on purpose: one endpoint does the work, and the engines are the bottleneck.
"""

import asyncio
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

try:
    import edge_tts
except ImportError:  # pragma: no cover - the image always has it; local runs may not
    edge_tts = None

DATA_DIR = Path(os.environ.get("TTS_DATA_DIR", "/data"))
VOICES_DIR = DATA_DIR / "voices"
CATALOG_FILE = DATA_DIR / "voices.json"
PORT = int(os.environ.get("TTS_PORT", "5002"))
# Piper already uses several cores per request; more parallel requests only queue for CPU.
MAX_PARALLEL = int(os.environ.get("TTS_MAX_PARALLEL", "2"))
MAX_LOADED_VOICES = int(os.environ.get("TTS_MAX_LOADED_VOICES", "3"))
EDGE_ENABLED = os.environ.get("TTS_EDGE_ENABLED", "true").strip().lower() not in ("false", "0", "no", "off")
# Edge voices are recommended over Piper's for each language they cover, unless this is "piper".
PREFERRED_ENGINE = os.environ.get("TTS_PREFERRED_ENGINE", "edge").strip().lower()
EDGE_MAX_PARALLEL = int(os.environ.get("TTS_EDGE_MAX_PARALLEL", "4"))
EDGE_TIMEOUT_SECONDS = 120
MAX_BODY_BYTES = 1024 * 1024
MAX_TEXT_CHARS = 20_000
CATALOG_MAX_AGE_SECONDS = 7 * 24 * 3600
EDGE_LIST_MAX_AGE_SECONDS = 24 * 3600
EDGE_LIST_RETRY_SECONDS = 10 * 60
# 64 kbit/s mono MP3: no audible artifacts for speech, about 28 MB per hour.
MP3_BITRATE = 64
PARAGRAPH_PAUSE_SECONDS = 0.6
# Piper speaks sentence after sentence with no gap at all, which sounds rushed.
SENTENCE_PAUSE_SECONDS = 0.25
EDGE_PREFIX = "edge-"

# A good Piper voice per language; others fall back to the best quality one.
DEFAULT_VOICES = {
    "en": "en_US-lessac-high",
    "uk": "uk_UA-ukrainian_tts-medium",
    "pl": "pl_PL-gosia-medium",
    "de": "de_DE-thorsten-high",
    "fr": "fr_FR-siwis-medium",
    "es": "es_ES-davefx-medium",
    "it": "it_IT-paola-medium",
    "pt": "pt_BR-faber-medium",
    "cs": "cs_CZ-jirka-medium",
    "nl": "nl_NL-pim-medium",
    "tr": "tr_TR-dfki-medium",
    "ru": "ru_RU-irina-medium",
}
QUALITY_ORDER = {"high": 0, "medium": 1, "low": 2, "x_low": 3}

# A calm narrator per language for Edge; others fall back to the first voice of the language.
DEFAULT_EDGE_VOICES = {
    "en": "en-US-AndrewNeural",
    "uk": "uk-UA-PolinaNeural",
    "pl": "pl-PL-ZofiaNeural",
    "de": "de-DE-KatjaNeural",
    "fr": "fr-FR-DeniseNeural",
    "es": "es-ES-ElviraNeural",
    "it": "it-IT-ElsaNeural",
    "pt": "pt-BR-FranciscaNeural",
    "cs": "cs-CZ-VlastaNeural",
    "nl": "nl-NL-FennaNeural",
    "tr": "tr-TR-EmelNeural",
    "ru": "ru-RU-SvetlanaNeural",
    "ja": "ja-JP-NanamiNeural",
    "ko": "ko-KR-SunHiNeural",
}

log = logging.getLogger("ffreader-tts")

_catalog_lock = threading.Lock()
_catalog: dict | None = None
_voices_lock = threading.Lock()
_loaded: "OrderedDict[str, PiperVoice]" = OrderedDict()
_voice_locks: dict[str, threading.Lock] = {}
_synthesis_slots = threading.BoundedSemaphore(MAX_PARALLEL)
_edge_slots = threading.BoundedSemaphore(EDGE_MAX_PARALLEL)
_edge_lock = threading.Lock()
_edge_voices: list[dict] | None = None
_edge_fetched_at = 0.0


class ServiceError(Exception):
    def __init__(self, status: HTTPStatus, message: str):
        super().__init__(message)
        self.status = status


# ---- text clean-up ---------------------------------------------------------

_URL = re.compile(r"(https?://|www\.)\S+", re.IGNORECASE)
_MARKUP = re.compile(r"[*_~#=|<>^`]+")
_REPEATED_MARKS = re.compile(r"([!?])[!?]+")
_LONG_ELLIPSIS = re.compile(r"\.{4,}")
_DOUBLE_DASH = re.compile(r"\s*-{2,}\s*")
# Five or more of the same letter: "Noooooo" -> "Nooo". Letters only: 1000000 stays.
_STRETCHED = re.compile(r"([^\W\d_])\1{4,}")
_WORD = re.compile(r"[^\W\d_]+(?:['’][^\W\d_]+)*")
_SENTENCE_END = re.compile(r"(^|[.!?…:])[\s\"'“”«»‘’—-]*$")
_LETTER_OR_DIGIT = re.compile(r"[^\W_]")
# "xXx", "XxXxX", "oOoOo" and the like, used as scene breaks; an "Ooo" said aloud is not one.
_SCENE_BREAK = re.compile(r"^(?:[xX][xXoO]*[xX]|o(?:Oo)+|O(?:oO)+|(?i:(?:line|scene|page|time) ?(?:break|skip)))$")


def clean_paragraph(text: str) -> str:
    """The paragraph as it should sound, or "" if there is nothing to say."""
    text = _URL.sub(" ", text)
    text = _MARKUP.sub(" ", text)
    text = _DOUBLE_DASH.sub(" — ", text)
    text = _LONG_ELLIPSIS.sub("...", text)
    text = _REPEATED_MARKS.sub(lambda m: "?!" if "?" in m.group(0) and "!" in m.group(0) else m.group(1), text)
    text = _STRETCHED.sub(lambda m: m.group(1) * 3, text)
    text = calm_shouting(text)
    text = re.sub(r"\s+", " ", text).strip()
    if not _LETTER_OR_DIGIT.search(text) or _SCENE_BREAK.match(text.replace(" ", "")):
        return ""
    return text


def calm_shouting(text: str) -> str:
    """
    Words in capitals are spelled out letter by letter, as abbreviations are. Shouting, a run of
    such words or one long one, is written in lower case so it is read as words; a lone short one,
    such as FBI or MI5, is left alone.
    """
    words = list(_WORD.finditer(text))
    capital = [w.group(0).isupper() and (len(w.group(0)) >= 2 or w.group(0) in ("I", "A")) for w in words]
    parts = []
    last = 0
    i = 0
    while i < len(words):
        if not capital[i]:
            i += 1
            continue
        j = i
        # Words separated only by spaces or apostrophes ("DON'T") belong to the same shout.
        while j + 1 < len(words) and capital[j + 1] and not text[words[j].end():words[j + 1].start()].strip(" '’"):
            j += 1
        run = words[i:j + 1]
        if len(run) >= 2 or len(run[0].group(0)) >= 4:
            for k, word in enumerate(run):
                lower = word.group(0).lower()
                if word.group(0) == "I":
                    lower = "I"
                elif k == 0 and _SENTENCE_END.search(text[:word.start()]):
                    lower = lower.capitalize()
                parts.append(text[last:word.start()])
                parts.append(lower)
                last = word.end()
        i = j + 1
    parts.append(text[last:])
    return "".join(parts)


def paragraphs_of(text: str) -> list[str]:
    paragraphs = (clean_paragraph(p) for p in text.split("\n"))
    return [p for p in paragraphs if p]


# ---- Piper catalog ---------------------------------------------------------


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


def piper_voices() -> list[dict]:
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


# ---- Edge voices -----------------------------------------------------------


def edge_voice_list() -> list[dict]:
    """Edge's voices, cached for a day; empty when turned off or out of reach."""
    global _edge_voices, _edge_fetched_at
    if not EDGE_ENABLED or edge_tts is None:
        return []
    with _edge_lock:
        age = time.time() - _edge_fetched_at
        if _edge_voices is not None and age < EDGE_LIST_MAX_AGE_SECONDS:
            return _edge_voices
        if _edge_voices is None and age < EDGE_LIST_RETRY_SECONDS:
            return []  # Failed a moment ago; don't hold every request up trying again.
        try:
            _edge_voices = asyncio.run(asyncio.wait_for(edge_tts.list_voices(), timeout=20))
        except Exception as e:  # noqa: BLE001 - offline, blocked, or changed: Piper still works
            log.warning("Edge voices are unavailable, offering Piper's only: %s", e)
            _edge_voices = None
        _edge_fetched_at = time.time()
        return _edge_voices or []


def edge_voices(piper: list[dict]) -> list[dict]:
    names = {v["language"]: (v["languageName"], v["nativeLanguageName"]) for v in piper}
    entries = edge_voice_list()
    by_language: dict[str, list[dict]] = {}
    for entry in entries:
        language = entry["Locale"].split("-")[0].lower()
        by_language.setdefault(language, []).append(entry)

    voices = []
    for language, group in by_language.items():
        preferred = DEFAULT_EDGE_VOICES.get(language)
        default = preferred if any(e["ShortName"] == preferred for e in group) else group[0]["ShortName"]
        for entry in sorted(group, key=lambda e: e["ShortName"]):
            short = entry["ShortName"]
            locale = entry["Locale"]
            friendly = entry.get("FriendlyName") or short
            # "Microsoft Polina Online (Natural) - Ukrainian (Ukraine)"
            described = re.search(r" - ([^(]+?)(?: \(([^)]+)\))?$", friendly)
            english_name, native_name = names.get(language, (None, None))
            voices.append({
                "id": EDGE_PREFIX + short,
                "language": language,
                "locale": locale.replace("-", "_"),
                "languageName": english_name or (described.group(1) if described else language),
                "nativeLanguageName": native_name,
                "country": described.group(2) if described and described.group(2) else None,
                "name": re.sub(r"Neural$", "", short.split("-", 2)[-1]) + (
                    f" ({entry['Gender'].lower()})" if entry.get("Gender") else ""),
                "quality": "neural",
                "speakers": [],
                "isDefault": short == default,
                "installed": True,
            })
    return voices


def list_voices() -> list[dict]:
    piper = piper_voices()
    edge = edge_voices(piper)
    if PREFERRED_ENGINE == "edge" and edge:
        # The Edge voice is the recommended one wherever there is one.
        covered = {v["language"] for v in edge}
        for v in piper:
            if v["language"] in covered:
                v["isDefault"] = False
    else:
        for v in edge:
            v["isDefault"] = False
        covered = {v["language"] for v in piper}
        for language in {v["language"] for v in edge} - covered:
            first = next(v for v in edge if v["language"] == language)
            first["isDefault"] = True
    return piper + edge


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


def encode_mp3(pcm: bytes, rate: int) -> bytes:
    encoder = lameenc.Encoder()
    encoder.set_bit_rate(MP3_BITRATE)
    encoder.set_in_sample_rate(rate)
    encoder.set_channels(1)
    encoder.set_quality(2)
    return bytes(encoder.encode(pcm) + encoder.flush())


def synthesize_piper(text: str, key: str, speaker: str | None, length_scale: float | None) -> tuple[bytes, float]:
    voice = load_voice(key)
    speaker_id = None
    if speaker:
        speaker_map = voice.config.speaker_id_map or {}
        if speaker not in speaker_map:
            raise ServiceError(HTTPStatus.BAD_REQUEST, f"Voice '{key}' has no speaker '{speaker}'")
        speaker_id = speaker_map[speaker]
    config = SynthesisConfig(speaker_id=speaker_id, length_scale=length_scale)
    rate = voice.config.sample_rate
    paragraph_pause = b"\x00\x00" * int(rate * PARAGRAPH_PAUSE_SECONDS)
    sentence_pause = b"\x00\x00" * int(rate * SENTENCE_PAUSE_SECONDS)

    paragraphs = paragraphs_of(text)
    if voice.config.phoneme_type == PhonemeType.TEXT:
        # Character-based voices only know lowercase letters.
        paragraphs = [p.lower() for p in paragraphs]

    pcm = bytearray()
    with _synthesis_slots:
        for paragraph in paragraphs:
            # One chunk per sentence.
            for i, chunk in enumerate(voice.synthesize(paragraph, config)):
                if i > 0:
                    pcm += sentence_pause
                pcm += chunk.audio_int16_bytes
            pcm += paragraph_pause
    if not pcm:
        pcm += paragraph_pause  # Nothing to say, such as a chunk of scene breaks: a short silence.
    return encode_mp3(bytes(pcm), rate), len(pcm) / 2 / rate


def synthesize_edge(text: str, key: str, length_scale: float | None) -> tuple[bytes, float]:
    if edge_tts is None or not EDGE_ENABLED:
        raise ServiceError(HTTPStatus.SERVICE_UNAVAILABLE, "Edge voices are turned off on this speech service")
    short_name = key[len(EDGE_PREFIX):]
    paragraphs = paragraphs_of(text)
    if not paragraphs:
        silence = encode_mp3(b"\x00\x00" * int(24000 * PARAGRAPH_PAUSE_SECONDS), 24000)
        return silence, mp3_duration(silence)
    # A blank line between paragraphs makes the voice pause and start the next one afresh.
    spoken = "\n\n".join(paragraphs)
    rate = "+0%"
    if length_scale:
        rate = f"{round((1 / length_scale - 1) * 100):+d}%"

    async def collect() -> bytes:
        audio = bytearray()
        communicate = edge_tts.Communicate(spoken, short_name, rate=rate)
        async for chunk in communicate.stream():
            if chunk["type"] == "audio":
                audio += chunk["data"]
        return bytes(audio)

    with _edge_slots:
        try:
            mp3 = asyncio.run(asyncio.wait_for(collect(), timeout=EDGE_TIMEOUT_SECONDS))
        except Exception as e:  # noqa: BLE001 - network trouble, throttling or an unknown voice
            if "voice" in str(e).lower() and "invalid" in str(e).lower():
                raise ServiceError(HTTPStatus.NOT_FOUND, f"Unknown voice '{key}'") from e
            raise ServiceError(HTTPStatus.SERVICE_UNAVAILABLE, f"Edge voice failed: {e or type(e).__name__}") from e
    if not mp3:
        raise ServiceError(HTTPStatus.SERVICE_UNAVAILABLE, "Edge returned no audio")
    return mp3, mp3_duration(mp3)


# MPEG audio frame header tables, for measuring the length of an MP3 without decoding it.
_BITRATES = {
    (1, 3): [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320],  # MPEG-1 Layer III
    (2, 3): [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160],  # MPEG-2/2.5 Layer III
}
_SAMPLE_RATES = {3: [44100, 48000, 32000], 2: [22050, 24000, 16000], 0: [11025, 12000, 8000]}


def mp3_duration(data: bytes) -> float:
    """Seconds of audio in an MP3 of Layer III frames, by adding up its frames."""
    pos = 0
    if data[:3] == b"ID3" and len(data) >= 10:
        size = (data[6] & 0x7F) << 21 | (data[7] & 0x7F) << 14 | (data[8] & 0x7F) << 7 | (data[9] & 0x7F)
        pos = 10 + size
    seconds = 0.0
    while pos + 4 <= len(data):
        if data[pos] != 0xFF or (data[pos + 1] & 0xE0) != 0xE0:
            pos += 1
            continue
        version_bits = (data[pos + 1] >> 3) & 0x03  # 3: MPEG-1, 2: MPEG-2, 0: MPEG-2.5
        layer_bits = (data[pos + 1] >> 1) & 0x03  # 1: Layer III
        bitrate_index = data[pos + 2] >> 4
        rate_index = (data[pos + 2] >> 2) & 0x03
        padding = (data[pos + 2] >> 1) & 0x01
        if version_bits == 1 or layer_bits != 1 or bitrate_index in (0, 15) or rate_index == 3:
            pos += 1
            continue
        mpeg1 = version_bits == 3
        bitrate = _BITRATES[(1 if mpeg1 else 2, 3)][bitrate_index] * 1000
        sample_rate = _SAMPLE_RATES[version_bits][rate_index]
        samples = 1152 if mpeg1 else 576
        length = samples // 8 * bitrate // sample_rate + padding
        if length <= 4:
            pos += 1
            continue
        seconds += samples / sample_rate
        pos += length
    return seconds


def synthesize(text: str, key: str, speaker: str | None, length_scale: float | None) -> tuple[bytes, float]:
    if key.startswith(EDGE_PREFIX):
        return synthesize_edge(text, key, length_scale)
    return synthesize_piper(text, key, speaker, length_scale)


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
    log.info("Listening on port %d, voices in %s, Edge voices %s", PORT, VOICES_DIR,
             "on" if EDGE_ENABLED and edge_tts is not None else "off")
    server.serve_forever()


if __name__ == "__main__":
    main()
