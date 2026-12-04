-- SmartHommy initial schema (single home, single user)

CREATE TABLE rooms (
  id          uuid PRIMARY KEY,
  name        text NOT NULL,
  icon        text,
  sort_order  integer NOT NULL DEFAULT 0,
  created_at  timestamptz NOT NULL DEFAULT now()
);

-- One row per connected integration type ('tuya', 'google', ...).
CREATE TABLE integrations (
  id            text PRIMARY KEY,
  config_enc    text NOT NULL,              -- AES-256-GCM encrypted JSON config
  status        text NOT NULL,              -- connected | error | connecting
  error         text,
  last_sync_at  timestamptz,
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE devices (
  id              uuid PRIMARY KEY,
  integration_id  text NOT NULL REFERENCES integrations(id) ON DELETE CASCADE,
  external_id     text NOT NULL,
  vendor_name     text NOT NULL,            -- name reported by the integration
  custom_name     text,                     -- user override
  room_id         uuid REFERENCES rooms(id) ON DELETE SET NULL,
  kind            text NOT NULL,
  capabilities    jsonb NOT NULL DEFAULT '[]'::jsonb,
  meta            jsonb NOT NULL DEFAULT '{}'::jsonb,   -- integration-private data (DP specs etc.)
  online          boolean NOT NULL DEFAULT false,
  favourite       boolean NOT NULL DEFAULT false,
  updated_at      timestamptz NOT NULL DEFAULT now(),
  created_at      timestamptz NOT NULL DEFAULT now(),
  UNIQUE (integration_id, external_id)
);
CREATE INDEX devices_room_idx ON devices(room_id);

CREATE TABLE refresh_tokens (
  token_hash  text PRIMARY KEY,
  expires_at  timestamptz NOT NULL,
  created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE audit_log (
  id          bigserial PRIMARY KEY,
  at          timestamptz NOT NULL DEFAULT now(),
  action      text NOT NULL,
  device_id   uuid,
  detail      jsonb NOT NULL DEFAULT '{}'::jsonb,
  ok          boolean NOT NULL,
  error       text
);
CREATE INDEX audit_log_at_idx ON audit_log(at DESC);
