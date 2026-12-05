import { readFileSync } from 'node:fs';
import { AudioServer } from './audio.js';
import { loadConfig, speakersFile, tokenFile } from './config.js';
import { Discovery } from './discovery.js';
import { ServerLink } from './link.js';
import { createLog } from './log.js';
import { Speakers } from './speakers.js';
import { loadToken } from './token.js';
import { GoogleTranslateTts, UrlTts } from './tts.js';

const version = (JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8')) as { version: string }).version;

async function main() {
  const config = loadConfig();
  const log = createLog(config.logLevel);
  const token = await loadToken(tokenFile(config), config.token);
  log.info(`SmartHommy bridge ${version} “${config.name}”, server ${config.serverUrl}`);

  const speakers = new Speakers({ log, file: speakersFile(config) });
  await speakers.load();
  const audio = new AudioServer(config.audioPort, config.advertiseHost);
  await audio.start();
  const tts = config.ttsUrl ? new UrlTts(config.ttsUrl, config.language) : new GoogleTranslateTts(config.language);

  const link = new ServerLink({
    serverUrl: config.serverUrl,
    token,
    name: config.name,
    version,
    speakers,
    tts,
    audio,
    log,
    onPaired: (paired) => {
      if (paired) {
        log.info('Paired with SmartHommy.');
        return;
      }
      log.info('');
      log.info('Not paired yet. In the SmartHommy app: Integrations → Add → Google Cast speakers, and paste this token:');
      log.info(`    ${token}`);
      log.info('');
    },
  });
  link.start();

  const discovery = new Discovery(log);
  discovery.on('found', (info) => speakers.found(info));
  discovery.start();

  const shutdown = () => {
    log.info('Stopping');
    discovery.stop();
    link.stop();
    speakers.stop();
    audio.stop();
    process.exit(0);
  };
  process.on('SIGTERM', shutdown);
  process.on('SIGINT', shutdown);
}

main().catch((err) => {
  console.error(err instanceof Error ? err.message : err);
  process.exit(1);
});
