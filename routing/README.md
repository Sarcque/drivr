# Drivr routing server

Drivr routes with [Valhalla](https://github.com/valhalla/valhalla) on OpenStreetMap data. The app
tries its routing servers in order, overtakes a slow one after 2.5 s and skips a dead one for a
minute (`android/.../routing/FailoverRouting.kt`). The free FOSSGIS demo server
(`valhalla1.openstreetmap.de`) is always the last resort, but it has no guarantees and is shared
with everyone, so it should not be the first choice.

There are two good first choices.

## A. Your own server (this folder)

Valhalla for the Netherlands, Belgium, Luxembourg and Germany, with HTTPS and a secret token.

What you need:

- A Linux server with Docker, **16 GB RAM** and **~60 GB disk** for the tile build (serving needs
  far less). For example a Hetzner cloud server with 8 vCPU / 16 GB in Nuremberg or Falkenstein:
  roughly €17-30 a month depending on the type that is available.
- A domain name pointing at it (e.g. `route.yourdomain.nl`), for the HTTPS certificate.

Steps:

```bash
sudo apt install -y docker.io docker-compose-v2 osmium-tool jq
git clone https://github.com/sarcque/drivr && cd drivr/routing
cp .env.example .env && nano .env      # domain + a random token (openssl rand -hex 16)
./update-osm.sh                        # ~5 GB download, merges NL+BE+LU+DE
docker compose up -d                   # first start builds the graph: ~30-60 min
docker compose logs -f valhalla        # wait for "INFO: Found config file. Starting valhalla service!"
./set-limits.sh && docker compose restart valhalla   # 3 alternatives, 50 exclude_locations
curl "https://route.yourdomain.nl/<token>/status"
```

Weekly fresh map data (cron):

```
0 3 * * 1  cd /path/to/drivr/routing && ./update-osm.sh && docker compose restart valhalla
```

Only Germany and the Benelux are routable on this server. Longer trips (France, Austria…) fall
through to the next server in the list automatically. For more countries, add them to
`REGIONS` (Geofabrik names, e.g. `REGIONS="netherlands belgium luxembourg germany france"`) and
use a server with more memory (all of Europe needs ~64 GB).

No live traffic in the graph: Valhalla's times are free-flow plus OSM speed defaults. Drivr adds
NDW jams itself when ranking routes and asks for routes around them (`exclude_locations`).

## B. Stadia Maps (hosted Valhalla)

Same engine, same answers, no server to run. Create an API key at stadiamaps.com. A route costs
20 credits: the free plan (200,000 credits, ~10,000 routes a month) is **not for commercial use**;
Starter is $20 a month for ~50,000 routes. Restrict the key to the app in their dashboard.

URL: `https://api.stadiamaps.com/route/v1?api_key=YOUR_KEY`

## Pointing the app at it

In `android/local.properties` (not in git), servers in order of preference, comma separated:

```
drivr.routingUrls=https://route.yourdomain.nl/<token>/route,https://api.stadiamaps.com/route/v1?api_key=YOUR_KEY
```

For the GitHub Actions build, put the same value in a repository secret named
`DRIVR_ROUTING_URLS`. With nothing set, the app uses the FOSSGIS server only, as before.

The token or key ends up inside the APK, and this repository and its "latest" APK release are
public, so anyone could dig it out. For a test phase that is acceptable (rotate the token in `.env`
or the Stadia key if it gets abused); for a real release, put a small proxy with per-device limits
in front instead.
