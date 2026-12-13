# Agro Guardian analyzer protocol (v1)

The contract between the Android app and the PC analyzer. `server.py` implements it, but any
server that follows it works with the app (for example, your own YOLO project with a small
FastAPI/Flask layer on top).

## Transport and authentication

- Base URL: `https://<pc-lan-ip>:8443` (recommended) or `http://<pc-lan-ip>:8080`.
- The app only accepts **private IP literals**: 10/8, 172.16/12, 192.168/16, 127/8, 169.254/16,
  100.64/10 (CGNAT / Tailscale), and IPv6 `::1`, `fe80::/10`, `fc00::/7`. Host names are refused,
  so DNS cannot redirect it.
- **TLS:** the app trusts exactly one certificate, the one whose SHA-256 fingerprint (of the DER
  encoding) the user pasted. A self-signed certificate is expected. Certificate authorities and
  host names in the certificate are not used.
- **Authorization:** every HTTP request and the WebSocket handshake carry
  `Authorization: Bearer <token>`. The token must be at least 24 characters. Compare it in
  constant time (`secrets.compare_digest`). Answer `401` when it is wrong or missing.
- The app sends the token only to the configured scheme, host and port. It does not follow redirects.

## Endpoints

### `GET /api/v1/health`

```json
{"name": "agro-guardian-bridge", "version": "1.0.0", "model": "yolov8n", "source": "0", "fps": 24.8, "inference_ms": 18.2}
```

The app reads at most 64 KB. Used by "Probar conexión".

### `GET /api/v1/stream/annotated` and `GET /api/v1/stream/raw`

The video as MJPEG: `Content-Type: multipart/x-mixed-replace; boundary=frame`. Each part:

```
--frame\r\n
Content-Type: image/jpeg\r\n
Content-Length: 48213\r\n
\r\n
<JPEG bytes>\r\n
```

- `annotated` has the detections drawn; `raw` is the original frame.
- `Content-Length` is strongly recommended. Without it, the app falls back to scanning for JPEG markers.
- Frames larger than 4 MB are rejected, and header lines are limited in length.
- Send only the newest frame to a slow client (drop frames instead of queuing them).

### `GET /api/v1/snapshots/<id>.jpg`

The JPEG attached to an alert. `<id>` matches `[A-Za-z0-9_-]{1,64}`. Maximum 2 MB, and it must start with `FF D8`.

### `WS /api/v1/events`

Text frames with one JSON object each, maximum 16 KB. Unknown `type`s are ignored.

**Server → app**

| type    | fields |
|---------|--------|
| `hello` | `server_version`, `model`, `source`. Sent once, right after connecting. |
| `stats` | `fps`, `inference_ms`, `animals`, `people`, `vehicles`: what is in view *now*. About once per second. |
| `alert` | see below |
| `pong`  | `t`: the value received in `ping`, echoed back unchanged |

```json
{
  "type": "alert",
  "id": "4f1c2a9be0d34c51a7e2",
  "ts": 1797131853.64,
  "category": "PERSON",
  "label": "person",
  "confidence": 0.91,
  "severity": "HIGH",
  "title": "Persona detectada en el potrero",
  "description": "Posible intrusión cerca del ganado.",
  "count": 1,
  "lat": 6.2325,
  "lon": -72.3448,
  "snapshot": "/api/v1/snapshots/1d5d88310a8d469db94b923c.jpg"
}
```

| field | rules |
|-------|-------|
| `id` | **required**, `[A-Za-z0-9_-]{1,64}`, unique. The app ignores repeated ids, so resending after a reconnect is safe. |
| `ts` | epoch **seconds** (float). If it is missing, older than one day or more than 5 minutes in the future of the phone's clock, the phone's time is used. |
| `category` | `ANIMAL`, `PERSON`, `VEHICLE`, `INTRUSION`, `OTHER` |
| `severity` | `LOW`, `MEDIUM`, `HIGH`, `CRITICAL`. `HIGH` and above raise a phone notification. |
| `confidence` | 0–1, optional |
| `title` / `description` / `label` | text, cut to 120 / 500 / 40 characters; control characters are removed |
| `count` | optional integer |
| `lat` / `lon` | optional; the analog video has no GPS, so only send them if you know them |
| `snapshot` | optional; must be exactly `/api/v1/snapshots/<id>.jpg` |

**App → server**

```json
{"type": "ping", "t": 1797131853123}
```

Every 3 s. Answer with `pong` and the same `t`. The app uses this to show the round-trip latency.

## Reconnection

During a flight, the app keeps the WebSocket open from a foreground service. It reconnects with
exponential backoff (1 s → 15 s). The video stream reconnects on its own, independently.
