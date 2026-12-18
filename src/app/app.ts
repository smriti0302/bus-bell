import { DatePipe } from '@angular/common';
import { Component, ElementRef, computed, effect, signal, viewChild } from '@angular/core';
import * as L from 'leaflet';
import { Checks, ProState, RingStyle, Status, bell, onPhone } from './bell';
import {
  Point, RouteMatch, SavedTrip, Stop, Trip, estimateMinutes, findRoutes, findStops, loadBuses, metres, nearestIndex, routeStops,
} from './buses';

const BENGALURU: Point = { lat: 12.9766, lng: 77.5713 };
const TILES = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png';

function saved<T>(key: string, fallback: T): T {
  try {
    return JSON.parse(localStorage.getItem(key) ?? 'null') ?? fallback;
  } catch {
    return fallback;
  }
}
function save(key: string, value: unknown) {
  try { localStorage.setItem(key, JSON.stringify(value)); } catch { /* storage full or blocked: nothing to do */ }
}

@Component({
  selector: 'app-root',
  imports: [DatePipe],
  templateUrl: './app.html',
  styleUrl: './app.css',
})
export class App {
  readonly onPhone = onPhone;
  readonly Math = Math;

  // Choosing
  readonly mode = signal<'bus' | 'place'>(saved('mode', 'bus'));
  readonly me = signal<Point | null>(null);
  readonly busesReady = signal(false);
  readonly dataDate = signal('');
  readonly busQuery = signal('');
  readonly route = signal<RouteMatch | null>(null);
  readonly showEarlier = signal(false);
  readonly placeQuery = signal('');
  readonly places = signal<{ name: string; point: Point }[]>([]);
  readonly placeMessage = signal('');
  readonly trip = signal<Trip | null>(null);
  readonly recents = signal<Trip[]>(saved('recents', []));
  readonly savedTrips = signal<SavedTrip[]>(saved('savedTrips', []));

  // Settings
  readonly lead = signal<number>(saved('lead', 10));
  readonly style = signal<RingStyle>(saved('style', 'alarm'));
  readonly mapsKey = signal<string>(saved('mapsKey', ''));
  readonly family = signal<string>(saved('family', ''));
  readonly checks = signal<Checks | null>(null);
  readonly testMessage = signal('');

  // Pro
  readonly proState = signal<ProState | null>(null);
  readonly pro = computed(() => !!this.proState()?.pro);
  readonly showPro = signal(false);
  readonly proReason = signal('');
  readonly proMessage = signal('');
  readonly proFeatures = [
    { title: 'Second ring', text: 'Rings again 2 minutes later unless you press "I\'m awake".' },
    { title: 'Missed-stop rescue', text: 'If you ride past your stop, it rings and names the next one.' },
    { title: 'Wrong-bus warning', text: 'Rings if your bus leaves its usual route.' },
    { title: 'Home and Office in one tap', text: 'Start a saved trip straight from your home screen.' },
    { title: 'Tell family', text: 'Send "about 10 min away" on WhatsApp from the alarm.' },
    { title: 'Live traffic', text: 'Use Google traffic times with your own Maps key.' },
  ];

  // Travelling
  readonly status = signal<Status | null>(null);
  readonly longestEta = signal(1);
  readonly error = signal('');
  readonly starting = signal(false);

  readonly now = signal(Date.now());
  readonly travelling = computed(() => {
    const s = this.status();
    return !!s && (s.running || s.ringing || s.snoozedUntil > this.now());
  });

  readonly matches = computed(() => (this.busesReady() ? findRoutes(this.busQuery(), this.me()) : []));
  readonly stopMatches = computed(() => (this.busesReady() ? findStops(this.placeQuery()) : []));
  readonly stops = computed<Stop[]>(() => (this.route() ? routeStops(this.route()!) : []));
  /** The stop you are at now, or -1 when you are not near this route. */
  readonly hereIndex = computed(() => {
    const me = this.me(), stops = this.stops();
    if (!me || !stops.length) return -1;
    const i = nearestIndex(stops, me);
    return metres(me, stops[i]) < 1500 && i < stops.length - 1 ? i : -1;
  });
  readonly minutesAway = computed(() => {
    const trip = this.trip(), me = this.me();
    return trip && me ? Math.max(1, Math.round(estimateMinutes(trip, me))) : null;
  });
  readonly failedChecks = computed(() => {
    const c = this.checks();
    return c ? this.checkList.filter((x) => !c[x.key]) : [];
  });

  readonly checkList: { key: keyof Checks; title: string; why: string }[] = [
    { key: 'location', title: 'Allow precise location', why: 'Needed to know how far you are from your stop.' },
    { key: 'notifications', title: 'Allow notifications', why: 'Needed to show the alarm while the phone is locked.' },
    { key: 'battery', title: 'Turn off battery saving for Bus Bell', why: 'Otherwise the phone may stop following your trip.' },
    { key: 'fullScreen', title: 'Allow full-screen alarms', why: 'Lets the alarm open over your lock screen.' },
  ];

