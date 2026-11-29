# Car location map, journey history and timelapse — design

Date: 2026-11-27
Status: draft for review. Mockup: `mockups/location-journey.html`
Screenshots: `mockups/shots/location-journey.png`

## 1. Problem and intent

Tapping the GPS card today asks "Navigate to Car?" and hands the coordinates to Android's `geo:`
chooser, which in practice means Google Maps. In an app whose whole point is running without Google
services, that is the one place the user is pushed into them. At the same time the app throws away
every position it ever fetched: `BydRepository` keeps only the latest status in memory, so there is no
answer to "where did the car go last Tuesday".

This design does three things:

1. Makes an **OpenStreetMap view the default** destination of a GPS tap, keeping **Google Maps one tap
   away** instead of removing it.
2. **Stores a breadcrumb on every sync**, locally, per vehicle.
3. Rebuilds a **continuous trail** from those breadcrumbs — using the car's reported heading plus a
   road route between two fixes — and plays it back, optionally exported as a **timelapse video**.

## 2. What the code does today

| Fact | Where |
|---|---|
| `geo:` intent + `google.com/maps` fallback + chooser | `ui/VehicleLocationHelper.java:341-375` |
| Modal "Navigate to Car?" dialog | `VehicleLocationHelper.showNavigatePromptDialog` |
| Location card, street name resolution | `MainActivity.updateLocationCard` / `onLocationCardClicked` (`MainActivity.java:2812-2853`) |
| Every status update funnels through one method | `data/BydRepository.java:115 setCachedStatus` (sync, watch push, widget refresh, consumer refresh, demo) |
| …but not quite: a non-active car bypasses it | `processWatchJson` ACTION_STATUS (`BydRepository.java:432`) and `autoRefresh` (`:791`) write `statusByVin` directly, on purpose |
| Widget locations are replayed without a VIN | `VehicleWidgetProvider.persistStatus` strips `vin` before storing |
| GPS comes from `getGpsInfo` / `getGpsInfoResult` | `overdrive/.../BydCloudClient.java:1656-1840` |
| Payload is reduced to `[lat, lng, tsSec]` | `extractGpsCoordinates`, same file |
| Sync cadence: 1–1440 min, default 30 | `ConfigStore` (`DEFAULT_WIDGET_SYNC_MINUTES`) |
| Background sync only runs when a widget exists | `ui/WidgetSyncJobService.hasAnyActiveWidgets` |
| No mapping dependency; Java; `minSdk 26`; no Play Services | `app/build.gradle` |

Consequences that shape the design:

- The cleanest recording hook is almost there: `setCachedStatus` covers syncs, watch pushes, widget
  refresh and the Maps consumer, but the "another car" branches write `statusByVin` directly. Recording
  therefore belongs in a small `StatusSink` that all three paths already call conceptually, not in
  `setCachedStatus` alone.
- Background sync currently dies when the last widget is removed, so history would silently stop. The
  scheduler has to consider the history setting as a second reason to run.
- BYD gives a **point sample**, not a track. With a 30-minute cadence a drive is 2–4 dots. A viewable
  trail therefore needs route inference; there is no way around it.
- The heading the official app draws is not parsed today. The field exists in some payload; the
  discovery of its key is a small, explicit phase-0 task (see §12).

## 3. Goals, non-goals, anti-goals

**Goals**

- GPS tap → in-app map, no modal, Google Maps still reachable in one tap.
- Breadcrumb written on every location-bearing status update, deduped, per VIN.
- Journeys list that is honest about what was recorded and what was inferred.
- Playback with time, speed and heading; export as a shareable video.
- Fully usable offline (map cache + graceful "cannot infer" trail).

**Non-goals**

- Turn-by-turn navigation (still hands off to Maps / Waze).
- Live tracking of the car between syncs (that would need BYD to push positions).
- Cloud sync or account-level sharing of history.
- Changing the widget's location display beyond a shared formatter.

