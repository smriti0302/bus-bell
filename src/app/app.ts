import { DatePipe, DecimalPipe } from '@angular/common';
import { ICONS } from './icons';
import { Suggestion, loadGoogle, locate, newSession, suggest } from './maps';
import { Component, ElementRef, Injector, afterNextRender, computed, effect, inject, signal, viewChild } from '@angular/core';
import { Checks, PhoneChecks, ProState, RingStyle, StartOptions, Status, bell, onPhone } from './bell';
import {
  Contact, Point, RouteMatch, SavedTrip, Stop, Trip, estimateMinutes, findRoutes, findStops, loadBuses, metres, nearestIndex, routeStops,
} from './buses';

const PRIVACY_URL = 'https://gist.github.com/smriti0302/d8074c8f2cc1f5ba173c8f822fb556b3';
const BENGALURU: Point = { lat: 12.9766, lng: 77.5713 };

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
  imports: [DatePipe, DecimalPipe],
  templateUrl: './app.html',
  styleUrl: './app.css',
})
export class App {
  readonly onPhone = onPhone;
  readonly Math = Math;
  readonly icons = ICONS;
  readonly privacyUrl = PRIVACY_URL;
  private readonly injector = inject(Injector);

  // Choosing
  readonly page = signal<'bus' | 'place' | 'settings'>(saved('page', 'bus'));
  readonly mode = computed(() => (this.page() === 'place' ? 'place' : 'bus'));
  readonly me = signal<Point | null>(null);
  readonly busesReady = signal(false);
  readonly dataDate = signal('');
  readonly busQuery = signal('');
  readonly route = signal<RouteMatch | null>(null);
  readonly showEarlier = signal(false);
  readonly placeQuery = signal('');
  readonly places = signal<Suggestion[]>([]);
  readonly placeMessage = signal('');
  readonly googleReady = signal<boolean | null>(null); // null while loading
  private session?: google.maps.places.AutocompleteSessionToken;
  private searchTimer?: ReturnType<typeof setTimeout>;
  private searchCount = 0;
  readonly trip = signal<Trip | null>(null);
  readonly recents = signal<Trip[]>(saved('recents', []));
  // Two fixed slots, Home and Office. Older custom saved trips are dropped.
  readonly slots = ['Home', 'Office'] as const;
  readonly savedTrips = signal<SavedTrip[]>(saved<SavedTrip[]>('savedTrips', []).filter((s) => s.label === 'Home' || s.label === 'Office'));
  readonly choosingFor = signal<'Home' | 'Office' | null>(null); // picking the stop for this slot

  // Settings
  readonly lead = signal<number>(saved('lead', 10));
  readonly style = signal<RingStyle>(saved('style', 'alarm'));
  readonly mapsKey = signal<string>(saved('mapsKey', ''));
  readonly contacts = signal<Contact[]>(saved('contacts', []));
  readonly checks = signal<PhoneChecks | null>(null);
  readonly testMessage = signal('');

  // Pro
  readonly proState = signal<ProState | null>(null);
  readonly pro = computed(() => !!this.proState()?.pro);
  readonly showPro = signal(false);
  readonly proReason = signal('');
  readonly proMessage = signal('');
  readonly proFeatures = [
    { key: 'second', icon: 'snooze', title: 'Second ring', text: 'Rings again in 2 min unless you tap "I\'m awake".' },
    { key: 'missed', icon: 'skip_next', title: 'Missed-stop rescue', text: 'Rode past? It rings and names the next stop.' },
    { key: 'wrong', icon: 'alt_route', title: 'Wrong-bus alert', text: 'Rings if your bus leaves its route.' },
    { key: 'saved', icon: 'home', title: 'Home & Office', text: 'Start saved trips in one tap, even from your home screen.' },
    { key: 'contacts', icon: 'forum', title: 'Message contacts', text: 'SMS or WhatsApp your people, even automatically.' },
    { key: 'traffic', icon: 'traffic', title: 'Live traffic', text: 'Arrival time from Google traffic, with your own key.' },
  ];
  readonly proTile = signal('second');
  readonly proTileText = computed(() => this.proFeatures.find((f) => f.key === this.proTile())?.text ?? '');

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
  readonly stopMatches = computed(() => (this.busesReady() && !this.choosingFor() ? findStops(this.placeQuery()) : []));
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
  private map?: google.maps.Map;
  private meDot?: google.maps.Circle;
  private movedByHand = false;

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