  private readonly mapBox = viewChild<ElementRef<HTMLElement>>('map');
  private map?: L.Map;
  private pin?: L.CircleMarker;
  private meDot?: L.CircleMarker;

  constructor() {
    loadBuses().then(
      (version) => {
        this.dataDate.set(version.replace(/(\d{4})(\d\d)(\d\d)/, '$1-$2-$3'));
        this.busesReady.set(true);
      },
      (e: Error) => this.error.set(e.message),
    );
    navigator.geolocation?.watchPosition(
      (p) => this.me.set({ lat: p.coords.latitude, lng: p.coords.longitude }),
      () => {},
      { enableHighAccuracy: true, maximumAge: 15000 },
    );

    effect(() => save('mode', this.mode()));
    effect(() => save('lead', this.lead()));
    effect(() => save('style', this.style()));
    effect(() => save('mapsKey', this.mapsKey()));
    effect(() => save('recents', this.recents()));
    effect(() => save('family', this.family()));
    effect(() => save('savedTrips', this.savedTrips()));
    effect(() => bell.saveTrips({ items: this.savedTrips() }));
    effect(() => bell.saveSettings({ lead: this.lead(), style: this.style(), mapsKey: this.mapsKey(), family: this.family() }));
    effect(() => this.drawMap(this.mapBox()?.nativeElement, this.me(), this.trip()));

    bell.proStatus().then((p) => this.proState.set(p));
    bell.addListener('pro', (p) => this.proState.set(p));
    this.refresh();
    this.readChecks();
    setInterval(() => document.hidden || this.refresh(), 2000);
    document.addEventListener('visibilitychange', () => {
      if (document.hidden) return;
      this.refresh();
      this.readChecks();
    });
  }

  private async refresh() {
    const s = await bell.status();
    this.now.set(Date.now());
    if (s.etaSeconds > this.longestEta()) this.longestEta.set(s.etaSeconds);
    this.status.set(s);
  }

  async readChecks() {
    this.checks.set(await bell.checks());
  }

  setMode(mode: 'bus' | 'place') {
    this.mode.set(mode);
    this.trip.set(null);
    this.error.set('');
  }

  typeBus(text: string) {
    this.busQuery.set(text);
    this.route.set(null);
    this.trip.set(null);
  }

  pickRoute(r: RouteMatch) {
    this.route.set(r);
    this.showEarlier.set(false);
    this.trip.set(null);
  }

  pickStop(i: number) {
    const stops = this.stops();
    const s = stops[i];
    this.trip.set({
      title: this.route()!.number, name: s.name, lat: s.lat, lng: s.lng, destAlong: s.metres,
      // Three stops beyond yours let the missed-stop alarm say where to get down instead.
      path: stops.slice(0, i + 4).flatMap((p) => [p.lat, p.lng, p.metres]),
      after: stops.slice(i + 1, i + 4).map((p) => [p.name, p.metres] as [string, number]),
    });
  }

  isPicked(i: number): boolean {
    const t = this.trip();
    return !!t && t.destAlong === this.stops()[i].metres && t.name === this.stops()[i].name;
  }

  typePlace(text: string) {
    this.placeQuery.set(text);
    this.places.set([]);
    this.placeMessage.set('');
  }

  /** Runs only when you press search, to stay within the free search service's fair-use rules. */
  async searchPlace(event: Event) {
    event.preventDefault();
    const q = this.placeQuery().trim();
    if (!q) return;
    this.placeMessage.set('Searching');
    try {
      const url = new URL('https://photon.komoot.io/api/');
      url.search = new URLSearchParams({
        q, limit: '6', lat: String(BENGALURU.lat), lon: String(BENGALURU.lng), bbox: '77.2,12.6,78.0,13.4',
      }).toString();
      const res = await fetch(url);
      if (!res.ok) throw new Error();
      const data = await res.json();
      const places = data.features.map((f: any) => ({
        name: [...new Set([f.properties.name, f.properties.street, f.properties.district ?? f.properties.city])]
          .filter(Boolean).join(', '),
        point: { lat: f.geometry.coordinates[1], lng: f.geometry.coordinates[0] },
      }));
      this.places.set(places);
      this.placeMessage.set(places.length ? '' : 'Nothing found. Try another name, or tap the spot on the map.');
    } catch {
      this.placeMessage.set('Place search needs internet. Bus stops above still work, or tap the map.');
    }
  }

  pickPlace(name: string, p: Point) {
    this.trip.set({ title: 'Place', name, lat: p.lat, lng: p.lng, path: [] });
    this.places.set([]);
    this.placeQuery.set('');
    this.map?.setView([p.lat, p.lng], 15);
  }

  pickRecent(t: Trip) {
    this.trip.set(t);
  }

  // ---- Pro ----

  openPro(reason = '') {
    this.proReason.set(reason);
    this.proMessage.set('');
    this.showPro.set(true);
  }