**Anti-goals**

- A trail that invents roads when it does not know them: inferred stretches must always look inferred.
- Any background loop that increases BYD cloud calls beyond the user's configured cadence.
- Sending the whole drive to a third party. At most, two endpoints per gap, and only if the user leaves
  that switch on.

## 4. Decisions

| # | Decision | Why |
|---|---|---|
| D1 | **In-app map screen** (osmdroid, Apache-2.0, no key) as the default GPS destination; sheet carries **Navigate**, **Google Maps**, **Journey history** | `geo:` cannot express "OSM"; an embedded map is required for playback anyway. osmdroid gives tile cache, gestures and polylines without Play Services |
| D2 | Breadcrumbs and trips in **SQLite** (`LocationStore`, `SQLiteOpenHelper`) | Query by day/VIN, cheap pruning, no JSON blobs in SharedPreferences |
| D3 | Record in a `StatusSink` called from `setCachedStatus` **and** the two `statusByVin` branches; never from the network layer | Covers the active car, a car bound to a widget, and the Maps consumer without touching the cloud client. A replayed widget status with no VIN is skipped (it is older than the ping that created it) |
| D4 | Trail = real fixes joined by an **inferred road route**; solid vs dashed | Matches what the user asked for: one continuous trail, honest about gaps |
| D5 | Route inference is **lazy**, done when a journey is opened, never during sync | Protects the public routing service and the phone's battery; a trip viewed twice is fetched once (cached) |
| D6 | `RouteResolver` interface with three implementations: `OsrmRouteResolver` (default), `CacheOnlyResolver`, `SmoothResolver` (offline fallback) | Swappable if the public endpoint becomes unusable; still works with the network off |
| D7 | Video export rendered **offscreen** (MediaCodec + MediaMuxer, H.264, 1080×1920) | No screen-recording permission, deterministic frames |
| D8 | Per-VIN storage, 12-month default retention, explicit delete | Multi-car support already exists; unbounded location logs are a liability |

## 5. Data model

```sql
CREATE TABLE loc_ping (
  id        INTEGER PRIMARY KEY,
  vin       TEXT    NOT NULL,
  first_ts  INTEGER NOT NULL,           -- fix time of the first sample in this cluster
  last_ts   INTEGER NOT NULL,           -- fix time of the newest sample
  lat       REAL    NOT NULL,
  lng       REAL    NOT NULL,
  heading   REAL,                       -- degrees 0-360, NULL until the field is discovered
  soc       INTEGER,
  charging  INTEGER,                    -- from VehicleStatus.chargingState
  speed     INTEGER,                    -- km/h at the moment of the fix (status payload)
  odo_m     INTEGER,                    -- totalMileage in metres, when reported
  samples   INTEGER NOT NULL DEFAULT 1,
  ts_source TEXT    NOT NULL,           -- car | device (see §6)
  recorded  INTEGER NOT NULL            -- epoch seconds when we stored it
);
CREATE UNIQUE INDEX idx_ping_uniq ON loc_ping(vin, first_ts);
CREATE INDEX idx_ping_time ON loc_ping(vin, last_ts DESC);

CREATE TABLE loc_segment (
  from_ping INTEGER NOT NULL REFERENCES loc_ping(id) ON DELETE CASCADE,
  to_ping   INTEGER NOT NULL REFERENCES loc_ping(id) ON DELETE CASCADE,
  kind      TEXT    NOT NULL,           -- road | inferred | straight | parked
  distance_m INTEGER NOT NULL,
  duration_s INTEGER NOT NULL,
  geometry  TEXT,                       -- encoded polyline, NULL for parked/straight
  provider  TEXT,                       -- osrm | cached | smooth | none
  PRIMARY KEY (from_ping, to_ping)
);

CREATE TABLE loc_trip (
  id        INTEGER PRIMARY KEY,
  vin       TEXT    NOT NULL,
  start_ts  INTEGER NOT NULL,
  end_ts    INTEGER NOT NULL,
  distance_m INTEGER NOT NULL,
  inferred_s INTEGER NOT NULL,          -- seconds inside inferred segments
  start_ping INTEGER NOT NULL,
  end_ping   INTEGER NOT NULL,
  label     TEXT,                       -- "Jl. A → Jl. B", cached reverse geocode
  built_at  INTEGER NOT NULL
);
```

