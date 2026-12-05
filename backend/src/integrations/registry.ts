import { castDefinition } from './cast/index.js';
import { tuyaDefinition } from './tuya/index.js';
import type { IntegrationDefinition } from './types.js';

/**
 * Every integration SmartHommy knows about. To add one, implement
 * IntegrationDefinition in src/integrations/<name>/ and list it here;
 * the app's Integrations screen picks it up from GET /integrations/available.
 */
export const builtInIntegrations: IntegrationDefinition<any>[] = [tuyaDefinition, castDefinition];
