import { describe, expect, it } from 'vitest';
import { isSunUp, sunTimes } from '../src/core/sun.js';
import { localTime, zonedTime } from '../src/core/clock.js';

const minutesApart = (a: Date | null, iso: string) => Math.abs(a!.getTime() - new Date(iso).getTime()) / 60_000;

describe('sun times', () => {
  it('matches published times within a few minutes', () => {
    const london = sunTimes(2026, 6, 21, 51.5074, -0.1278);
    expect(minutesApart(london.sunrise, '2026-06-21T03:43:00Z')).toBeLessThan(3);
    expect(minutesApart(london.sunset, '2026-06-21T20:21:00Z')).toBeLessThan(3);

    // Southern hemisphere, far east: sunrise falls on the previous UTC day.
    const sydney = sunTimes(2026, 12, 21, -33.8688, 151.2093);
    expect(minutesApart(sydney.sunrise, '2026-12-20T18:41:00Z')).toBeLessThan(3);
    expect(minutesApart(sydney.sunset, '2026-12-21T09:05:00Z')).toBeLessThan(3);
  });

  it('handles polar night and midnight sun', () => {
    expect(sunTimes(2026, 12, 21, 69.6492, 18.9553)).toEqual({ sunrise: null, sunset: null, polar: 'night' });
    expect(sunTimes(2026, 6, 21, 69.6492, 18.9553)).toEqual({ sunrise: null, sunset: null, polar: 'day' });
  });

  it('knows whether the sun is up', () => {
    expect(isSunUp(new Date('2026-06-21T12:00:00Z'), 51.5, -0.13)).toBe(true);
    expect(isSunUp(new Date('2026-06-21T23:30:00Z'), 51.5, -0.13)).toBe(false);
    expect(isSunUp(new Date('2026-06-21T23:30:00Z'), 69.65, 18.96)).toBe(true); // midnight sun
  });
});

describe('time zones', () => {
  it('converts wall-clock times both ways, across DST', () => {
    expect(zonedTime(2026, 7, 1, 12 * 60, 'Europe/Berlin').toISOString()).toBe('2026-07-01T10:00:00.000Z');
    expect(zonedTime(2026, 12, 1, 12 * 60, 'Europe/Berlin').toISOString()).toBe('2026-12-01T11:00:00.000Z');
    expect(zonedTime(2026, 12, 1, 7 * 60 + 30, 'America/New_York').toISOString()).toBe('2026-12-01T12:30:00.000Z');
    expect(localTime(new Date('2026-12-05T23:30:00Z'), 'Asia/Jerusalem')).toMatchObject({ day: 6, hour: 1, minute: 30, weekday: 0 });
  });
});