`loc_ping` is the only table written during normal operation. `loc_segment` and `loc_trip` are derived
and may be deleted and rebuilt (e.g. after the routing provider changes).

Storage estimate: one ping ≈ 70 B, 48 pings/day at the default cadence ≈ 1.2 MB/year per car — and fewer,
because repeated parked fixes collapse into one row. Segment geometry is 1–6 KB each. Retention and
`DELETE` keep the file bounded.

## 6. Recording rules

The cloud client synthesizes a timestamp (`System.currentTimeMillis()/1000`) when the payload has none,
and BYD re-serves a cached fix on every poll. Dedupe therefore **cannot** rely on timestamp equality.

On `StatusSink.record(status)`:

1. Skip when `status.hasLocation()` is false, the fix is `0,0`, the coordinates are outside ±90/±180, or
   the status has no VIN.
2. Compare with the newest ping for that VIN:
   - **within 40 m and less than 15 min later** → merge (update `last_ts`, `lat`, `lng`, `heading`,
     `soc`, `samples++`); this swallows jitter and a slow crawl at a light.
   - **within 40 m and 15 min or more later** → still parked: update `last_ts` and `samples` only.
   - **otherwise** → insert.
3. `ts_source` is `car` when the payload carried `gpsTimeStamp`, `device` when it was synthesized. A
   device timestamp more than 10 min ahead of the clock is clamped.
4. Prune pings older than the retention window (and their segments) at most once a day, on insert.

Recording is one `INSERT`/`UPDATE` on the repository's executor — no transaction spanning the sync path,
no network.

**Scheduler:** `WidgetSyncJobService.scheduleInternal` currently returns early when
`hasAnyActiveWidgets()` is false. It becomes `hasAnyActiveWidgets() || LocationHistory.isEnabled(context)`.
The cadence does not change: **one job, one cloud call**. A finer trail means lowering the existing sync
interval (best effort — below 15 min the alarm chain is subject to Doze, roughly one wake per 9 min), not
a second loop.

**Demo flavor:** a synthetic drive (existing demo coordinates, ~8 points over 40 minutes) is seeded so the
demo build renders journeys without any cloud call.

## 7. From two fixes to a drive

Fix pair `A(t0)` → `B(t1)`, distance `d` (haversine), gap `Δt = t1 - t0`:

| Condition | Result |
|---|---|
| `d < 150 m` and `Δt > 10 min` | **parked** — no route, no distance, a stop marker |
| `Δt ≤ 90 min` and `0.3 km ≤ d ≤ 40 km` | **road** route A→B, solid line |
| `Δt > 90 min` or `d > 40 km` | **inferred** route, dashed, counted in `inferred_s` |
| implied speed `d/Δt > 180 km/h` | **straight** dashed, flagged as a bad fix |
| no network / resolver disabled / route fails | **smooth** eased curve, dashed |

Heading, when known, is passed to the router as an endpoint bearing (`bearings=θ,45;θ,45` in OSRM).
It matters at junctions and one-way streets: the same two points can produce different routes depending
on which way the car entered and left.

**Trip boundaries:** a new trip starts when consecutive pings are more than **30 min** apart
(`next.first_ts - prev.last_ts`), or after a parked cluster longer than **10 min**. Trips shorter than
300 m are dropped (a shuffle in a parking lot is not a journey).

Distance comes from the route when there is one, else from the polyline length. Duration is
`end_ts - start_ts`, so a trip that starts and ends with a parked gap does not inflate its average speed.

