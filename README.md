# Agro Guardian

**FPV livestock monitoring for Android.** Watch the live video from a DIY drone, either straight
from a 5.8 GHz receiver plugged into the phone or through a YOLO analyzer running on a PC. Get its
alerts in real time and export PDF/CSV reports. Everything stays on the phone, in an encrypted
SQLite database.

<p align="center">
  <img src="docs/screenshots/03-video-analyzer.png" width="820" alt="Live analyzed video with YOLO detections">
</p>

> The app's interface is in Spanish (it was built for Spanish-speaking ranch operators). The code,
> comments and documentation are in English.

---

## Features

- **Two video sources, chosen by the user**
  - **USB-OTG receiver (UVC):** the drone's analog 5.8 GHz video goes straight to the phone through
    a UVC receiver (Eachine ROTG01/02, Skydroid and similar). No PC needed.
  - **PC AI analyzer:** the PC captures the same video, runs YOLO, and streams it back to the phone
    either **annotated** (with the detection boxes) or **raw**.
- **Real-time alerts** from the analyzer (people, vehicles, a drop in the herd count…). They are
  delivered over a WebSocket kept alive by a foreground service during the flight, stored with
  their snapshot, and raise a phone notification when severity is high or critical.
- **Flight HUD:** live status, on-screen FPS, round-trip latency, a flight timer, live counts of
  cattle, people and vehicles, alert banners, and manual captures.
- **Event history** with category filters, text search, review status (pending / reviewed / false
  positive), and a detail sheet showing the detection snapshot.
- **Reports in PDF and CSV** for any date range. The PDF includes summary cards, flights,
  detections and snapshots. Files are saved wherever the user chooses, through the system picker,
  so the app needs no storage permission.
- **System status:** USB receiver, analyzer (model, server FPS, inference time, latency), current
  flight, and encrypted storage.
- Local accounts, light/dark/system theme, profile photo, a per-account activity log, and demo data
  for trying the app without hardware.

## Screenshots

| Login | Dashboard | Event history | Event detail |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/01-login.png" width="200"> | <img src="docs/screenshots/02-dashboard.png" width="200"> | <img src="docs/screenshots/05-events.png" width="200"> | <img src="docs/screenshots/06-event-detail.png" width="200"> |

| System status (in flight) | Reports | Analyzer connection | Settings |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/07-status.png" width="200"> | <img src="docs/screenshots/08-reports.png" width="200"> | <img src="docs/screenshots/09-connection.png" width="200"> | <img src="docs/screenshots/10-settings.png" width="200"> |

**Alert received during a flight** (system notification and HUD):

<img src="docs/screenshots/04-video-alert.png" width="820" alt="Alert during a flight">

**Generated PDF report** (first page):

<img src="docs/screenshots/11-report-pdf.png" width="420" alt="PDF report">

> The screenshots come from the Android emulator using the bridge's synthetic `--demo` source, which is why the pasture is drawn.

---

## How it fits together

```
 F450 drone ── EWRF 5.8 GHz analog VTX
                     │  (radio)
        ┌────────────┴─────────────┐
        ▼                          ▼
 UVC receiver (USB-OTG)      5.8 GHz receiver + USB capture card on the PC
        │                          │
        │                   analyzer-bridge/server.py  (OpenCV + Ultralytics YOLO)
        │                          │  HTTPS (pinned) + Bearer token, LAN only
        │                          │   • MJPEG annotated / raw
        │                          │   • WebSocket: stats + alerts
        ▼                          ▼
 ┌──────────────────── Agro Guardian (Android) ────────────────────┐
 │  VideoActivity ─ UvcReceiver (libuvc)  |  MJPEG → VideoFrameView │
 │  FlightService (foreground) ─ WebSocket ─ alerts → SQLCipher DB  │
 │  Dashboard · History · Status · Reports (PDF/CSV) · Settings     │
 └──────────────────────────────────────────────────────────────────┘
```

### Project layout

