import { Capacitor, registerPlugin } from '@capacitor/core';
import { SavedTrip, Trip } from './buses';

export type RingStyle = 'alarm' | 'call';
export interface Settings { lead: number; style: RingStyle; mapsKey: string; family: string }
export interface Status {
  ringing: boolean; snoozedUntil: number; running: boolean; watching: boolean; name: string; etaSeconds: number;
  remainingM: number; ringAt: number; lastFixAt: number; lead: number; offRoute: boolean; problem: string;
}
export interface Checks { location: boolean; notifications: boolean; battery: boolean; fullScreen: boolean }
export interface ProState { pro: boolean; price: string; storeReady: boolean; testBuild: boolean; testPro: boolean }

interface BusBellPlugin {
  start(o: Trip & Partial<Settings>): Promise<void>;
  cancel(): Promise<void>;
  stopRinging(): Promise<void>;
  testRing(o: { style: RingStyle }): Promise<void>;
  status(): Promise<Status>;
  checks(): Promise<Checks>;
  fix(o: { what: keyof Checks }): Promise<void>;
  proStatus(): Promise<ProState>;
  buy(): Promise<void>;
  restore(): Promise<ProState>;
  setTestPro(o: { on: boolean }): Promise<ProState>;
  saveSettings(o: Partial<Settings>): Promise<void>;
  saveTrips(o: { items: SavedTrip[] }): Promise<void>;
  pinTrip(o: { index: number }): Promise<void>;
  share(o: { text: string }): Promise<void>;
  addListener(event: 'pro', listener: (s: ProState) => void): Promise<{ remove: () => Promise<void> }>;
}

export const onPhone = Capacitor.isNativePlatform();

/** In a desktop browser there is no alarm, so this stand-in runs a pretend 24-minute trip to work on the screens. */
class BrowserPreview implements BusBellPlugin {
  private trip: (Trip & Partial<Settings>) | null = null;
  private arrive = 0;
  private pro = false;
  private listeners: ((s: ProState) => void)[] = [];
  async start(o: Trip & Partial<Settings>) { this.trip = o; this.arrive = Date.now() + 24 * 60000; }
  async cancel() { this.trip = null; }
  async stopRinging() {}
  async testRing() {}
  async fix() {}
  async saveSettings() {}
  async saveTrips() {}
  async pinTrip() {}
  async share() {}
  async buy() { throw new Error('Buying Pro works once Bus Bell is installed from Google Play.'); }
  async restore() { return this.proStatus(); }
  async proStatus() { return { pro: this.pro, price: '₹99', storeReady: false, testBuild: true, testPro: this.pro }; }
  async setTestPro(o: { on: boolean }) {
    this.pro = o.on;
    const s = await this.proStatus();
    this.listeners.forEach((f) => f(s));
    return s;
  }
  async addListener(_: 'pro', f: (s: ProState) => void) {
    this.listeners.push(f);
    return { remove: async () => {} };
  }
  async checks() { return { location: true, notifications: true, battery: false, fullScreen: true }; }
  async status(): Promise<Status> {
    const eta = (this.arrive - Date.now()) / 1000;
    const lead = this.trip?.lead ?? 0;
    return {
      ringing: false, snoozedUntil: 0, running: !!this.trip, watching: false, name: this.trip?.name ?? '',
      etaSeconds: eta, remainingM: eta * 5, ringAt: this.arrive - lead * 60000, lastFixAt: Date.now(), lead,
      offRoute: false, problem: '',
    };
  }
}

export const bell: BusBellPlugin = onPhone ? registerPlugin<BusBellPlugin>('BusBell') : new BrowserPreview();
