-- Scenes, automations and home settings

CREATE TABLE settings (
  key         text PRIMARY KEY,
  value       jsonb NOT NULL,
  updated_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE scenes (
  id          uuid PRIMARY KEY,
  name        text NOT NULL,
  icon        text,
  actions     jsonb NOT NULL,              -- [{ deviceId, command }]
  sort_order  integer NOT NULL DEFAULT 0,
  created_at  timestamptz NOT NULL DEFAULT now(),
  updated_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE automations (
  id           uuid PRIMARY KEY,
  name         text NOT NULL,
  enabled      boolean NOT NULL DEFAULT true,
  trigger      jsonb NOT NULL,
  conditions   jsonb NOT NULL DEFAULT '[]'::jsonb,
  actions      jsonb NOT NULL,
  last_run_at  timestamptz,
  last_status  text,                       -- ok | error
  last_error   text,
  created_at   timestamptz NOT NULL DEFAULT now(),
  updated_at   timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE automation_runs (
  id             bigserial PRIMARY KEY,
  automation_id  uuid NOT NULL REFERENCES automations(id) ON DELETE CASCADE,
  at             timestamptz NOT NULL DEFAULT now(),
  source         text NOT NULL,            -- trigger | manual
  ok             boolean NOT NULL,
  error          text,
  steps          jsonb NOT NULL DEFAULT '[]'::jsonb
);
CREATE INDEX automation_runs_automation_idx ON automation_runs(automation_id, at DESC);
