# Drivr landing page

Static page, no build step: `index.html`, `styles.css`, `main.js` and `assets/`.

- Preview locally: `python3 -m http.server -d site 8000`, then open http://localhost:8000.
- Hosting: `.github/workflows/pages.yml` publishes this folder to GitHub Pages on every push to
  `main` that touches `site/`. Turn it on once in the repo under Settings › Pages › Source:
  GitHub Actions.
- Language: English by default, Dutch when the browser is Dutch or the NL toggle is picked. Dutch
  strings live in `main.js` (`NL`); the English ones are the HTML itself.
- Media: every clip is the drive from the Jaarbeurs, Utrecht to the Rijksmuseum, Amsterdam on a real
  Valhalla route (OSM), rendered frame by frame with MapLibre GL in Drivr's own style
  (`style/drivr-style.json`, the night clip with `drivr-style-night.json`) and the app's own layers and
  driving overlay ported from the Compose code: route line and chevrons, turn arrow, chevron puck, lane
  banner and lane advice, traffic card and jam countdown, speed and arrival cards, driving zoom. The
  drive and the jam are simulated. Clips with a banner come in English and Dutch (`*.en.mp4`,
  `*.nl.mp4`, picked by the page language); the hero and the junction background have no overlay. `drivr-film.mp4` strings the clips
  together with the AR snapshots, with English and Dutch captions. App screens in `assets/screens` are
  the Paparazzi snapshots from `android/app/src/test/snapshots`, as WebP, except `lang-*.webp`, which
  come from the same renderer in portrait.
- Scroll scenes: `scenes.js` draws three pinned, scroll-driven scenes on a canvas as a pitched map in the
  app's day style: zoom by speed (a port of `DrivingZoom.targetZoom`), a jam on the route with the
  traffic card, and a tunnel where GPS drops out. They are illustrations, not app screenshots.
- Fonts: Overpass and Overpass Mono (SIL Open Font License), self-hosted.
- Download button: `https://github.com/Sarcque/drivr/releases/download/latest/drivr.apk`.
- Live location: `live/index.html` is the page people open from a link shared in the app
  (Menu › Share live location). It reads the encrypted updates from the ntfy relay named in the
  link (ntfy.sh by default) and decrypts them in the browser with the key in the `#fragment`;
  nothing about the trip reaches GitHub Pages. MapLibre GL JS from unpkg, OpenFreeMap tiles.
