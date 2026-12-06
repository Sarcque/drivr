<div align="center">

<img src="site/assets/icon.svg" width="72" alt="Drivr">

# Drivr

### See the road before you drive it.

Lane-level navigation for Android, built on OpenStreetMap.<br>
Every lane, every arrow, and the one you should be in. Free and open: no account, no API keys.

[**Download for Android**](https://github.com/Sarcque/drivr/releases/download/latest/drivr.apk) &nbsp;·&nbsp;
[Landing page](https://sarcque.github.io/drivr/) &nbsp;·&nbsp;
[Watch the drive](site/assets/media/drivr-film.mp4) &nbsp;·&nbsp;
[How it works](docs/android.md)

![Android 8+](https://img.shields.io/badge/Android-8.0%2B-0E1114?style=flat-square&logo=android&logoColor=F2F0EA)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-1F6BFF?style=flat-square&logo=kotlin&logoColor=white)
![OpenStreetMap](https://img.shields.io/badge/map%20data-OpenStreetMap-0F7A4A?style=flat-square&logo=openstreetmap&logoColor=white)
![No API keys](https://img.shields.io/badge/API%20keys-none-F5C04A?style=flat-square)

<img src="docs/readme/hero.gif" width="760" alt="Drivr on the A2 past Utrecht: keep left, use the left 2 lanes, with the fork painted on the map">

<sub>The A2 splits past Utrecht. Drivr lights up the left two lanes and paints the fork on the map.
Rendered from the app's own map style and layers on a real Valhalla route.</sub>

</div>

---

## Why Drivr

Most navigation apps show you a line. Drivr shows you the road: the lanes from OpenStreetMap's
`lanes` and `turn:lanes` tags, drawn like the carriageway with its dashed dividers and painted
arrows, and the lanes you need lit up in blue. It starts early ("Move right now · up to 4 lanes"),
paints the next turn on the map through the real junction, and with the phone in a holder it lays
the route right over the camera image.

Everything is built from open parts. There is no paid service behind it and nothing to sign in to.

## Features

<table>
<tr>
<td width="50%" valign="top">

**On the road**
- 🛣️ **Lane guidance** from OSM `turn:lanes`, with the lanes to use highlighted and early lane-change prompts
- 🟦 **AR blue lane carpet** on the camera image, locked to the lane lines, with chevron boards at the turn
- 📷 **Camera lane detection**: sees which lane you're in and says exactly how many lanes to move
- ↪️ **Turn painted on the map**, through the real junction
- 🌙 **Night map** that switches at sunset where you are
- 📡 **Keeps going in tunnels** with the gyroscope and accelerometer

</td>
<td width="50%" valign="top">

**Around the drive**
- 🚦 **Live traffic** from NDW (Netherlands), routes ranked with it, a way around jams, jam countdown
- 📸 **Speed cameras** and average-speed sections from OSM, with your running average
- ⛽ **Stops en route**: fuel, charging, food, coffee, parking, in driving order, one tap to add
- 🎙️ **Handsfree “Hey Drivr”** in English, Dutch, German, French and Spanish, recognised on the phone
- 🗺️ **Offline maps and search** for the Netherlands, Belgium and Luxembourg
- 🚗 **Android Auto** with Drivr's own map and lane arrows on the car screen
- 🧾 **Trip recorder** to replay a drive exactly (developer setting)

</td>
</tr>
</table>

## Screens

<table>
<tr>
<td align="center"><img src="site/assets/screens/ar-turn.webp" width="180" alt="AR view: blue carpet into a right turn"><br><sub>AR carpet into the turn</sub></td>
<td align="center"><img src="site/assets/screens/ar-sun.webp" width="180" alt="AR view in low sun with a car ahead"><br><sub>Low sun, car ahead</sub></td>
<td align="center"><img src="site/assets/screens/ar-rain.webp" width="180" alt="AR view in the rain"><br><sub>Straight, in the rain</sub></td>
<td align="center"><img src="site/assets/screens/ar-wrong-way.webp" width="180" alt="Wrong way warning"><br><sub>Wrong way: red, at once</sub></td>
</tr>
<tr>
<td align="center"><img src="site/assets/screens/rush-hour.webp" width="180" alt="Route choice ranked with live traffic"><br><sub>Routes ranked with traffic</sub></td>
<td align="center"><img src="site/assets/screens/faster-offer.webp" width="180" alt="Faster route offered while driving"><br><sub>Faster route, never forced</sub></td>
<td align="center"><img src="site/assets/screens/fuel.webp" width="180" alt="Fuel stations along the route"><br><sub>Fuel along the route</sub></td>
<td align="center"><img src="site/assets/screens/camera.webp" width="180" alt="Speed camera warning"><br><sub>Speed cameras</sub></td>
</tr>
<tr>
<td align="center"><img src="site/assets/screens/turns.webp" width="180" alt="Turn list with shields and lane advice"><br><sub>Turn list that reads like signs</sub></td>
<td align="center"><img src="site/assets/screens/voice-listening.webp" width="180" alt="Hey Drivr listening"><br><sub>“Hey Drivr”</sub></td>
<td align="center"><img src="site/assets/screens/lang-nl.webp" width="180" alt="Lane banner in Dutch"><br><sub>Five languages</sub></td>
<td align="center"><img src="site/assets/screens/music.webp" width="180" alt="Music card over the map"><br><sub>Your music, one row</sub></td>
</tr>
</table>

<table>
<tr>
<td align="center"><img src="site/assets/media/town.en.jpg" alt="City driving with 3D buildings from OSM"><br><sub>City streets and buildings from OSM</sub></td>
<td align="center"><img src="site/assets/media/traffic.en.jpg" alt="Traffic jam warning on the A2 with the delay in the arrival time"><br><sub>A jam ahead, delay in the arrival time</sub></td>
<td align="center"><img src="site/assets/media/night.en.jpg" alt="Night map in Amsterdam"><br><sub>Night map</sub></td>
</tr>
</table>

<p align="center"><img src="docs/android-auto/android-auto-screens.png" width="900" alt="Drivr on Android Auto: lane arrows on the car screen, day and night"><br>
<sub>Android Auto: the same trip on the car screen, lane arrows included.</sub></p>

## Download

**[drivr.apk](https://github.com/Sarcque/drivr/releases/download/latest/drivr.apk)**, Android 8.0 or newer.

CI builds every push to `main` and replaces the APK on the
[latest release](https://github.com/Sarcque/drivr/releases/tag/latest), so this one link always has
the newest build. It's a debug build signed with a fixed key, so a new APK installs as an update over
the old one and keeps your settings. Open the downloaded file on your phone and allow your browser to
install apps when Android asks.

## Status

Drivr is a working prototype, used for test drives in the Netherlands. The lane guidance, the AR
overlay, camera lane detection, sensor fusion and the high-speed behaviour are tested on simulated
drives in the test suite (for example, the mean position error in a 2.5 km tunnel with a 45 s queue
goes from 1.35 km to 16 m). Testing in a real car is ongoing, so expect rough edges. Live traffic
covers the Netherlands only, routing needs a connection, and the app uses free public servers that
are not meant for a real release. The full list is in [Known limits](docs/android.md#known-limits).

## Build and test

You need JDK 21 and the Android SDK (or just Android Studio).

```sh
cd android
./gradlew assembleDebug            # APK in app/build/outputs/apk/debug/
./gradlew verifyPaparazziDebug     # unit tests, simulated drives and screenshot tests
./gradlew recordPaparazziDebug     # re-record screenshots after UI changes
```

Routing works out of the box on the free FOSSGIS Valhalla server. To use your own server (or Stadia
Maps), set `drivr.routingUrls` in `android/local.properties`; [routing/](routing/README.md) has a
ready Docker setup for the Netherlands, Belgium, Luxembourg and Germany. Android Auto can be tried
without a car on the Desktop Head Unit, see [docs/android-auto](docs/android-auto/README.md).

The landing page is static: `python3 -m http.server -d site 8000` and open http://localhost:8000.

## Tech stack

| | |
|---|---|
| App | Kotlin, Jetpack Compose, Android 8+ (no Google Play Services) |
| Map rendering | [MapLibre Native](https://maplibre.org) via maplibre-compose, Drivr's own [style](style/) |
| Turn-by-turn | [Ferrostar](https://github.com/stadiamaps/ferrostar) |
| Routing and lane data | [Valhalla](https://github.com/valhalla/valhalla), with failover over several servers |
| Voice | Android TTS, [Vosk](https://alphacephei.com/vosk/) speech recognition on the phone |
| Car | Android for Cars App Library (navigation templates) |
| Tests | JUnit with simulated drives, [Paparazzi](https://github.com/cashapp/paparazzi) screenshots, GitHub Actions |

## Data sources

| Data | Source | Licence |
|---|---|---|
| Map, lanes, places, speed cameras | [OpenStreetMap](https://www.openstreetmap.org) (via [Overpass](https://overpass-api.de)) | ODbL |
| Vector tiles | [OpenFreeMap](https://openfreemap.org) (OpenMapTiles schema) | free, no key |
| Search | [Photon](https://photon.komoot.io) (OSM geocoder), offline index from downloaded tiles | Apache-2.0 |
| Live traffic (NL) | [NDW open data](https://opendata.ndw.nu) (DATEX II) | open data, no key |
| Border and police checks (DE) | [Autobahn GmbH](https://verkehr.autobahn.de/o/autobahn) traffic API | public, no key |
| Fuel prices (France) | [prix-carburants](https://www.prix-carburants.gouv.fr) | Licence Ouverte |

Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), available under
the [Open Database License (ODbL)](https://opendatacommons.org/licenses/odbl/). Tiles by
OpenFreeMap, routing by Valhalla, traffic from NDW.

## More

- [How it works](docs/android.md): every feature, where it lives in the code and how it is tested
- [Offline maps and search](docs/offline.md)
- [Android Auto](docs/android-auto/README.md)
- [Running your own routing server](routing/README.md)
- [Landing page](site/README.md)

## Licence

There is no licence file yet, so the code is not (yet) released under an open-source licence. The
open components and data Drivr uses keep their own licences, listed above. Fonts on the landing page
are Overpass and Overpass Mono (SIL Open Font License).
