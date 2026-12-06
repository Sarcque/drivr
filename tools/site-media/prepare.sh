#!/bin/sh
# Installs the renderer's dependencies and copies Drivr's map styles next to render.html.
set -e
cd "$(dirname "$0")"
npm install --no-save maplibre-gl@4 @fontsource/roboto playwright-core
cp node_modules/maplibre-gl/dist/maplibre-gl.js node_modules/maplibre-gl/dist/maplibre-gl.css .
mkdir -p fonts out film
cp node_modules/@fontsource/roboto/files/roboto-latin-400-normal.woff2 node_modules/@fontsource/roboto/files/roboto-latin-500-normal.woff2 \
   node_modules/@fontsource/roboto/files/roboto-latin-600-normal.woff2 node_modules/@fontsource/roboto/files/roboto-latin-700-normal.woff2 fonts/
cp ../../style/drivr-style.json ../../style/drivr-style-night.json .
