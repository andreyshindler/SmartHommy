/**
 * Sun position maths (NOAA-style approximations, accurate to about a minute),
 * so sunrise/sunset automations work without any external service.
 */

const rad = Math.PI / 180;
const J1970 = 2440587.5;
const J2000 = 2451545;
const toJulian = (ms: number) => ms / 86_400_000 + J1970;
const fromJulian = (j: number) => new Date((j - J1970) * 86_400_000);

/** Altitude of the sun's centre in degrees, refraction ignored. */
export function sunElevation(at: Date, latitude: number, longitude: number): number {
  const d = toJulian(at.getTime()) - J2000;
  const g = (357.529 + 0.98560028 * d) * rad;
  const q = 280.459 + 0.98564736 * d;
  const L = (q + 1.915 * Math.sin(g) + 0.02 * Math.sin(2 * g)) * rad;
  const e = (23.439 - 0.00000036 * d) * rad;
  const ra = Math.atan2(Math.cos(e) * Math.sin(L), Math.cos(L));
  const dec = Math.asin(Math.sin(e) * Math.sin(L));
  const gmstHours = 18.697374558 + 24.06570982441908 * d;
  const hourAngle = (gmstHours * 15 + longitude) * rad - ra;
  const lat = latitude * rad;
  return Math.asin(Math.sin(lat) * Math.sin(dec) + Math.cos(lat) * Math.cos(dec) * Math.cos(hourAngle)) / rad;
}

/** Above the horizon, counting refraction and the sun's radius (the usual -0.833°). */
export const isSunUp = (at: Date, latitude: number, longitude: number) => sunElevation(at, latitude, longitude) > -0.833;

export interface SunTimes {
  sunrise: Date | null;
  sunset: Date | null;
  /** Set when the sun doesn't rise or doesn't set that day. */
  polar: 'day' | 'night' | null;
}

/** Sunrise and sunset for a calendar date (year, month 1–12, day) at a place. */
export function sunTimes(year: number, month: number, day: number, latitude: number, longitude: number): SunTimes {
  const jd = toJulian(Date.UTC(year, month - 1, day, 12));
  const n = Math.round(jd - J2000 + 0.0008);
  const jStar = n - longitude / 360;
  const M = ((357.5291 + 0.98560028 * jStar) % 360) * rad;
  const C = 1.9148 * Math.sin(M) + 0.02 * Math.sin(2 * M) + 0.0003 * Math.sin(3 * M);
  const lambda = ((M / rad + C + 180 + 102.9372) % 360) * rad;
  const transit = J2000 + jStar + 0.0053 * Math.sin(M) - 0.0069 * Math.sin(2 * lambda);
  const dec = Math.asin(Math.sin(lambda) * Math.sin(23.4397 * rad));
  const lat = latitude * rad;
  const cosW = (Math.sin(-0.833 * rad) - Math.sin(lat) * Math.sin(dec)) / (Math.cos(lat) * Math.cos(dec));
  if (cosW > 1) return { sunrise: null, sunset: null, polar: 'night' };
  if (cosW < -1) return { sunrise: null, sunset: null, polar: 'day' };
  const w = Math.acos(cosW) / rad / 360;
  return { sunrise: fromJulian(transit - w), sunset: fromJulian(transit + w), polar: null };
}
