#!/usr/bin/env bash
# Downloads fresh OSM extracts (Geofabrik, updated daily) and merges them into one file for
# Valhalla (it builds best from a single extract). Run weekly from cron, e.g.:
#   0 3 * * 1  cd /opt/drivr-routing && ./update-osm.sh && docker compose restart valhalla
# The old graph keeps serving while nothing changes; the restart rebuilds (~30-60 min for NL+BE+LU+DE).
set -euo pipefail
cd "$(dirname "$0")"
REGIONS="${REGIONS:-netherlands belgium luxembourg germany}"
mkdir -p data downloads
for r in $REGIONS; do
  curl -fsSL -z "downloads/$r.osm.pbf" -o "downloads/$r.osm.pbf" "https://download.geofabrik.de/europe/$r-latest.osm.pbf"
done
# osmium-tool: apt install osmium-tool
osmium merge downloads/*.osm.pbf -O -o data/drivr-region.osm.pbf.tmp
mv data/drivr-region.osm.pbf.tmp data/drivr-region.osm.pbf
echo "Merged $(du -h data/drivr-region.osm.pbf | cut -f1) for: $REGIONS"
