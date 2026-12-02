# Lumos

[![Validate](https://github.com/cyrilknops/lumos/actions/workflows/validate.yml/badge.svg)](https://github.com/cyrilknops/lumos/actions/workflows/validate.yml) [![Android](https://github.com/cyrilknops/lumos/actions/workflows/android.yml/badge.svg)](https://github.com/cyrilknops/lumos/actions/workflows/android.yml)

Look at a lamp with your Ray-Ban Meta glasses, press the capture button, and say **“turn this light on”** (or **“zet dit licht aan”**). Lumos finds the lamp in the photo and switches it in Home Assistant.

Lumos has two parts:

| Part | Where | What it does |
|---|---|---|
| **Home Assistant integration** `lumos` | `custom_components/lumos` (HACS) | Keeps the taught lamps, gives the room of your phone (from [room-presence](https://github.com/cyrilknops/room-presence)), and switches the light. |
| **Android app** | `android/` | Connects to the glasses with the Meta Wearables Device Access Toolkit (DAT), takes a photo, listens, matches the photo on the phone, and sends the command. |

```
Glasses ──photo, button, speech──▶ Android app ──command(lamp, on, score)──▶ HA integration ──▶ light.turn_on
                                  (match on phone)  ◀──registry, room──────
```

Photos and audio stay on the phone. Home Assistant gets only image embeddings (small number vectors) and 96 px thumbnails.

## How a command works

1. Press the capture button on the glasses (you can change this to a double press or a touchpad tap).
2. The phone beeps. The app takes a photo and listens for 3.5 s, at the same time.
3. The app makes an embedding of the photo (full frame and centre crop) with MobileNetV3 (MediaPipe).
4. It keeps only the lamps in your current room (room-presence sensor of your phone), then compares.
5. The best lamp must have a score ≥ 0.78 and be 0.06 better than the second lamp. Else the app says “Not sure” and does nothing.
6. Home Assistant switches the light. The glasses say “Bureau light on” / “Bureau licht aan”.

Commands (English and Dutch): `turn this light on/off`, `light on/off`, `lamp on/off`, `switch this light`, `toggle`, `zet dit licht aan/uit`, `licht aan/uit`, `doe de lamp uit`, `schakel dit licht`, `wissel`.

## Install

### 1. Home Assistant integration

1. HACS → ⋮ → Custom repositories → `https://github.com/cyrilknops/lumos`, type **Integration**.
2. Install **Lumos**, restart Home Assistant.
3. Settings → Devices & services → Add integration → **Lumos**.
4. Options: minimum score, maximum age of the room value, and the non-admin users that may use the app.

### 2. Android app

1. Download `lumos-<version>.apk` from the [releases](https://github.com/cyrilknops/lumos/releases) (or the `lumos-debug-apk` artifact of a CI run) and install it.
2. In the **Meta AI** app: Settings → App Info → tap the app version number 5 times → turn on **Developer Mode** → **Enable**. Lumos is built for Developer Mode by default.
3. Open Lumos → **Setup**:
   - Enter the local URL (optional) and the remote URL of Home Assistant, then **Save and log in**.
   - **Connect glasses**, then **Allow camera** and **Allow microphone** (the Meta AI app opens).
   - Pick the **room entity** that follows your phone.
4. **Lamps** → **Add lamp** → pick a light → follow the teach steps (the app turns the lamp on, you take 5–10 photos with the capture button, then the same with the lamp off).

### Login

The app uses the normal Home Assistant login page (OAuth). The client id is `https://cyrilknops.github.io/lumos/`; that page lists the `lumos://auth-callback` redirect. **GitHub Pages must serve the `docs/` folder of `main`** (Settings → Pages → Deploy from branch → `main` / `docs`).

## WebSocket API (integration)

| Type | Input | Output |
|---|---|---|
| `lumos/info` | – | name, rev, threshold, room_max_age |
| `lumos/registry` | `since_rev?`, `include_thumbs?` | rev, lamps with references |
| `lumos/lamp/upsert` | `entity_id`, `lamp_id?`, `name?`, `area_id?` | lamp |
| `lumos/lamp/delete` | `lamp_id` | rev |
| `lumos/reference/add` | `lamp_id`, `state` (on/off), `model_id`, `embedding` (base64 float16 LE), `thumb?` (base64 JPEG) | id, dims, rev |
| `lumos/reference/delete` / `clear` | `reference_id` / `lamp_id`, `model_id?` | rev |
| `lumos/room_entities` | – | room_presence sensors |
| `lumos/device/set` | `device_id`, `name`, `room_entity?` | device |
| `lumos/room` | `device_id` | room_entity, area_id, area_name, age_s, fresh |
| `lumos/command` | `lamp_id`, `action` (on/off/toggle), `score`, `margin?`, `device_id?`, `transcript?` | ok, name, state (or reason `low_score`) |
| `lumos/subscribe` | `device_id?` | events `registry` (rev) and `room` |

Admins can always call the API. Other users need to be allowed in the options. Each command fires the `lumos_command` event and updates `sensor.lumos_last_command`.

## Build

```bash
# Integration tests
pip install -r requirements_test.txt
pytest

# Android (JDK 17+, Gradle 8.14, Android SDK 36)
cd android
gradle :core:test :app:assembleDebug
```

The image model (`mobilenet_v3_small.tflite`, MediaPipe) downloads at build time.

Optional `android/local.properties`:

```properties
# Only for a build that uses a Wearables release channel instead of Developer Mode
mwdat_application_id=...
mwdat_client_token=...
# Release signing
lumos_keystore_file=/path/to/lumos.jks
lumos_keystore_password=...
```

## Release

Set `version` in `custom_components/lumos/manifest.json` to the date (for example `2026.12.2`), push a tag with the same name. The release workflow builds the APK and attaches it to the GitHub release. For a signed APK, add the `ANDROID_KEYSTORE_B64` and `ANDROID_KEYSTORE_PASSWORD` repository secrets (key alias `lumos`).

## Limits

- DAT Inputs and Speech are experimental in the Meta SDK: they work in Developer Mode and beta channels, not in production release channels.
- The on-glasses speech recognizer may not support Dutch. Then use **Setup → Phone recognizer** (Android speech recognition with the glasses microphone over Bluetooth).
- Lamps are `light.*` and `switch.*` entities (a relay with a lamp behind it). Entities named `KAON…` (keep always on) are hidden and refused. No brightness or colour.

## License

MIT
