# Baby Room Panel

[العربية](README.md) · English

A small open-source Android app (Java, no third-party libraries) that turns an old phone or tablet into
one device for a baby's room, connected to [Home Assistant](https://www.home-assistant.io/):

- **A wall panel** in landscape: clock with the Hijri date, the baby card (name, age), room comfort,
  temperature and humidity, the room light, sleep sounds and growth stages. Five color themes, Arabic and English.
- **Sleep sounds that play from the device itself, offline**: six sounds the app generates (white, pink and
  brown noise, shushing, heartbeat, ocean waves), three bundled public-domain nature recordings (rain, waves,
  stream), and your own audio files (uploaded from the web page or copied over USB). A sleep timer fades out
  and stops, even if Home Assistant is down.
- **A cry detector**: the microphone listens to the room and the app recognizes crying by its pitch, so white
  noise, rain or waves are not counted as crying. **The sound is analysed on the device only. It is never
  recorded, saved or sent.** Home Assistant gets "crying / not crying" and a sound level. An optional
  auto-soothe plays the last sleep sound. It stays off until you turn it on.
- **An ESPHome device in Home Assistant**: it is discovered automatically and talks the real ESPHome native
  API, with Noise encryption, written in plain Java. It provides a media player (TTS, adhan, any URL), a
  night mode, screen brightness, battery and Wi-Fi sensors, the cry sensors, sleep-sound selects, and
  switches for everything on the panel.
- **Screensavers**: baby face, night sky, big clock, balloons, baby photo.
- **A web settings page** on port 8080, protected by a 6-digit access code.
- **A setup wizard**, an optional **kiosk lock** (device owner), start on boot, and wake when the device is picked up.

Runs on Android 5.0+ phones and tablets. It was first built for a Galaxy J7 (Android 6.0.1).

## Quick start

1. Install `BabyRoomPanel.apk` from the **Releases** page (or build it, see below).
2. Open the app. The wizard signs in to Home Assistant, then lets you pick the entities, the screen
   options and the battery settings. On Android 10+, also allow **"Display over other apps"** so the
   panel can open by itself after a restart.
3. In Home Assistant, go to **Settings > Devices & services**. Add the discovered **ESPHome** device
   (`baby-room`) and paste the encryption key that the wizard shows.
4. Optional: copy `homeassistant/packages/baby_room.yaml` to `/config/packages/`. It adds the adhan
   automation (MAWAQIT), the automatic night mode, and the crying and battery-temperature alerts.

The full guide, in Arabic, is in [README.md](README.md).

## Build

Requires JDK 17 and the Android SDK (put `sdk.dir=...` in `android-app/local.properties`, or set `ANDROID_HOME`).

```sh
cd android-app
./gradlew assembleRelease        # Windows: .\gradlew.bat assembleRelease
```

The output is `android-app/app/build/outputs/apk/release/app-release.apk`. The release build is signed
with your local debug key, because the app is meant to be sideloaded.

## Layout

| Path | What |
|---|---|
| `android-app/app/src/main/java/com/babyroom/panel/` | The app. `esphome/` holds the ESPHome API, protobuf and Noise. `CryDetector`, `SoundGen`, `Player`, `RoomService`, ... |
| `android-app/app/src/main/assets/` | `setup.html` (wizard), `web.html` (web settings), `sounds/` (bundled recordings) |
| `homeassistant/www/babyroom/panel.html` | The panel page. It is bundled into the app at build time and can also be opened in a browser. |
| `homeassistant/packages/baby_room.yaml` | Optional Home Assistant package |

## License

MIT (see [LICENSE](LICENSE)). The bundled recordings are public domain (see [sounds/LICENSES.md](sounds/LICENSES.md)).