Two more signals come free with the status payload and make the inference better: `totalMileage` (the
odometer) and `speed`. When both endpoints carry an odometer, its delta is the truest distance the car
travelled — use it to validate the route (a route more than 1.5× the odometer delta is suspicious and
gets `inferred`), and to detect a drive that GPS jitter hid. `speed > 0` at either endpoint proves the car
was moving, so a small displacement with `speed = 0` at both ends is parking, not a slow crawl.

**Trip labels.** Rows read "`<street at A>` → `<street at B>`", resolved with the existing
`VehicleLocationHelper` and cached in `loc_trip.label`. When a street cannot be resolved the row falls
back to "08:12 → 09:04". Detected clusters ("Home", "Office") are explicitly **not** in v1: that needs a
place model, and the honest street name is enough.

## 8. Routing provider

```java
interface RouteResolver {
    RouteResult resolve(double latA, double lngA, @Nullable Double headingA,
                        double latB, double lngB, @Nullable Double headingB);
}
```

`RouteResult` = `{ kind, distanceM, durationS, polyline, provider }`.

- **Default:** OSRM HTTP API. `https://router.project-osrm.org/route/v1/driving/{lng},{lat};{lng},{lat}
  ?overview=full&geometries=polyline&bearings=...`. No key. Public demo endpoint: fair use, ~1 req/s,
  no SLA — acceptable because results are cached forever per ping pair and the demo build never calls it.
- **Timeout** 6 s, one retry with backoff, then fall back to `SmoothResolver`.
- **Gating:** the "Infer roads between syncs" setting (default on). Off = smooth curves only, fully
  offline.
- **Cache:** `loc_segment` keyed by the two ping ids, so reopening a journey costs nothing.
- **Provider swap:** if the public endpoint becomes unavailable, a single class replaces the default
  (self-hosted OSRM, Valhalla, GraphHopper, or a key-based service).
- **What the list shows before a route exists.** Journeys renders immediately from cached data. A trip
  with missing segments shows its straight-line distance in a quiet "route not fetched" state and is
  queued for resolution **for the visible range only** (Week by default), serially, at most one request
  per second, cancelled when the screen closes. Rows update in place as results land. Nothing blocks,
  there is no progress dialog, and a week of 30-minute breadcrumbs is 20–40 requests at most.
  `loc_trip.distance_m` and `inferred_s` are stored once a trip resolves; before that they are computed
  from haversine and must be labelled approximate.

## 9. UI surfaces

Mockup: `mockups/location-journey.html`.

1. **Controls card** — same footprint; thumbnail, street name, "Tap to open map"; a weekly journeys
   summary card below (optional, can ship later).
2. **Map screen** (`LocationMapActivity`) — OSM tiles, car pin with heading cone, address sheet with
   last sync, heading, battery; **Navigate** (existing chooser), **Google Maps**, **Journey history**.
   Menu: open in other apps. Launched from the card **and** from the widget (see 7).
3. **Journeys** (`JourneyListActivity`) — filters Today / Week / Month / All, weekly totals, one row per
   drive with a mini profile of the trail, parked blocks shown as a separate, zero-distance row,
   "inferred 22 min" chip where the app had to guess (appears once the trip is resolved, §8).
4. **Playback** — one trip per player. Trail drawn solid/dashed, marker interpolated by timestamp,
   scrubber, 1× / 8× / 30×, running clock, distance, speed, stop count, legend. **Week-level playback is
   deferred**: it needs a range timeline where parked gaps compress, and the single-trip player proves
   the idea first.
5. **Export sheet** — trip, video length, style (trail alone / with HUD), quality, preview, save/share.
6. **Settings → Location & history** — save history, retention, map style, infer roads, tile-cache size
   with a clear button, delete all.
