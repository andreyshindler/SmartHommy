# Deploying SmartHommy on a VPS

Three containers: **Caddy** (HTTPS with automatic Let's Encrypt certificates), the **API**, and **PostgreSQL**.
1 vCPU and 1 GB RAM is plenty.

## 1. Prepare the server

- Point a DNS record (for example `home.example.com`) at the VPS IP.
- Install Docker Engine with the Compose plugin.
- Open only ports 22, 80 and 443 in the firewall. For example: `ufw allow OpenSSH && ufw allow 80,443/tcp && ufw allow 443/udp && ufw enable`.

## 2. Configure

```bash
git clone <this repo> smarthommy && cd smarthommy

# Generate secrets. Needs Node 22 once; or run the same commands inside `docker run --rm -it node:22 …`.
cd backend && npm ci && npm run gen-secrets && npm run hash-password && cd ..

cp deploy/.env.example deploy/.env
nano deploy/.env        # domain, POSTGRES_PASSWORD, JWT_SECRET, SECRETS_KEY, ADMIN_PASSWORD_HASH
chmod 600 deploy/.env
```

Keep a copy of `SECRETS_KEY` somewhere safe. Without it, the stored integration credentials can't be decrypted, and you would have to reconnect Tuya.

## 3. Start

```bash
cd deploy
docker compose up -d --build
docker compose logs -f api        # migrations run automatically on start
curl https://home.example.com/health
```

## Update

```bash
git pull && cd deploy && docker compose up -d --build
```

## Back up

```bash
docker compose exec -T postgres pg_dump -U smarthommy smarthommy | gzip > smarthommy-$(date +%F).sql.gz
```

Copy backups off the VPS, for example with a nightly cron job and `rclone`.