```
app/src/main/java/fpv/agroguardian/
├── AgroGuardianApp.kt / AppContainer.kt   startup, manual dependency container
├── security/    KeystoreCipher, SecretStore, PasswordHasher, LanAddressValidator, Hex
├── data/        AppDatabase (SQLCipher), repositories, SessionManager, AuditLog, DemoData
├── analyzer/    AnalyzerHttp (pinning/token), AnalyzerClient, AnalyzerProtocol, MjpegParser
├── usb/         UvcReceiver: USB permission + UVC preview
├── flight/      FlightService, LiveState, Notifications
├── report/      ReportGenerator (PDF/CSV), CsvWriter
├── ui/          one package per screen (auth, dashboard, video, events, status, reports, settings)
└── util/        formatting and small view helpers
analyzer-bridge/ server.py (FastAPI), PROTOCOL.md, requirements.txt
```

Plain Android Views with ViewBinding, coroutines and Flow. There is no DI framework or ORM: the
code base is small enough to read top to bottom.

---

## Security model

The phone holds flight footage, locations of a ranch and operator accounts, so security is
treated as a feature.

| Area | What the app does |
|---|---|
| **Data at rest** | The whole database is encrypted with **SQLCipher (AES-256)**. The random 256-bit key is wrapped by an **Android Keystore** AES-GCM key (non-exportable) and lives in `noBackupFilesDir`. If the database cannot be opened, the app does not wipe it. It shows an explicit, confirmed reset instead. `secure_delete` is on. |
| **Passwords** | PBKDF2-HMAC-SHA256 with **210,000 iterations** and a 16-byte random salt, compared in constant time. Old hashes are upgraded at login. Password policy: at least 10 characters, letters plus digits, and it cannot contain the username. Passwords are held in `CharArray`s and wiped after use. |
| **Login** | Generic error messages, the same work done for unknown users (no account enumeration), and a lockout after 5 failures (30 s, doubling each time, up to 15 min). Logins are audited. |
| **Sessions** | A random 32-byte token, wrapped by the Keystore. The database stores only its SHA-256. Idle timeout 7 days, absolute 30 days. Every screen re-checks the session on resume. Changing the password signs out other sessions. |
| **Accounts** | Self sign-up is only open while there are no users. After that, only a logged-in operator can add accounts. |
| **Network** | The analyzer address must be a **private IP literal** (no host names, no public IPs). HTTPS uses **certificate pinning** (SHA-256 of a self-signed certificate) through a custom TrustManager. A **Bearer token** (24+ characters) is sent only to that exact origin, and redirects are never followed. Android 17's *local network* permission is requested before the first connection. |
| **Untrusted input** | Every analyzer message is size-limited (16 KB JSON, 4 MB per frame, 2 MB per snapshot) and validated: ids and snapshot paths by regex, text length-capped and stripped of control characters, numbers range-checked, timestamps sanity-checked. A remote analyzer cannot create "manual capture" events. |
| **Exports** | CSV cells are protected against formula injection (`=`, `+`, `-`, `@`…). Files are written only where the user chooses, through the Storage Access Framework. |
| **Screen and backups** | `FLAG_SECURE` is on by default (it can be turned off in Settings). Cloud backup and device transfer are disabled. Lock-screen notifications hide alert details. Only the launcher activity is exported. |

Known limits: a rooted device, or malware with root, can read memory while the app is unlocked.
Plain HTTP mode (allowed for a quick test on a trusted network) exposes the token on the LAN, and
the app warns about this.

---

## Hardware

| Part | Notes |
|---|---|
| Drone | DIY F450 with an analog camera and an **EWRF 5.8 GHz** video transmitter (e.g. EWRF e7082TM / 708TM2). |
| Phone receiver | Any **UVC** 5.8 GHz OTG receiver: Eachine ROTG01 / ROTG02, Skydroid OTG, and similar. Tune it to the same band/channel as the VTX. |
| PC receiver (analyzer mode) | A 5.8 GHz receiver with AV output plus a USB **capture card** (UVC / "USB video grabber"), or a second UVC OTG receiver plugged into the PC. |