  /** Runs the action when Pro is on, otherwise explains what Pro adds. */
  needPro(reason: string): boolean {
    if (this.pro()) return true;
    this.openPro(reason);
    return false;
  }

  async buy() {
    this.proMessage.set('');
    try {
      await bell.buy(); // Google Play's own payment sheet opens; the result arrives through the 'pro' listener
    } catch (e) {
      this.proMessage.set((e as Error).message);
    }
  }

  async restore() {
    try {
      const p = await bell.restore();
      this.proMessage.set(p.pro ? 'Pro is on. Thank you!' : 'No Pro purchase was found on this Google account.');
    } catch (e) {
      this.proMessage.set((e as Error).message);
    }
  }

  async setTestPro(on: boolean) {
    this.proState.set(await bell.setTestPro({ on }));
  }

  saveTrip(label: string) {
    const t = this.trip();
    if (!t || !this.needPro('Save trips like Home and Office, then start them in one tap.')) return;
    this.savedTrips.update((list) => [{ label, trip: t }, ...list.filter((s) => s.label !== label)].slice(0, 4));
  }

  startSaved(s: SavedTrip) {
    if (!this.needPro('Saved trips are part of Pro.')) return;
    this.trip.set(s.trip);
    this.start(s.trip);
  }

  removeSaved(i: number) {
    this.savedTrips.update((list) => list.filter((_, n) => n !== i));
  }

  async pinSaved(i: number) {
    try {
      await bell.pinTrip({ index: i });
    } catch (e) {
      this.error.set((e as Error).message);
    }
  }

  isSaved(label: string): boolean {
    const t = this.trip();
    return this.savedTrips().some((s) => s.label === label && s.trip.name === t?.name && s.trip.lat === t?.lat);
  }

  tellFamily() {
    const s = this.status();
    if (!s || !this.needPro('Tell family is part of Pro.')) return;
    const mins = Math.max(1, Math.round(s.etaSeconds / 60));
    bell.share({ text: s.etaSeconds > 0 ? `On the bus. About ${mins} min from ${s.name}.` : `On my way to ${s.name}.` });
  }

  changeLead(by: number) {
    this.lead.update((n) => Math.min(60, Math.max(1, n + by)));
  }

  async start(chosen?: Trip) {
    const t = chosen ?? this.trip();
    if (!t || this.starting()) return;
    this.error.set('');
    this.starting.set(true);
    try {
      this.longestEta.set(1);
      await bell.start({
        ...t, lead: this.lead(), style: this.style(), mapsKey: this.mapsKey().trim(),
      });
      this.recents.update((r) => [t, ...r.filter((x) => x.title !== t.title || x.name !== t.name)].slice(0, 4));
      await this.refresh();
    } catch (e) {
      this.error.set((e as Error).message);
    } finally {
      this.starting.set(false);
      this.readChecks();
    }
  }

  async cancel() {
    await bell.cancel();
    await this.refresh();
  }

  async stopRinging() {
    await bell.stopRinging();
    await this.refresh();
  }

  async testRing() {
    await bell.testRing({ style: this.style() });
    this.testMessage.set(onPhone ? 'Ringing in 5 seconds. Lock your phone now.' : 'Ringing only works in the phone app.');
    setTimeout(() => this.testMessage.set(''), 6000);
  }

  fix(what: keyof Checks) {
    bell.fix({ what });
  }

  /** Where along the progress line a given number of seconds-to-go sits, in percent. */
  along(secondsLeft: number): number {
    return Math.min(100, Math.max(0, 100 * (1 - secondsLeft / this.longestEta())));
  }

  private drawMap(box: HTMLElement | undefined, me: Point | null, trip: Trip | null) {
    if (!box) {
      this.map?.remove();
      this.map = this.pin = this.meDot = undefined;
      return;
    }
    if (!this.map) {
      const at = trip ?? me ?? BENGALURU;
      this.map = L.map(box, { zoomControl: false }).setView([at.lat, at.lng], 13);
      L.tileLayer(TILES, { maxZoom: 19, attribution: '&copy; OpenStreetMap contributors' }).addTo(this.map);
      this.map.on('click', (e) => this.trip.set({ title: 'Place', name: 'Pinned spot', lat: e.latlng.lat, lng: e.latlng.lng, path: [] }));
    }
    if (me) {
      this.meDot ??= L.circleMarker([me.lat, me.lng], { radius: 7, color: '#fff', weight: 3, fillColor: '#1b57a6', fillOpacity: 1 }).addTo(this.map);
      this.meDot.setLatLng([me.lat, me.lng]);
    }
    if (trip) {
      this.pin ??= L.circleMarker([trip.lat, trip.lng], { radius: 11, color: '#14181f', weight: 4, fillColor: '#ffb224', fillOpacity: 1 }).addTo(this.map);
      this.pin.setLatLng([trip.lat, trip.lng]);
    } else {
      this.pin?.remove();
      this.pin = undefined;
    }
  }
}
