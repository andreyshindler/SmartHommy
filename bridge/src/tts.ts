/** Turns text into speech the speakers can play. */
export interface Tts {
  speak(text: string): Promise<{ audio: Buffer; contentType: string }>;
}

type Fetch = typeof fetch;

/** Splits text into pieces of at most `max` characters, at sentence ends, then commas, then spaces. */
export function splitText(text: string, max = 200): string[] {
  const out: string[] = [];
  let rest = text.replace(/\s+/g, ' ').trim();
  while (rest.length > max) {
    const head = rest.slice(0, max + 1);
    let at = 0;
    // Prefer the latest good break that keeps a piece from being tiny.
    for (const breaks of [['. ', '! ', '? ', '; '], [', '], [' ']]) {
      const i = Math.max(...breaks.map((b) => head.lastIndexOf(b)));
      if (i > max / 3) {
        at = i + 1;
        break;
      }
    }
    if (!at) at = max;
    out.push(rest.slice(0, at).trim());
    rest = rest.slice(at).trim();
  }
  if (rest) out.push(rest);
  return out;
}

/**
 * Google Translate's speech: free, no key, many languages, clear voices. It's the
 * one the Google Translate site uses; limited to 200 characters a request, so
 * longer messages are spoken in pieces and joined (MP3 frames join cleanly).
 */
export class GoogleTranslateTts implements Tts {
  constructor(
    private readonly language: string,
    private readonly fetchImpl: Fetch = fetch,
  ) {}

  async speak(text: string) {
    const parts = splitText(text);
    const audio: Buffer[] = [];
    for (const [i, part] of parts.entries()) {
      const url = new URL('https://translate.google.com/translate_tts');
      url.search = new URLSearchParams({
        ie: 'UTF-8',
        client: 'tw-ob',
        tl: this.language,
        q: part,
        total: String(parts.length),
        idx: String(i),
        textlen: String(part.length),
      }).toString();
      const res = await this.fetchImpl(url, {
        headers: { 'user-agent': 'Mozilla/5.0 (X11; Linux aarch64) SmartHommy-bridge', referer: 'https://translate.google.com/' },
        signal: AbortSignal.timeout(15_000),
      });
      if (!res.ok) throw new Error(`Couldn’t make the speech (Google answered ${res.status})`);
      audio.push(Buffer.from(await res.arrayBuffer()));
    }
    return { audio: Buffer.concat(audio), contentType: 'audio/mpeg' };
  }
}

/**
 * Any speech server that takes the text in a URL and answers with audio, e.g. a
 * Piper server on the Pi for speech without the internet. The template gets
 * {text} and {lang} filled in: TTS_URL=http://localhost:5000/?text={text}
 */
export class UrlTts implements Tts {
  constructor(
    private readonly template: string,
    private readonly language: string,
    private readonly fetchImpl: Fetch = fetch,
  ) {}

  async speak(text: string) {
    const url = this.template.replaceAll('{text}', encodeURIComponent(text)).replaceAll('{lang}', encodeURIComponent(this.language));
    const res = await this.fetchImpl(url, { signal: AbortSignal.timeout(30_000) });
    if (!res.ok) throw new Error(`Couldn’t make the speech (the speech server answered ${res.status})`);
    return { audio: Buffer.from(await res.arrayBuffer()), contentType: res.headers.get('content-type')?.split(';')[0] || 'audio/wav' };
  }
}