Analog FPV video carries **no telemetry** (no battery, GPS or altitude), so the app doesn't
pretend to show it. Coordinates appear only if your analyzer sends them.

---

## Running the analyzer bridge (PC)

```bash
cd analyzer-bridge
python -m venv .venv && .venv\Scripts\activate      # Linux/macOS: source .venv/bin/activate
pip install -r requirements.txt                      # install the right torch build first if you have a GPU

# Try it without a camera or model (synthetic pasture):
python server.py --demo

# Real run: capture device 0, your own YOLO weights
python server.py --source 0 --model path/to/your-best.pt --conf 0.45
```

On start it prints the PC's LAN address, a random **token** (or pass `--token`/`AGRO_TOKEN`), and
the **SHA-256 fingerprint** of its self-signed certificate (created on first run in
`analyzer-bridge/certs/`, which is git-ignored). In the app, go to **Ajustes → Vídeo y analizador
IA**, enter the IP, port 8443, token and fingerprint, then tap **Probar conexión**.

Useful options: `--no-tls` (HTTP on port 8080), `--cooldown 20` (seconds between alerts of the same
kind), `--lat/--lon` (fixed coordinates to attach to alerts), `--width/--height`, `--quality`.

**Using your own YOLO project:** the bridge only needs class names. `ANIMALS`, `PEOPLE` and
`VEHICLES` at the top of `server.py` map them to the app's counters (custom classes such as `cattle`
work). To reuse your existing pipeline, replace `YoloSource.next()` so that it returns
`(frame, detections, inference_ms)`, and adjust the rules in `AlertEngine`. The full contract is in
[`analyzer-bridge/PROTOCOL.md`](analyzer-bridge/PROTOCOL.md), so you can also implement it in your
own server.

Windows Firewall will ask to allow Python on private networks the first time. Allow it only for
**private** networks.

---

## Building the app

Requirements: Android Studio (recent), JDK 17+ (the JetBrains Runtime bundled with Android Studio
works), and an Android 7.0+ device. The project uses AGP 9 with built-in Kotlin, compileSdk/targetSdk 37.

```bash
./gradlew :app:assembleDebug          # APK in app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest      # JVM unit tests
```

If Gradle can't provision a toolchain, point it at Android Studio's JBR:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat :app:assembleDebug "-Porg.gradle.java.installations.paths=C:/Program Files/Android/Android Studio/jbr"
```

Release builds are minified with R8 (keep rules in `app/src/main/keepRules/rules.keep`). Configure
your own signing before publishing.

### Tests

Unit tests cover the security- and parsing-critical code: password hashing and policy, LAN address
validation, the analyzer protocol parser (malformed, oversized and hostile messages), the MJPEG
parser (size limits, missing headers), CSV formula neutralization, and the lockout schedule.

### First run

1. Create the first account. Sign-up closes after that.
2. Optional: **Ajustes → Datos de ejemplo → Cargar** to explore with sample flights and events.
3. Plug in the UVC receiver, or configure the analyzer, then **Abrir vídeo en vivo → Iniciar vuelo**.

---

## Limitations

- **UVC native libraries are ARM-only** (`armeabi-v7a`, `arm64-v8a`). On x86 emulators, USB video
  reports an error, while the analyzer mode works everywhere.
- The UVC library's native code is not aligned for **16 KB memory pages**. Android 15+ devices that
  use 16 KB pages run it in compatibility mode.
- Video latency in analyzer mode depends on the capture card, inference time and Wi-Fi. For
  piloting, use the direct USB receiver or goggles, and treat the analyzer view as monitoring.
- Reports and alerts are local to one phone. There is no cloud sync, by design.

## Tech stack

Kotlin · Android Views + ViewBinding · Coroutines/Flow · Material Components · OkHttp (MJPEG +
WebSocket) · SQLCipher for Android · Android Keystore · `android.graphics.pdf.PdfDocument` ·
AndroidUSBCamera `libuvc` · Python, FastAPI, OpenCV, Ultralytics YOLO (bridge).
