"""
Agro Guardian analyzer bridge.

Runs on the PC next to the 5.8 GHz video receiver (capture card / UVC grabber). It reads the
drone's analog video, runs a YOLO model on every frame and serves the Agro Guardian Android app
over the local network:

    GET  /api/v1/health               JSON status (name, version, model, source, fps, inference_ms)
    GET  /api/v1/stream/annotated     MJPEG (multipart/x-mixed-replace) with YOLO boxes drawn
    GET  /api/v1/stream/raw           MJPEG of the original frames
    GET  /api/v1/snapshots/<id>.jpg   JPEG attached to an alert
    WS   /api/v1/events               hello / stats / alert messages; answers ping with pong

Every request needs "Authorization: Bearer <token>". By default the server uses HTTPS with a
self-signed certificate and prints its SHA-256 fingerprint, which you paste into the app
(Ajustes > Conexión) so the phone trusts exactly this certificate and nothing else.

See PROTOCOL.md for the message formats and README.md for setup.
"""
from __future__ import annotations

import argparse
import asyncio
import datetime as dt
import hashlib
import ipaddress
import json
import os
import random
import secrets
import socket
import sys
import threading
import time
import uuid
from collections import OrderedDict, deque
from dataclasses import dataclass, field
from pathlib import Path

import cv2
import numpy as np
import uvicorn
from fastapi import FastAPI, Header, HTTPException, WebSocket, WebSocketDisconnect
from fastapi.responses import JSONResponse, Response, StreamingResponse

VERSION = "1.0.0"
BOUNDARY = "frame"

# COCO class names grouped the way the app counts them. Adjust if your model has custom classes
# (for example a "cow" model trained on your own herd): only the names matter.
ANIMALS = {"cow", "sheep", "horse", "dog", "cat", "bird", "cattle", "bovine", "goat", "pig"}
PEOPLE = {"person"}
VEHICLES = {"car", "truck", "motorcycle", "bus", "bicycle", "tractor"}


# --------------------------------------------------------------------------------------------
# Shared state between the capture thread and the web server
# --------------------------------------------------------------------------------------------

@dataclass
class Detection:
    name: str
    confidence: float
    box: tuple[int, int, int, int]  # x1, y1, x2, y2


@dataclass
class FrameResult:
    raw_jpeg: bytes
    annotated_jpeg: bytes
    detections: list[Detection]
    inference_ms: float
    sequence: int


@dataclass
class State:
    latest: FrameResult | None = None
    fps: float = 0.0
    condition: threading.Condition = field(default_factory=threading.Condition)
    # Bounded store of alert snapshots (id -> jpeg), oldest evicted first.
    snapshots: "OrderedDict[str, bytes]" = field(default_factory=OrderedDict)
    snapshot_lock: threading.Lock = field(default_factory=threading.Lock)

    def publish(self, result: FrameResult, fps: float) -> None:
        with self.condition:
            self.latest = result
            self.fps = fps
            self.condition.notify_all()

    def wait_next(self, after: int, timeout: float = 2.0) -> FrameResult | None:
        """Blocks until a frame newer than `after` exists (or timeout). Slow clients skip frames."""
        with self.condition:
            self.condition.wait_for(lambda: self.latest is not None and self.latest.sequence > after, timeout)
            return self.latest

    def add_snapshot(self, jpeg: bytes, keep: int = 100) -> str:
        snap_id = uuid.uuid4().hex[:24]
        with self.snapshot_lock:
            self.snapshots[snap_id] = jpeg
            while len(self.snapshots) > keep:
                self.snapshots.popitem(last=False)
        return snap_id


# --------------------------------------------------------------------------------------------
# Frame sources: real capture + YOLO, or a synthetic demo
# --------------------------------------------------------------------------------------------

def encode(frame: np.ndarray, quality: int) -> bytes:
    ok, buf = cv2.imencode(".jpg", frame, [cv2.IMWRITE_JPEG_QUALITY, quality])
    if not ok:
        raise RuntimeError("JPEG encoding failed")
    return buf.tobytes()


def draw(frame: np.ndarray, detections: list[Detection]) -> np.ndarray:
    """Draws boxes in the app's palette: green animals, red people, amber vehicles."""
    out = frame.copy()
    for det in detections:
        if det.name in PEOPLE:
            color = (85, 85, 255)
        elif det.name in VEHICLES:
            color = (0, 176, 255)
        else:
            color = (136, 255, 57)
        x1, y1, x2, y2 = det.box
        cv2.rectangle(out, (x1, y1), (x2, y2), color, 2)
        label = f"{det.name} {det.confidence:.0%}"
        (tw, th), _ = cv2.getTextSize(label, cv2.FONT_HERSHEY_SIMPLEX, 0.5, 1)
        cv2.rectangle(out, (x1, max(0, y1 - th - 6)), (x1 + tw + 6, y1), color, -1)
        cv2.putText(out, label, (x1 + 3, y1 - 4), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (10, 16, 9), 1, cv2.LINE_AA)
    return out


