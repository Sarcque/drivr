# Landing page media

How the clips, film and language tiles in `site/assets` are made. Everything is the drive from the
Jaarbeurs, Utrecht to the Rijksmuseum, Amsterdam: a real Valhalla route (`route-utrecht-amsterdam.*.json`,
OSRM format with banner instructions and lanes, as Ferrostar asks for it; `en` and `nl` banners).

- `render.html` + `render.js`: Drivr's map style (`style/drivr-style.json`, night: `drivr-style-night.json`)
  in MapLibre GL with the app's own layers and driving overlay, ported from the Compose code:
  `RouteLine.kt` (casing, fill, chevrons, overview dots), `ManeuverArrow.kt` (turn arrow, draw-in, light
  sweep), `ChevronPuck.kt`, `TrafficUi.kt` (jam line, ahead card, jam countdown), `InstructionBanner.kt`,
  `LaneGuidance.kt` + `LaneArrow.kt` (lane strip and advice), `TripCards.kt`, `MapButtons.kt`
  (landscape side panel, button column), `DrivingZoom.kt` (zoom with speed and before turns) and the
  camera padding from `NavigationScene.kt`. Banner icons are drawn in the lane-arrow style, not
  Ferrostar's own icon set.
- `drive.js`: one shot. Simulates the car along the route (speed per step from Valhalla's times, slowing
  for turns and the jam), calls `frame()` for every video frame, waits until the map is idle and pipes
  screenshots to ffmpeg. `k` is how many seconds of driving one video second covers.
- `shots.json`: the shots used on the page. `film.py` strings the film together (with `arslide.py` for
  the AR snapshots and an end card `film/end.mp4`) and writes the captions. `langtiles.js` renders the
  portrait banners in NL, DE, FR and ES for the language tile.

Run:

```sh
./prepare.sh
python3 -m http.server 8765 &        # from this folder
node -e 'for (const s of require("./shots.json")) require("child_process").execFileSync("node", ["drive.js", JSON.stringify(s)], {stdio: "inherit"})'
```

The clips were then re-encoded for the page with `ffmpeg -c:v libx264 -preset slow -crf 29` (film: 30).
Needs Chromium (Playwright) with WebGL; software rendering (SwiftShader) is fine, about 0.5-0.8 s a frame.
