# Offline maps, search and routing

Status (December 2026): **map and search work offline; routing still needs a connection.**

## What works now

**Settings › Offline maps** lists the Netherlands, its twelve provinces, Belgium and Luxembourg,
each with its size before you download it.

| Area | Download (estimate) |
|---|---|
| Netherlands (whole country, sea and neighbours left out) | ~ 820 MB |
| A province | ~ 55–180 MB |
| Belgium | ~ 1 GB |
| Luxembourg | ~ 80 MB |

The estimates come from the number of tiles × the average OpenFreeMap tile size over Dutch land
(120 random tiles per zoom level, measured November 2026), plus about a fifth for the search
index. The real size shows once an area is on the phone.

- **Map tiles.** MapLibre's own offline database downloads every tile (it is told what to fetch
  through OpenFreeMap's Positron style URL: the downloader only reads http(s) styles, and Positron
  has the same tile source, font host and fonts as Drivr's styles) (zoom 0–14, the deepest
  OpenFreeMap has; the map draws 15+ from 14), the fonts and the style for the area. The map uses
  the same database online and offline, so a downloaded area looks exactly the same without a
  connection, day and night style alike (same tiles, same fonts). Overlapping areas (the
  Netherlands and Utrecht) share their tiles instead of storing them twice.
- **Wi-Fi only** (on by default): on mobile data a download waits and carries on by itself on
  Wi-Fi. Pause and resume by hand too. A download that makes no progress for a minute stops and
  says why ("no connection to the map server", "the map server is not answering"…) with Retry. A download that was running when the app closed carries
  on when it opens again.
- **Update** downloads a fresh copy next to the old one; the old copy stays usable until the new
  one is complete and indexed, then it is deleted. **Delete** (two taps) frees the space.
- **Search without internet.** When an area finishes, the phone builds a search index from the
  tiles it just downloaded (`offline/OfflineSearch.kt`): towns and villages, every named street,
  every house number, and named places (shops, fuel, restaurants, airports). Nothing extra is
  downloaded. Typing "Laanstraat 20 baarn" finds the house itself, at its own position.
  - The tiles don't say which street a house number belongs to, so each number takes the nearest
    named street in its tile within 70 m. That is right for almost every house; a corner house can
    end up on the side street. Each entry gets the nearest town or village as its place name.
  - Houses are stored packed per street (~8 bytes per house), so the ~9 million house numbers of
    the Netherlands fit in roughly 150 MB.
  - Online, search still goes to Photon first. Without a connection, or when Photon fails or finds
    nothing, results come from the downloaded areas and the list says "Offline results". Picking
    a spot on the map ("what is here") also falls back to the nearest downloaded house.

Tested: the tile reader and search index run in unit tests on nine real OpenFreeMap tiles around
Baarn (`OfflineSearchTest`: 807 names and 14,961 house numbers in 0.6 s, town, street-while-typing,
house number, accents, reverse lookup). The MapLibre download itself, Wi-Fi switching and the
index build from MapLibre's database have **not** run on a phone yet (no emulator here): that is
the first thing to try with the test APK.

## Not offline (yet)

- **Routing.** Valhalla runs on a server. See the plan below.
- Live traffic (NDW), fuel prices, speed cameras along the route (Overpass), category search
  ("fuel near me") and border-check reports need a connection, as before.

## Plan: routes without internet

The engine Drivr already uses, Valhalla, also runs on the phone:
[valhalla-mobile](https://github.com/Rallista/valhalla-mobile) (MIT, Maven
`io.github.rallista:valhalla-mobile`, by the Ferrostar people) wraps it for Android and iOS and
answers the same `/route` requests offline. Ferrostar's custom route provider (which
`FailoverRouting` already is) can call it as one more "server", so lane guidance, voice and
rerouting work the same.

What it needs:

1. **Routing packs.** Valhalla reads its own routing tiles, not map tiles. They are built from the
   OSM extract by `valhalla_build_tiles` and packed with `valhalla_build_extract` into one `.tar`
   per area. The own routing server in `routing/` already builds exactly these tiles for
   NL+BE+LU+DE (`build_tar=True`); a small script would cut per-country packs and serve them
   through the existing Caddy (with the token, plus a `packs.json` with sizes and dates).
   Size: to be measured on the server; expect several hundred MB for the Netherlands.
2. **App.** Download the pack next to the map area (same screen, same Wi-Fi rule, same
   update/delete), and add `OfflineRouting` as the last entry in `FailoverRouting`: used when no
   server answers, or first when the phone is offline.
3. **APK size.** The Valhalla library adds ~30 MB per CPU type; shipping arm64 only (all current
   phones) keeps that to one copy.

Not in this step because it needs the server to publish packs first (and a decision on where
they are hosted); everything in the app is ready for it to slot in.
