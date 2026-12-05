-- Whether each phone is at home, from its geofence ("arrive" / "leave" triggers).
CREATE TABLE presence (
  phone_id    text PRIMARY KEY,
  name        text NOT NULL,
  home        boolean NOT NULL,
  updated_at  timestamptz NOT NULL DEFAULT now()
);
