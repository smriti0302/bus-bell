import { Capacitor, registerPlugin } from '@capacitor/core';

export type RingStyle = 'alarm' | 'call';
export interface StartOptions {
  name: string; lat: number; lng: number; path: number[]; lead: number; style: RingStyle; mapsKey: string;
}
export interface Status {
  ringing: boolean; running: boolean; name: string; etaSeconds: number; remainingM: number;
  ringAt: number; lastFixAt: number; lead: number; offRoute: boolean; problem: string;
}
export interface Checks { location: boolean; notifications: boolean; battery: boolean; fullScreen: boolean }

interface BusBellPlugin {
  start(o: StartOptions): Promise<void>;
  cancel(): Promise<void>;
  stopRinging(): Promise<void>;
  testRing(o: { style: RingStyle }): Promise<void>;
  status(): Promise<Status>;
  checks(): Promise<Checks>;
  fix(o: { what: keyof Checks }): Promise<void>;
}

export const onPhone = Capacitor.isNativePlatform();

/** In a desktop browser there is no alarm, so this stand-in runs a pretend 24-minute trip to work on the screens. */
class BrowserPreview implements BusBellPlugin {
  private trip: StartOptions | null = null;
  private arrive = 0;
  async start(o: StartOptions) { this.trip = o; this.arrive = Date.now() + 24 * 60000; }
  async cancel() { this.trip = null; }
  async stopRinging() {}
  async testRing() {}
  async fix() {}
  async checks() { return { location: true, notifications: true, battery: false, fullScreen: true }; }
  async status(): Promise<Status> {
    const eta = (this.arrive - Date.now()) / 1000;
    const lead = this.trip?.lead ?? 0;
    return {
      ringing: false, running: !!this.trip, name: this.trip?.name ?? '', etaSeconds: eta, remainingM: eta * 5,
      ringAt: this.arrive - lead * 60000, lastFixAt: Date.now(), lead, offRoute: false, problem: '',
    };
  }
}

export const bell: BusBellPlugin = onPhone ? registerPlugin<BusBellPlugin>('BusBell') : new BrowserPreview();