class YoloSource:
    """Reads the capture device with OpenCV and runs an Ultralytics YOLO model."""

    def __init__(self, source: str, model_path: str, confidence: float, width: int, height: int):
        from ultralytics import YOLO  # imported here so --demo works without it installed

        self.model = YOLO(model_path)
        self.model_name = Path(model_path).stem
        self.confidence = confidence
        self.source_name = source
        capture_arg: int | str = int(source) if source.isdigit() else source
        # CAP_DSHOW opens USB grabbers faster and more reliably on Windows.
        backend = cv2.CAP_DSHOW if os.name == "nt" and isinstance(capture_arg, int) else cv2.CAP_ANY
        self.capture = cv2.VideoCapture(capture_arg, backend)
        if width and height:
            self.capture.set(cv2.CAP_PROP_FRAME_WIDTH, width)
            self.capture.set(cv2.CAP_PROP_FRAME_HEIGHT, height)
        if not self.capture.isOpened():
            raise SystemExit(f"Cannot open video source {source!r}. Try --source 0, 1, 2… or a file/URL.")

    def next(self) -> tuple[np.ndarray, list[Detection], float] | None:
        ok, frame = self.capture.read()
        if not ok:
            return None
        start = time.perf_counter()
        result = self.model.predict(frame, conf=self.confidence, verbose=False)[0]
        inference_ms = (time.perf_counter() - start) * 1000
        detections = []
        for box in result.boxes:
            name = result.names[int(box.cls)]
            x1, y1, x2, y2 = (int(v) for v in box.xyxy[0].tolist())
            detections.append(Detection(name, float(box.conf), (x1, y1, x2, y2)))
        return frame, detections, inference_ms