    effect(() => save('page', this.page() === 'settings' ? this.mode() : this.page()));
    effect(() => save('lead', this.lead()));
    effect(() => save('style', this.style()));
    effect(() => save('mapsKey', this.mapsKey()));
    effect(() => save('recents', this.recents()));
    effect(() => save('contacts', this.contacts()));
    effect(() => save('savedTrips', this.savedTrips()));
    effect(() => bell.saveTrips({ items: this.savedTrips().map((s) => ({ label: s.label, trip: this.withMessage(s.trip, s) })) }));
    effect(() => bell.saveSettings({ lead: this.lead(), style: this.style(), mapsKey: this.mapsKey() }));
    loadGoogle().then((ok) => this.googleReady.set(ok));
    effect(() => this.drawMap(this.mapBox()?.nativeElement, this.googleReady(), this.me(), this.trip()));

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
    if (s.pendingMessage) this.openMessage(s.pendingMessage); // from the ring screen's button
    this.status.set(s);
  }

  async readChecks() {
    this.checks.set(await bell.checks());
  }

  setMode(mode: 'bus' | 'place' | 'settings') {
    // Each page opens at its top, once Angular has drawn it.
    afterNextRender(() => document.querySelector('main')?.scrollTo(0, 0), { injector: this.injector });
    if (mode === 'settings') {
      if (this.choosingFor()) this.cancelChoosing();
      this.page.set('settings');
      this.readChecks();
      return;
    }
    if (mode === this.page()) return;
    if (this.choosingFor()) this.cancelChoosing();
    this.page.set(mode);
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

  /** Google suggestions as you type, nearest first. Bus stops show alongside and work offline. */
  typePlace(text: string) {
    this.placeQuery.set(text);
    this.placeMessage.set('');
    clearTimeout(this.searchTimer);
    const q = text.trim();
    if (q.length < 3 || !this.googleReady()) {
      this.places.set([]);
      return;
    }
    this.searchTimer = setTimeout(async () => {
      const mine = ++this.searchCount;
      try {
        this.session ??= await newSession();
        const found = await suggest(q, this.me(), this.session);
        if (mine !== this.searchCount) return; // a newer search is on its way
        this.places.set(found);
        this.placeMessage.set(found.length || this.stopMatches().length ? '' : 'Nothing found. Move the map to the spot instead.');
      } catch {
        if (mine === this.searchCount) this.placeMessage.set('Place search needs internet. Bus stops still work.');
      }
    }, 300);
  }

  async pickSuggestion(s: Suggestion) {
    try {
      const point = await locate(s);
      this.session = undefined; // the lookup ends this search session
      this.pickPlace(s.title, point);
    } catch {
      this.placeMessage.set('Could not get that place. Check your internet.');
    }
  }

  pickPlace(name: string, p: Point) {
    this.trip.set({ title: 'Place', name, lat: p.lat, lng: p.lng, path: [] });
    this.places.set([]);
    this.placeQuery.set('');
    this.movedByHand = false;
    this.map?.panTo(p);
    this.map?.setZoom(16);
  }

  pickRecent(t: Trip) {
    this.trip.set(t);
  }

  // ---- Pro ----

  openPro(reason = '') {
    this.proReason.set(reason);
    this.proTile.set(reason || 'second');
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
    if (!t || !this.needPro('saved')) return;
    this.savedTrips.update((list) => {
      const old = list.find((s) => s.label === label);
      return [...list.filter((s) => s.label !== label), { label, trip: t, notify: old?.notify }]
        .sort((a, b) => (a.label === 'Home' ? -1 : b.label === 'Home' ? 1 : 0));
    });
  }

  startSaved(s: SavedTrip) {
    if (!this.needPro('saved')) return;
    this.trip.set(s.trip);
    this.start(s.trip);
  }

  slot(label: string): SavedTrip | undefined {
    return this.savedTrips().find((s) => s.label === label);
  }

  /** Step 1 of setting Home or Office: pick the stop the usual way, with a banner saying what for. */
  startChoosing(label: 'Home' | 'Office') {
    if (!this.needPro('saved')) return;
    this.sheet.set(null);
    this.choosingFor.set(label);
    this.trip.set(null);
    this.route.set(null);
    this.busQuery.set('');
    this.placeQuery.set('');
    this.places.set([]);
    this.page.set('place'); // Home and Office are chosen on the Google map
  }

  cancelChoosing() {
    this.choosingFor.set(null);
    this.trip.set(null);
  }

  /** Step 2: save it, then offer to message people when that trip's alarm rings. */
  saveSlot() {
    const label = this.choosingFor();
    if (!label || !this.trip()) return;
    this.saveTrip(label);
    this.choosingFor.set(null);
    this.trip.set(null);
    this.route.set(null);
    this.busQuery.set('');
    this.placeQuery.set('');
    this.openAuto(label, true);
  }

  openSlotMenu(label: string) {
    this.sheet.set({ mode: 'slot', label });
  }

  removeSlot(label: string) {
    this.savedTrips.update((list) => list.filter((s) => s.label !== label));
    this.sheet.set(null);
  }

  async pinSlot(label: string) {
    try {
      await bell.pinTrip({ index: this.savedTrips().findIndex((s) => s.label === label) });
      this.sheet.set(null);
    } catch (e) {
      this.sheetMessage.set((e as Error).message);
    }
  }

  isSaved(label: string): boolean {
    const t = this.trip();
    return !!t && this.savedTrips().some((s) => s.label === label && this.sameTrip(s.trip, t));
  }

  // ---- Trusted contacts and messages ----

  readonly sheet = signal<
    { mode: 'send'; text: string } | { mode: 'auto'; label: string; fresh?: boolean } | { mode: 'slot'; label: string } | null
  >(null);
  readonly picked = signal<string[]>([]); // phone numbers ticked in the sheet
  readonly sheetMessage = signal('');
  readonly allPicked = computed(() => this.contacts().length > 0 && this.picked().length === this.contacts().length);
  readonly adding = signal(false);

  sameTrip(a: Trip, b: Trip): boolean {
    return a.name === b.name && a.lat === b.lat && a.lng === b.lng;
  }

  /** Adds the auto-message for a saved trip. {min} becomes the minutes left when the alarm rings. */
  withMessage(t: Trip, s?: SavedTrip): StartOptions {
    if (!s?.notify?.length) return t;
    const notifyText = s.label === 'Home' ? 'Almost home! About {min} min away.' : `On the bus. About {min} min from ${t.name}.`;
    return { ...t, notify: s.notify, notifyText };
  }

  tellContacts() {
    const s = this.status();
    if (!s || !this.needPro('contacts')) return;
    const mins = Math.max(1, Math.round(s.etaSeconds / 60));
    this.openMessage(s.etaSeconds > 0 ? `On the bus. About ${mins} min from ${s.name}.` : `On my way to ${s.name}.`);
  }

  openMessage(text: string) {
    if (!this.needPro('contacts')) return;
    this.picked.set([]);
    this.sheetMessage.set('');
    this.sheet.set({ mode: 'send', text });
  }

  openAuto(label: string, fresh = false) {
    if (!this.needPro('contacts')) return;
    this.picked.set((this.slot(label)?.notify ?? []).map((c) => c.phone));
    this.sheetMessage.set('');
    this.sheet.set({ mode: 'auto', label, fresh });
  }

  togglePick(phone: string) {
    this.picked.update((p) => (p.includes(phone) ? p.filter((x) => x !== phone) : [...p, phone]));
  }

  pickAll() {
    this.picked.set(this.allPicked() ? [] : this.contacts().map((c) => c.phone));
  }

  setSheetText(text: string) {
    const sh = this.sheet();
    if (sh?.mode === 'send') this.sheet.set({ mode: 'send', text });
  }

  async send(via: 'sms' | 'whatsapp') {
    const sh = this.sheet();
    if (sh?.mode !== 'send') return;
    try {
      const r = await bell.sendMessage({ phones: this.picked(), text: sh.text, via });
      const n = this.picked().length;
      if (r.sent) this.sheetMessage.set(`SMS sent to ${n === 1 ? '1 person' : n + ' people'}.`);
      else this.sheet.set(null);
    } catch (e) {
      this.sheetMessage.set((e as Error).message);
    }
  }

  saveAuto() {
    const sh = this.sheet();
    if (sh?.mode !== 'auto') return;
    const notify = this.contacts().filter((c) => this.picked().includes(c.phone));
    this.savedTrips.update((list) => list.map((s) => (s.label === sh.label ? { ...s, notify } : s)));
    this.sheet.set(null);
  }

  /** Bubble colour for a contact, from the Sunset ride palette. */
  tint(i: number): string {
    return ['#b83b5e', '#6a2c70', '#f08a5d', '#2b193d'][i % 4];
  }

  initial(name: string): string {
    return (name.trim()[0] ?? '?').toUpperCase();
  }

  firstName(name: string): string {
    return name.trim().split(/\s+/)[0] ?? name;
  }

  savedIcon(label: string): string {
    return label === 'Home' ? 'home' : label === 'Office' ? 'work' : 'star';
  }

  autoNames(s: SavedTrip): string {
    return s.notify?.length ? s.notify.map((c) => this.firstName(c.name)).join(', ') : 'No message';
  }

  async addFromPhone() {
    const c = await bell.pickContact();
    if (c.phone) this.addContact(c.name || c.phone, c.phone);
  }

  addContact(name: string, phone: string): boolean {
    const digits = (x: string) => x.replace(/\D/g, '').slice(-10);
    if (digits(phone).length < 10) {
      this.sheetMessage.set('Enter a full mobile number.');
      return false;
    }
    this.contacts.update((list) => [...list.filter((c) => digits(c.phone) !== digits(phone)), { name: name.trim() || phone, phone }]);
    this.sheetMessage.set('');
    this.adding.set(false);
    return true;
  }

  removeContact(phone: string) {
    this.contacts.update((list) => list.filter((c) => c.phone !== phone));
    this.picked.update((p) => p.filter((x) => x !== phone));
    this.savedTrips.update((list) => list.map((s) => ({ ...s, notify: s.notify?.filter((c) => c.phone !== phone) })));
  }

  allowSms() {
    bell.allowSms();
  }

  clearRecents() {
    this.recents.set([]);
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
      const savedAs = this.savedTrips().find((s) => this.sameTrip(s.trip, t));
      await bell.start({ ...this.withMessage(t, savedAs), lead: this.lead(), style: this.style(), mapsKey: this.mapsKey().trim() });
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

  /**
   * Google map with a fixed pin in the middle: move the map under the pin (or tap a spot) to choose
   * exactly where you get down. Your position shows as a dot.
   */
  private drawMap(box: HTMLElement | undefined, ready: boolean | null, me: Point | null, trip: Trip | null) {
    if (!box || !ready) {
      this.map = this.meDot = undefined;
      return;
    }
    if (!this.map || this.map.getDiv() !== box) {
      const at = trip ?? me ?? BENGALURU;
      this.map = new google.maps.Map(box, {
        center: at, zoom: trip ? 16 : 14, disableDefaultUI: true, zoomControl: true, clickableIcons: false,
        gestureHandling: 'greedy', keyboardShortcuts: false,
      });
      this.meDot = undefined;
      this.map.addListener('dragstart', () => (this.movedByHand = true));
      this.map.addListener('click', (e: google.maps.MapMouseEvent) => {
        if (!e.latLng) return;
        this.movedByHand = true;
        this.map!.panTo(e.latLng);
      });
      this.map.addListener('idle', () => {
        if (!this.movedByHand) return;
        this.movedByHand = false;
        const c = this.map!.getCenter()!;
        this.trip.set({ title: 'Place', name: 'Pinned spot', lat: c.lat(), lng: c.lng(), path: [] });
      });
    }
    if (me) {
      this.meDot ??= new google.maps.Circle({
        map: this.map, radius: 18, clickable: false, zIndex: 2,
        fillColor: '#b83b5e', fillOpacity: 1, strokeColor: '#ffffff', strokeWeight: 3,
      });
      this.meDot.setCenter(me);
    }
  }
}
