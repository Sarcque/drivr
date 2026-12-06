# Drivr on Android Auto

Drivr is an Android Auto navigation app built on the Car App Library (navigation templates).
The car screen and the phone drive the **same trip**: start a route on either one and both follow it.

## What the car screen shows

- **Drivr's own map** (same style, route line, turn arrow through the junction, traffic, speed
  cameras, day/night from the car's headlights) drawn on the car's surface.
- **Turn card**: maneuver icon, distance, road/sign text, **lane arrows** (the phone's lane
  drawing, lanes to use in white with a blue bar), and "then ..." when the next turn follows
  within 1 km. The same lanes go to the car's cluster / head-up display where it has one.
- **Arrival**: time, minutes and km left, with the delay of NDW jams ahead added; the time turns
  yellow (3+ min late) or red (10+ min).
- **Buttons**: Search / Nearby when not driving; Add stop / Stop while driving; pan, zoom in/out
  and re-centre on the map.
- **Search**: home, work and recent places, typed or spoken search (Photon), and nearby
  categories (fuel, charging, parking, rest stops, food, coffee, groceries). While driving these
  search along the route and add the pick as a stop; the trip then continues to the destination.
- "Navigate to ..." from Google Assistant (`geo:` / `google.navigation:` intents) starts a route
  or adds a stop.

Code: `android/app/src/main/java/app/drivr/car/`. Mapping of trip state to the car comes from
Ferrostar's `car-app` module; GPS, sensor fusion, routing and AR are unchanged.

## Testing without a car: Desktop Head Unit (DHU)

1. Install the debug APK on an Android phone (Drivr's debug builds accept any car host).
2. Install **Android Auto** on the phone if it's not built in (Android 10+ has it in Settings).
3. Enable Android Auto developer mode: Settings › Connected devices › Connection preferences ›
   Android Auto (or the Android Auto app) › scroll to **Version** and tap it 10 times.
   Then ⋮ › **Developer settings** › enable **Unknown sources**. Unknown sources is required:
   Android Auto only lists sideloaded apps with it on.
4. In the same menu choose ⋮ › **Start head unit server**.
5. On the computer, install the DHU: Android Studio › SDK Manager › SDK Tools ›
   **Android Auto Desktop Head Unit Emulator**.
6. Connect the phone by USB, then:
   ```
   adb forward tcp:5277 tcp:5277
   $ANDROID_SDK_ROOT/extras/google/auto/desktop-head-unit
   ```
7. Pick Drivr in the DHU's launcher. Allow location on the phone if asked.
   - Simulated drive: with no trip running,
     `adb shell dumpsys activity service app.drivr/.car.DrivrCarAppService AUTO_DRIVE`
     starts Drivr's demo route (the Car App Library's auto-drive hook).
   - Night: type `day` / `night` in the DHU console.
   - Larger screen: `desktop-head-unit --config config/default_1080p.ini` (configs ship with the DHU).

## In a real car

A sideloaded APK only shows in the car with **Unknown sources** on (step 3). For everyone else
Android Auto only shows apps installed from Google Play: navigation apps need the Play
Console's Android Auto review (driver distraction, template and quality rules), a release key,
and the `NAVIGATION` category, which Drivr already declares. Release (non-debug) builds only
accept Google's known Android Auto hosts.

## What is tested

- `CarScreenTest` (unit, Paparazzi's Android): the turn card, lanes, "then", distances and
  arrival estimate on a real Valhalla route Utrecht Centraal → Amsterdam, and the car list rows.
- The screenshot below is a **rendering**, not a DHU capture: the map is MapLibre GL with Drivr's
  style and the real route, the turn card and buttons are drawn to look like Android Auto's
  navigation template, filled with the exact text, icons and lane images that `CarGuidance`
  produced in `CarScreenTest`. The real look of the cards is decided by the car / Android Auto.
- Not yet run on a DHU or in a car.

![Android Auto screens](android-auto-screens.png)
