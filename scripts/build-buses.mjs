// Turns the community BMTC GTFS feed into one small file the app can search offline.
// Usage: npm run update-buses            (downloads the latest feed, ~90 MB)
//        npm run update-buses -- feed.zip (uses a file you already have)
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { unzipSync } from 'fflate';

const FEED = 'https://raw.githubusercontent.com/Vonter/bmtc-gtfs/main/gtfs/bmtc.zip';
const WANTED = ['stops.txt', 'routes.txt', 'trips.txt', 'stop_times.txt', 'feed_info.txt'];

const local = process.argv[2];
console.log(local ? `Reading ${local}` : `Downloading ${FEED}`);
const zip = local ? readFileSync(local) : await download(FEED);
const files = unzipSync(new Uint8Array(zip), { filter: (f) => WANTED.includes(f.name) });

async function download(url) {
  const res = await fetch(url);
  if (!res.ok) throw new Error(`Download failed: HTTP ${res.status}`);
  return res.arrayBuffer();
}

function splitLine(line) {
  if (!line.includes('"')) return line.split(',');
  const out = [''];
  let quoted = false;
  for (let i = 0; i < line.length; i++) {
    const c = line[i];
    if (c === '"' && quoted && line[i + 1] === '"') { out[out.length - 1] += '"'; i++; }
    else if (c === '"') quoted = !quoted;
    else if (c === ',' && !quoted) out.push('');
    else out[out.length - 1] += c;
  }
  return out;
}

/** Calls onRow(get) for each data row; get('column') returns that cell. */
function eachRow(name, onRow) {
  const text = Buffer.from(files[name]).toString('utf8');
  let pos = text.indexOf('\n');
  const head = splitLine(text.slice(0, pos).replace(/^﻿/, '').trim());
  while (pos < text.length - 1) {
    let end = text.indexOf('\n', pos + 1);
    if (end < 0) end = text.length;
    const line = text.slice(pos + 1, end).replace(/\r$/, '');
    pos = end;
    if (!line) continue;
    const cells = splitLine(line);
    onRow((col) => cells[head.indexOf(col)]);
  }
}

const stops = new Map();
eachRow('stops.txt', (g) => stops.set(g('stop_id'), [g('stop_name'), +g('stop_lat'), +g('stop_lon')]));

const routeNames = new Map();
eachRow('routes.txt', (g) => routeNames.set(g('route_id'), g('route_short_name')));

// Trips with the same route, direction and shape make the same stops: keep one sample, count the rest.
const shapes = new Map();
const sampleTrips = new Map();
eachRow('trips.txt', (g) => {
  const key = [g('route_id'), g('direction_id'), g('shape_id')].join('|');
  let s = shapes.get(key);
  if (!s) {
    s = { route: g('route_id'), dir: g('direction_id'), to: g('trip_headsign'), trips: 0, stops: [] };
    shapes.set(key, s);
    sampleTrips.set(g('trip_id'), s);
  }
  s.trips++;
});
eachRow('stop_times.txt', (g) => {
  sampleTrips.get(g('trip_id'))?.stops.push([+g('stop_sequence'), g('stop_id'), +g('shape_dist_traveled')]);
});

// For each route + direction keep the pattern run most often.
const best = new Map();
for (const s of shapes.values()) {
  if (s.stops.length < 2) continue;
  const key = s.route + '|' + s.dir;
  const cur = best.get(key);
  if (cur) cur.total += s.trips;
  if (!cur || s.trips > cur.s.trips) best.set(key, { s, total: (cur?.total ?? s.trips) });
}

function metres([, lat1, lng1], [, lat2, lng2]) {
  const y = (lat2 - lat1) * 111320;
  const x = (lng2 - lng1) * 111320 * Math.cos((lat1 * Math.PI) / 180);
  return Math.hypot(x, y);
}

let repaired = 0;
const stopIndex = new Map();
const outStops = [];
const outRoutes = [];
for (const { s, total } of best.values()) {
  s.stops.sort((a, b) => a[0] - b[0]);
  const ids = [];
  const gaps = [];
  let prev = 0;
  for (const [, id, dist] of s.stops) {
    let gap = Math.max(0, dist - prev); // metres by road from the previous stop
    if (ids.length) {
      // Some published distances are wildly wrong (16 km between stops 2 km apart). Replace those.
      const straight = metres(outStops[ids.at(-1)], stops.get(id));
      if (gap > straight * 3 + 1000 || gap < straight * 0.8) { gap = straight * 1.35; repaired++; }
    }
    if (!stopIndex.has(id)) {
      stopIndex.set(id, outStops.length);
      outStops.push(stops.get(id));
    }
    ids.push(stopIndex.get(id));
    gaps.push(Math.round(gap));
    prev = dist;
  }
  outRoutes.push([routeNames.get(s.route), s.to, total, ids, gaps]);
}

let version = '';
eachRow('feed_info.txt', (g) => (version = g('feed_version')));
mkdirSync('public', { recursive: true });
const json = JSON.stringify({ version, stops: outStops, routes: outRoutes });
writeFileSync('public/buses.json', json);
console.log(`public/buses.json: ${outRoutes.length} routes, ${outStops.length} stops, ${(json.length / 1e6).toFixed(1)} MB, ${repaired} bad distances repaired, feed ${version}`);