class DemoSource:
    """Synthetic pasture with wandering cattle and an occasional intruder. No camera or model needed."""

    model_name = "demo-synthetic"
    source_name = "demo"

    def __init__(self, width: int = 720, height: int = 480):
        self.w, self.h = width, height
        self.t0 = time.time()
        self.cows = [[random.uniform(60, width - 120), random.uniform(160, height - 80),
                      random.uniform(-1, 1), random.uniform(-0.5, 0.5)] for _ in range(9)]
        rng = np.random.default_rng(7)
        grass = rng.integers(0, 28, (height, width, 1), dtype=np.uint8)
        self.background = np.concatenate([grass // 3 + 30, grass + 95, grass // 2 + 45], axis=2).astype(np.uint8)
        self.background[:110] = (190, 150, 110)  # sky
        cv2.rectangle(self.background, (0, 105), (width, 115), (40, 70, 40), -1)  # tree line

    def next(self) -> tuple[np.ndarray, list[Detection], float]:
        time.sleep(1 / 20)
        frame = self.background.copy()
        detections: list[Detection] = []
        for cow in self.cows:
            cow[0] = min(max(cow[0] + cow[2], 10), self.w - 90)
            cow[1] = min(max(cow[1] + cow[3], 140), self.h - 60)
            if random.random() < 0.01:
                cow[2], cow[3] = random.uniform(-1, 1), random.uniform(-0.5, 0.5)
            x, y = int(cow[0]), int(cow[1])
            cv2.ellipse(frame, (x + 38, y + 22), (36, 20), 0, 0, 360, (235, 235, 235), -1)
            cv2.ellipse(frame, (x + 30, y + 18), (12, 8), 20, 0, 360, (30, 30, 30), -1)
            cv2.circle(frame, (x + 76, y + 14), 11, (220, 220, 220), -1)
            detections.append(Detection("cow", random.uniform(0.82, 0.96), (x - 2, y, x + 90, y + 46)))
        # An intruder walks across for ~8 s every 40 s, then a pickup truck.
        phase = (time.time() - self.t0) % 40
        if 20 < phase < 28:
            px = int((phase - 20) / 8 * (self.w - 60))
            cv2.rectangle(frame, (px + 10, 300), (px + 30, 360), (60, 40, 120), -1)
            cv2.circle(frame, (px + 20, 290), 10, (120, 150, 190), -1)
            detections.append(Detection("person", random.uniform(0.86, 0.94), (px + 4, 276, px + 36, 362)))
        if 30 < phase < 36:
            vx = int(self.w - (phase - 30) / 6 * (self.w + 120))
            cv2.rectangle(frame, (vx, 130), (vx + 110, 170), (40, 40, 160), -1)
            detections.append(Detection("truck", random.uniform(0.75, 0.9), (vx - 4, 124, vx + 114, 176)))
        cv2.putText(frame, "DEMO", (self.w - 80, self.h - 12), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (255, 255, 255), 1)
        return frame, detections, random.uniform(18, 26)


# --------------------------------------------------------------------------------------------
# Alert rules
# --------------------------------------------------------------------------------------------

class AlertEngine:
    """Turns detections into alerts. Each rule has a cooldown so a person standing in view does
    not raise one alert per frame."""

    def __init__(self, cooldown: float, lat: float | None, lon: float | None):
        self.cooldown = cooldown
        self.lat, self.lon = lat, lon
        self.last: dict[str, float] = {}
        self.herd_history: deque[int] = deque(maxlen=300)

    def _ready(self, key: str, now: float) -> bool:
        if now - self.last.get(key, 0) < self.cooldown:
            return False
        self.last[key] = now
        return True

    def evaluate(self, detections: list[Detection]) -> list[dict]:
        now = time.time()
        people = [d for d in detections if d.name in PEOPLE]
        vehicles = [d for d in detections if d.name in VEHICLES]
        animals = [d for d in detections if d.name in ANIMALS]
        self.herd_history.append(len(animals))
        alerts = []
        if people and self._ready("person", now):
            n = len(people)
            alerts.append(self._alert(
                now, "PERSON", "person", max(d.confidence for d in people), "CRITICAL" if n >= 3 else "HIGH",
                "Persona detectada en el potrero" if n == 1 else f"{n} personas detectadas",
                "Posible intrusión cerca del ganado. Verifica el área.", n))
        if vehicles and self._ready("vehicle", now):
            alerts.append(self._alert(
                now, "VEHICLE", vehicles[0].name, max(d.confidence for d in vehicles), "MEDIUM",
                "Vehículo detectado", "Vehículo en el área monitoreada.", len(vehicles)))
        # Herd drop: the median of the last ~15 s fell by a third versus the previous window.
        if len(self.herd_history) == self.herd_history.maxlen and self._ready("herd", now):
            history = list(self.herd_history)
            before, recent = float(np.median(history[:150])), float(np.median(history[150:]))
            if before >= 3 and recent <= before * 2 / 3:
                alerts.append(self._alert(
                    now, "ANIMAL", "cow", 0.0, "HIGH", "Disminución del conteo de ganado",
                    f"El conteo bajó de {before:.0f} a {recent:.0f} cabezas.", int(recent)))
            else:
                self.last.pop("herd")  # nothing to report: do not start the cooldown
        return alerts

    def _alert(self, now, category, label, confidence, severity, title, description, count) -> dict:
        alert = {
            "type": "alert", "id": uuid.uuid4().hex[:24], "ts": now, "category": category,
            "label": label, "severity": severity, "title": title, "description": description, "count": count,
        }
        if confidence:
            alert["confidence"] = round(confidence, 3)
        if self.lat is not None and self.lon is not None:
            alert["lat"], alert["lon"] = self.lat, self.lon
        return alert


# --------------------------------------------------------------------------------------------
# Capture loop (background thread)
# --------------------------------------------------------------------------------------------

class Pipeline(threading.Thread):
    def __init__(self, source, state: State, engine: AlertEngine, quality: int):
        super().__init__(daemon=True)
        self.source, self.state, self.engine, self.quality = source, state, engine, quality
        self.alert_queue: "deque[dict]" = deque(maxlen=200)
        self.counts = {"animals": 0, "people": 0, "vehicles": 0}
        self.inference_ms = 0.0

    def run(self) -> None:
        sequence, window_start, window_frames, fps = 0, time.time(), 0, 0.0
        while True:
            item = self.source.next()
            if item is None:
                time.sleep(0.2)  # capture hiccup (receiver lost signal): keep trying
                continue
            frame, detections, inference_ms = item
            annotated = draw(frame, detections)
            sequence += 1
            window_frames += 1
            if time.time() - window_start >= 1:
                fps = window_frames / (time.time() - window_start)
                window_start, window_frames = time.time(), 0
            self.inference_ms = inference_ms
            self.counts = {
                "animals": sum(d.name in ANIMALS for d in detections),
                "people": sum(d.name in PEOPLE for d in detections),
                "vehicles": sum(d.name in VEHICLES for d in detections),
            }
            annotated_jpeg = encode(annotated, self.quality)
            self.state.publish(FrameResult(encode(frame, self.quality), annotated_jpeg, detections, inference_ms, sequence), fps)
            for alert in self.engine.evaluate(detections):
                snap_id = self.state.add_snapshot(annotated_jpeg)
                alert["snapshot"] = f"/api/v1/snapshots/{snap_id}.jpg"
                self.alert_queue.append(alert)


# --------------------------------------------------------------------------------------------
# Web server
# --------------------------------------------------------------------------------------------

def create_app(state: State, pipeline: Pipeline, token: str, source) -> FastAPI:
    app = FastAPI(title="Agro Guardian analyzer bridge", version=VERSION, docs_url=None, redoc_url=None, openapi_url=None)
    expected = f"Bearer {token}".encode()

    def authorized(header: str | None) -> bool:
        return header is not None and secrets.compare_digest(header.encode(), expected)

    def require(authorization: str | None) -> None:
        if not authorized(authorization):
            raise HTTPException(status_code=401, detail="unauthorized")

    @app.get("/api/v1/health")
    def health(authorization: str | None = Header(default=None)):
        require(authorization)
        return JSONResponse({
            "name": "agro-guardian-bridge", "version": VERSION, "model": source.model_name,
            "source": source.source_name, "fps": round(state.fps, 1), "inference_ms": round(pipeline.inference_ms, 1),
        })

    def mjpeg(annotated: bool):
        def frames():
            last = 0
            while True:
                result = state.wait_next(last)
                if result is None or result.sequence == last:
                    continue
                last = result.sequence
                jpeg = result.annotated_jpeg if annotated else result.raw_jpeg
                yield (f"--{BOUNDARY}\r\nContent-Type: image/jpeg\r\nContent-Length: {len(jpeg)}\r\n\r\n").encode() + jpeg + b"\r\n"

        return StreamingResponse(frames(), media_type=f"multipart/x-mixed-replace; boundary={BOUNDARY}",
                                 headers={"Cache-Control": "no-store"})

    @app.get("/api/v1/stream/annotated")
    def stream_annotated(authorization: str | None = Header(default=None)):
        require(authorization)
        return mjpeg(True)

    @app.get("/api/v1/stream/raw")
    def stream_raw(authorization: str | None = Header(default=None)):
        require(authorization)
        return mjpeg(False)

    @app.get("/api/v1/snapshots/{name}")
    def snapshot(name: str, authorization: str | None = Header(default=None)):
        require(authorization)
        snap_id = name.removesuffix(".jpg")
        with state.snapshot_lock:
            jpeg = state.snapshots.get(snap_id)
        if jpeg is None:
            raise HTTPException(status_code=404, detail="not found")
        return Response(jpeg, media_type="image/jpeg", headers={"Cache-Control": "no-store"})

    @app.websocket("/api/v1/events")
    async def events(ws: WebSocket):
        if not authorized(ws.headers.get("authorization")):
            await ws.close(code=1008)
            return
        await ws.accept()
        await ws.send_text(json.dumps({"type": "hello", "server_version": VERSION, "model": source.model_name,
                                       "source": source.source_name}))
        # Each client only gets alerts raised after it connected.
        seen_ids = {a["id"] for a in pipeline.alert_queue}

        async def receive():
            while True:
                text = await ws.receive_text()
                if len(text) > 1024:
                    continue
                try:
                    msg = json.loads(text)
                except ValueError:
                    continue
                if isinstance(msg, dict) and msg.get("type") == "ping":
                    t = msg.get("t") if isinstance(msg.get("t"), int) else 0
                    await ws.send_text(json.dumps({"type": "pong", "t": t}))

        async def send():
            last_stats = 0.0
            while True:
                for alert in list(pipeline.alert_queue):
                    if alert["id"] not in seen_ids:
                        seen_ids.add(alert["id"])
                        await ws.send_text(json.dumps(alert, ensure_ascii=False))
                if len(seen_ids) > 1000:
                    seen_ids.intersection_update(a["id"] for a in pipeline.alert_queue)
                if time.time() - last_stats >= 1:
                    last_stats = time.time()
                    await ws.send_text(json.dumps({"type": "stats", "fps": round(state.fps, 1),
                                                   "inference_ms": round(pipeline.inference_ms, 1), **pipeline.counts}))
                await asyncio.sleep(0.1)

        tasks = [asyncio.create_task(receive()), asyncio.create_task(send())]
        try:
            await asyncio.wait(tasks, return_when=asyncio.FIRST_EXCEPTION)
        except WebSocketDisconnect:
            pass
        finally:
            for task in tasks:
                task.cancel()

    return app


# --------------------------------------------------------------------------------------------
# TLS certificate
# --------------------------------------------------------------------------------------------

def local_ips() -> list[str]:
    ips = {"127.0.0.1"}
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("10.255.255.255", 1))  # no packet is sent; this just picks the LAN interface
            ips.add(s.getsockname()[0])
    except OSError:
        pass
    return sorted(ips)


def ensure_certificate(directory: Path) -> tuple[Path, Path, str]:
    """Creates a self-signed certificate on first run and returns (cert, key, sha256 fingerprint)."""
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec
    from cryptography.x509.oid import NameOID

    directory.mkdir(parents=True, exist_ok=True)
    cert_path, key_path = directory / "bridge-cert.pem", directory / "bridge-key.pem"
    if not cert_path.exists() or not key_path.exists():
        key = ec.generate_private_key(ec.SECP256R1())
        name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "agro-guardian-bridge")])
        now = dt.datetime.now(dt.timezone.utc)
        cert = (
            x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(x509.random_serial_number())
            .not_valid_before(now - dt.timedelta(days=1)).not_valid_after(now + dt.timedelta(days=825))
            .add_extension(x509.SubjectAlternativeName([x509.IPAddress(ipaddress.ip_address(ip)) for ip in local_ips()]), False)
            .sign(key, hashes.SHA256())
        )
        key_path.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                               serialization.NoEncryption()))
        if os.name != "nt":
            key_path.chmod(0o600)
        cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    der = __import__("ssl").PEM_cert_to_DER_cert(cert_path.read_text())
    fingerprint = hashlib.sha256(der).hexdigest().upper()
    return cert_path, key_path, ":".join(fingerprint[i:i + 2] for i in range(0, 64, 2))


