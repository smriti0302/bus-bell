export interface Point { lat: number; lng: number }
export interface Stop extends Point { name: string; metres: number } // metres by road from the first stop
export interface Route { number: string; towards: string; trips: number; stopIds: number[]; gaps: number[] }
export interface RouteMatch extends Route { near: boolean }

/**
 * Where to get down. path is lat, lng, metres for each stop up to it and a few after (for the missed-stop
 * alarm), or empty for a plain map point. destAlong is the destination's metres; after names the next stops.
 */
export interface Trip extends Point {
  title: string; name: string; path: number[]; destAlong?: number; after?: [string, number][];
}
export interface Contact { name: string; phone: string }
/** notify: trusted contacts messaged automatically when this trip's alarm rings (Pro). */
export interface SavedTrip { label: string; trip: Trip; notify?: Contact[] }

type BusFile = { version: string; stops: [string, number, number][]; routes: [string, string, number, number[], number[]][] };

let stops: BusFile['stops'] = [];
let routes: Route[] = [];

export async function loadBuses(): Promise<string> {
  const res = await fetch('buses.json');
  if (!res.ok) throw new Error('Bus list is missing. Run: npm run update-buses');
  const file: BusFile = await res.json();
  stops = file.stops;
  routes = file.routes.map(([number, towards, trips, stopIds, gaps]) => ({ number, towards, trips, stopIds, gaps }));
  return file.version;
}

export function metres(a: Point, b: Point): number {
  const y = (b.lat - a.lat) * 111320;
  const x = (b.lng - a.lng) * 111320 * Math.cos((a.lat * Math.PI) / 180);
  return Math.hypot(x, y);
}

const plain = (s: string) => s.toUpperCase().replace(/[^A-Z0-9]/g, '');
const stopPoint = (id: number): Point => ({ lat: stops[id][1], lng: stops[id][2] });

/** "500d" finds 500-D; "500d hebbal" narrows it to buses towards Hebbal. Buses passing near you come first. */
export function findRoutes(query: string, me: Point | null): RouteMatch[] {
  const [first, ...rest] = query.trim().split(/\s+/).map(plain).filter(Boolean);
  if (!first) return [];
  const rank = (r: RouteMatch) =>
    (plain(r.number) === first ? 4 : 0) + (r.near ? 2 : 0) + (plain(r.number.split(' ')[0]) === first ? 1 : 0);
  return routes
    .filter((r) => plain(r.number).startsWith(first) && rest.every((w) => plain(r.number + r.towards).includes(w)))
    .map((r) => ({ ...r, near: !!me && r.stopIds.some((id) => metres(me, stopPoint(id)) < 600) }))
    .sort((a, b) => rank(b) - rank(a) || b.trips - a.trips)
    .slice(0, 30);
}

export function routeStops(r: Route): Stop[] {
  let total = 0;
  return r.stopIds.map((id, i) => ({ name: stops[id][0], ...stopPoint(id), metres: (total += r.gaps[i]) }));
}

export function findStops(query: string): { name: string; point: Point }[] {
  const q = plain(query);
  if (q.length < 3) return [];
  const found = new Map<string, Point>();
  for (const [name, lat, lng] of stops) {
    if (plain(name).includes(q) && !found.has(name)) found.set(name, { lat, lng });
    if (found.size === 5) break;
  }
  return [...found].map(([name, point]) => ({ name, point }));
}

export function nearestIndex(list: Point[], me: Point): number {
  let best = 0;
  list.forEach((s, i) => { if (metres(me, s) < metres(me, list[best])) best = i; });
  return best;
}

/** Rough minutes from here, shown before starting. The live figure comes from Eta.java on the phone. */
export function estimateMinutes(trip: Trip, me: Point): number {
  const path: Stop[] = [];
  for (let i = 0; i < trip.path.length; i += 3) {
    path.push({ name: '', lat: trip.path[i], lng: trip.path[i + 1], metres: trip.path[i + 2] });
  }
  let left = metres(me, trip) * 1.35;
  const destAlong = trip.destAlong ?? path.at(-1)?.metres ?? 0;
  const before = path.filter((p) => p.metres <= destAlong);
  if (before.length) {
    const near = before[nearestIndex(before, me)];
    if (metres(me, near) < 1500) left = destAlong - near.metres;
  }
  const hour = new Date().getHours();
  return left / 1000 / (hour >= 7 && hour < 22 ? 18 : 26) * 60;
}
