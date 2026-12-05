-- Phones that get push notifications (Firebase Cloud Messaging registration tokens).
CREATE TABLE push_devices (
  token         text PRIMARY KEY,
  name          text NOT NULL,
  created_at    timestamptz NOT NULL DEFAULT now(),
  last_seen_at  timestamptz NOT NULL DEFAULT now()
);