7. **Widget tap** — `LocationWidgetProvider` currently launches `NavigationPromptActivity`, which shows
   the same "Navigate to Car?" dialog. That activity is repointed at `LocationMapActivity` (same extras),
   so the modal disappears on both paths and `LocationFeatureTest` is updated. Because a map reveals the
   position, the activity honours `BiometricLockHelper` when the app lock is enabled — the widget path is
   not a way around it.

Tap targets and strings follow the existing Material 3 card language; all new strings go to
`values/strings.xml` and `values-in/strings.xml` (the app ships English and Indonesian).

## 10. Edge cases

- **Duplicated fixes** (BYD re-serving a cached position, or a synthesized timestamp): merged by radius,
  never by timestamp equality (§6).
- **Clock skew**: a device timestamp more than 10 min in the future is clamped; `ts_source` records which
  kind of time a ping carries.
- **Device timezone changes**: days are grouped in the device's current zone; trips are stored in epoch
  seconds, so grouping is a view concern.
- **Two vehicles**: everything is per VIN; playback never mixes cars.
- **Long parking**: one overnight block, not 200 zero-distance trips.
- **Route returns a huge detour** (> 3× the straight-line distance): mark `inferred`.
- **No network**: map shows cached tiles, trail falls back to smooth curves, list still works.
- **Retention pruning** runs at most once per day, on insert.
- **DB growth / corruption**: `LocationStore` opens read-only-degraded on `SQLiteException` and offers
  "reset history" rather than crashing the app.
- **Migration**: `onUpgrade` adds tables; old installs start empty (no backfill).

## 11. Privacy and policy

- Everything stays in the app's private storage; no analytics, no upload.
- The routing service receives **two coordinates per gap**, never the whole drive, and only when the
  switch is on.
- Map tiles come from OpenStreetMap; tile requests reveal an area, not a precise history. Aggressive
  disk caching reduces requests; the tile source is a setting.
- Delete-all is one tap, with counts shown.
- The video is rendered locally.

**Open policy risk:** `tile.openstreetmap.org` asks apps not to use the community tile servers. Options:
(a) ship OSM community tiles with heavy caching (common for small apps, still against policy),
(b) MapLibre + OpenFreeMap vector tiles (no key, no quota, +~8 MB APK), (c) a keyed provider (MapTiler /
Stadia) which needs no user key but ties the project to one vendor. My default is (a) for size, with (b)
as the drop-in upgrade if the app grows.

To keep that upgrade cheap, the map screen talks to a five-method `MapSurface` interface
(`init(style)`, `setRoute(points, inferredFrom)`, `setCar(lat, lng, headingDeg)`, `fit(points)`,
`snapshot(callback)`) and nothing else in the feature may import the engine. `LocationMapActivity` is the
only engine-bound file; if the tiles are swapped for MapLibre later, that is one class and one dependency,
not a second implementation of the feature.

## 12. Heading — confirmed on a real car (2026-11-27)

`extractGpsCoordinates` keeps only lat/lng/ts. A probe build logged the decoded `getGpsInfo` payload from
a BYD Atto 1 (`LGXCE4CC2S2223128`, 19:30 WIB):

```json
{"res":2,"data":{"gpsTimeStamp":1795782647,"latitude":-5.420587,
                 "longitude":105.269643,"direction":195.89999389648438}}
```

What that settles:

- **Heading key is `data.direction`** — degrees clockwise from north, float, 0–360. `195.9°` is SSW, which
  matches a car parked facing south-west. Nothing else in the payload is a bearing.
- **`gpsTimeStamp` is real** (`1795782647` = 19:30:47 WIB), so `ts_source = car` holds and the merge rules
  can trust the gap. The synthesized-timestamp fallback stays as a guard, not the default.
- The payload is **flat under `data`** and carries no accuracy, speed or altitude. So the 40 m merge radius
  is the only quality signal available, and speed/odometer have to come from the status endpoint.

Work this unlocks, none of it speculative any more:

