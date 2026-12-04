#!/usr/bin/env bash
# Valhalla's defaults allow only 2 alternatives; Drivr asks for 3 (like the FOSSGIS server allows).
# Also keeps the limits Drivr's jam avoidance relies on: up to 50 exclude_locations and
# exclude_polygons up to 10 km outline. Run once after the first start, then restart.
set -euo pipefail
cd "$(dirname "$0")"
cfg=data/valhalla.json
[ -f "$cfg" ] || { echo "No $cfg yet: start the container once first."; exit 1; }
jq '.service_limits.max_alternates = ([.service_limits.max_alternates, 3] | max)
  | .service_limits.max_exclude_locations = ([.service_limits.max_exclude_locations, 50] | max)
  | .service_limits.max_exclude_polygons_length = ([.service_limits.max_exclude_polygons_length, 10000] | max)
  | .service_limits.max_exclude_polygons_vertices = ([.service_limits.max_exclude_polygons_vertices, 100] | max)' \
  "$cfg" > "$cfg.tmp" && mv "$cfg.tmp" "$cfg"
echo "Limits set. Now: docker compose restart valhalla"
