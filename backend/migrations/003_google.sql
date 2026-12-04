-- Google account linking: SmartHommy acts as the OAuth 2.0 server Google signs in to.
-- Only hashes of codes and tokens are stored.

-- One row per linked Google account. Deleting it revokes every token issued under it.
CREATE TABLE oauth_grants (
  id uuid PRIMARY KEY,
  client_id text NOT NULL,
  refresh_token_hash text NOT NULL UNIQUE,
  created_at timestamptz NOT NULL DEFAULT now(),
  last_used_at timestamptz
);

-- Authorization codes: single use, a few minutes.
CREATE TABLE oauth_codes (
  code_hash text PRIMARY KEY,
  client_id text NOT NULL,
  redirect_uri text NOT NULL,
  expires_at timestamptz NOT NULL
);

CREATE TABLE oauth_access_tokens (
  token_hash text PRIMARY KEY,
  grant_id uuid NOT NULL REFERENCES oauth_grants(id) ON DELETE CASCADE,
  expires_at timestamptz NOT NULL
);
CREATE INDEX oauth_access_tokens_grant ON oauth_access_tokens (grant_id);