- replace `double[]` with a `GpsFix { lat, lng, tsSec, headingDeg }` in `BydCloudClient` and `BydGateway`,
- add `heading REAL` to `loc_ping` (already in the schema) and pass it through the probe,
- pass `direction` to the router as an endpoint bearing (OSRM `bearings=θ,45;θ,45`),
- draw the pin's heading cone on the map — the same number the official app draws.

## 13. Testing

- Pure-Java unit tests (Robolectric where Android APIs are involved), in the existing style:
  - merge rules: jitter, parked cluster, fast repeat, `0,0`, future timestamp, missing VIN;
  - trip segmentation table from §7, including the parked and bad-fix rows;
  - interpolation: position and speed at arbitrary times, monotonic clock;
  - sorting, pruning and retention boundaries;
  - `RouteResult` fallbacks: timeout → smooth, huge detour → inferred, resolver disabled;
  - list resolution: unresolved trips show haversine, then update in place;
  - heading parsing and normalisation.
- `LocationStore` tests against an in-memory SQLite DB, including `onUpgrade` from an empty database.
- No new instrumented tests required; the map screen is verified manually against the mockup.

## 14. Delivery phases

| Phase | Scope | Exit criteria |
|---|---|---|
| 0 | ✅ Probe build shipped; payload captured | `direction` = `data.direction`, timestamps are real |
| 1 | `LocationStore`, `StatusSink` at all three branches, scheduler change, pruning | Breadcrumbs survive restarts; a parked night is one row, not 20 |
| 2 | Map screen + sheet, Google Maps button, widget path, tiles + cache | GPS tap opens the map from card and widget; navigation unchanged |
| 3 | Trips, segments, `RouteResolver` + cache, journeys list, labels | A real day renders as drives with inferred stretches marked |
| 4 | Playback (single trip) | Trail animates with a correct clock |
| 5 | MP4 export | A 20–30 s file plays and shares |

Phases 2–4 are usable on their own; 5 is the only piece that can be deferred without leaving a hole.
Week-level playback is deliberately outside all five and can be added once single-trip playback is real.

## 15. Calls made after the builder check

Recorded so they can be argued with, not re-derived. All of these were mine, not yours.

| # | Question | Call |
|---|---|---|
| 1 | "Record while driving" vs one-cadence anti-goal | Dropped the 2-minute row. No foreground service, no extra cloud calls. Detail follows the existing sync interval, and the copy says so. |
| 2 | What the list shows before routes resolve | Render cached data instantly; unresolved rows show haversine, marked approximate; resolve only the visible range, serially, cancelled with the screen. |
| 3 | Other-car history | `StatusSink` called from all three paths; a replayed widget status without a VIN is skipped rather than guessed. |
| 4 | Are GPS timestamps real? | Cannot be known offline, so dedupe stopped depending on it: radius merge plus `ts_source`. |
| 5 | Trip titles | Street → street from the existing resolver, cached; time range as fallback. No place clustering in v1. |
| 6 | Week playback | Deferred. Player handles one trip; the button says "Play latest drive". |
| 7 | "Offline areas" | Just the tile cache: size readout and clear. No downloader in v1. |
| 8 | Widget tap modal | Repointed at the map screen, honouring the biometric lock. One tap behaviour everywhere. |
| 9 | Energy and charging copy | Kept: `VehicleStatus.chargingState` exists, so a charging stop is a fact at a trip boundary, and kWh comes from SOC deltas when both ends have one. |
| 10 | `loc_ping.source` | Dropped in favour of `ts_source`. Caller identity would cost a signature change for no behaviour. |

## 16. Open questions

1. **Routing dependency** — is it acceptable that, with the default setting, two coordinates per gap go
   to a public OSRM endpoint? (Default yes; the switch and the offline fallback exist either way.)
2. **Export** — ship the MP4 in the first release, or land playback first and add video after?
3. **Tiles** — community OSM tiles (small APK, policy risk) or MapLibre + OpenFreeMap (bigger APK, no
   policy risk)?
