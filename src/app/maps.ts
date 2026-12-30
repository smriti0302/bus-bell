import { importLibrary, setOptions } from '@googlemaps/js-api-loader';
import { Point } from './buses';

/**
 * Google Maps and Google place search. The key comes from public/maps.json, which the GitHub build writes
 * from the GOOGLE_MAPS_KEY secret, so it never sits in the code. Without a key, the map is hidden and place
 * search falls back to BMTC bus stops only.
 */
let ready: Promise<boolean> | null = null;

export function loadGoogle(): Promise<boolean> {
  return (ready ??= (async () => {
    try {
      const res = await fetch('maps.json');
      if (!res.ok) return false;
      const { key } = await res.json();
      if (!key) return false;
      setOptions({ key, v: 'weekly' });
      await Promise.all([importLibrary('maps'), importLibrary('places')]);
      return true;
    } catch {
      return false;
    }
  })());
}

export interface Suggestion { title: string; sub: string; km?: number; prediction: google.maps.places.PlacePrediction }

/** One search "session" (typing until a place is picked) is billed as a single lookup. */
export async function newSession(): Promise<google.maps.places.AutocompleteSessionToken> {
  const { AutocompleteSessionToken } = await importLibrary('places');
  return new AutocompleteSessionToken();
}

/** Places anywhere in the world, nearest to you first. */
export async function suggest(input: string, near: Point | null, sessionToken: google.maps.places.AutocompleteSessionToken): Promise<Suggestion[]> {
  const { AutocompleteSuggestion } = await importLibrary('places');
  const { suggestions } = await AutocompleteSuggestion.fetchAutocompleteSuggestions({
    input,
    sessionToken,
    ...(near ? { origin: near, locationBias: { center: near, radius: 50000 } } : {}),
  });
  return suggestions
    .map((s) => s.placePrediction)
    .filter((p): p is google.maps.places.PlacePrediction => !!p)
    .map((p) => ({
      title: p.mainText?.text ?? p.text.text,
      sub: p.secondaryText?.text ?? '',
      km: p.distanceMeters == null ? undefined : p.distanceMeters / 1000,
      prediction: p,
    }));
}

/** Where a picked suggestion is. Asks only for the location, Google's cheapest detail. */
export async function locate(s: Suggestion): Promise<Point> {
  const place = s.prediction.toPlace();
  await place.fetchFields({ fields: ['location'] });
  return { lat: place.location!.lat(), lng: place.location!.lng() };
}
