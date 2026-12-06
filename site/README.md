# Drivr landing page

Static page, no build step: `index.html`, `styles.css`, `main.js` and `assets/`.

- Preview locally: `python3 -m http.server -d site 8000`, then open http://localhost:8000.
- Hosting: `.github/workflows/pages.yml` publishes this folder to GitHub Pages on every push to
  `main` that touches `site/`. Turn it on once in the repo under Settings › Pages › Source:
  GitHub Actions.
- Language: English by default, Dutch when the browser is Dutch or the NL toggle is picked. Dutch
  strings live in `main.js` (`NL`); the English ones are the HTML itself.
- Media: the video loops in `assets/media` are cut from the promo film (1280 px, H.264, no audio);
  `drivr-film.mp4` is the full film at 720p with English captions. App screens in
  `assets/screens` are the Paparazzi snapshots from `android/app/src/test/snapshots`, as WebP.
- Fonts: Overpass and Overpass Mono (SIL Open Font License), self-hosted.
- Download button: `https://github.com/Sarcque/drivr/releases/download/latest/drivr.apk`.
- Live location: `live/index.html` is the page people open from a link shared in the app
  (Menu › Share live location). It reads the encrypted updates from the ntfy relay named in the
  link (ntfy.sh by default) and decrypts them in the browser with the key in the `#fragment`;
  nothing about the trip reaches GitHub Pages. MapLibre GL JS from unpkg, OpenFreeMap tiles.