# --------------------------------------------------------------------------------------------

def main() -> None:
    parser = argparse.ArgumentParser(description="Agro Guardian analyzer bridge (YOLO → Android app)")
    parser.add_argument("--source", default="0", help="capture device index (0, 1…), video file or stream URL")
    parser.add_argument("--model", default="yolov8n.pt", help="YOLO weights (your own .pt works too)")
    parser.add_argument("--conf", type=float, default=0.4, help="minimum detection confidence")
    parser.add_argument("--width", type=int, default=720)
    parser.add_argument("--height", type=int, default=480)
    parser.add_argument("--host", default="0.0.0.0", help="interface to listen on")
    parser.add_argument("--port", type=int, default=None, help="default 8443 with TLS, 8080 without")
    parser.add_argument("--token", default=os.environ.get("AGRO_TOKEN"), help="bearer token (or env AGRO_TOKEN)")
    parser.add_argument("--no-tls", action="store_true", help="plain HTTP (only on a network you trust)")
    parser.add_argument("--cert-dir", default=str(Path(__file__).with_name("certs")))
    parser.add_argument("--cooldown", type=float, default=20.0, help="seconds between alerts of the same kind")
    parser.add_argument("--lat", type=float, default=None, help="fixed latitude to attach to alerts")
    parser.add_argument("--lon", type=float, default=None, help="fixed longitude to attach to alerts")
    parser.add_argument("--quality", type=int, default=75, help="JPEG quality of the streams")
    parser.add_argument("--demo", action="store_true", help="synthetic video, no camera or model needed")
    args = parser.parse_args()
    sys.stdout.reconfigure(line_buffering=True)  # show the token/fingerprint even when piped to a file

    token = args.token or secrets.token_urlsafe(32)
    if len(token) < 24:
        raise SystemExit("The token must be at least 24 characters long.")
    port = args.port or (8080 if args.no_tls else 8443)

    source = DemoSource(args.width, args.height) if args.demo else YoloSource(args.source, args.model, args.conf, args.width, args.height)
    state = State()
    pipeline = Pipeline(source, state, AlertEngine(args.cooldown, args.lat, args.lon), args.quality)
    pipeline.start()
    app = create_app(state, pipeline, token, source)

    ssl_args = {}
    print("\n=== Agro Guardian analyzer bridge", VERSION, "===")
    print("Addresses :", ", ".join(f"{ip}:{port}" for ip in local_ips()))
    print("Token     :", token)
    if args.no_tls:
        print("TLS       : OFF (plain HTTP) — turn off 'Usar HTTPS' in the app")
    else:
        cert, key, fingerprint = ensure_certificate(Path(args.cert_dir))
        ssl_args = {"ssl_certfile": str(cert), "ssl_keyfile": str(key)}
        print("TLS       : ON — paste this SHA-256 fingerprint in the app:")
        print("            ", fingerprint)
    print()
    uvicorn.run(app, host=args.host, port=port, log_level="warning", **ssl_args)


if __name__ == "__main__":
    main()
