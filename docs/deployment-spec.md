# Finel container deployment specification

## Purpose and scope

This specification defines the first reproducible deployment unit for Finel. The
unit contains only the application delivery boundary: Next.js, Spring Boot,
PostgreSQL, and Nginx. It does not provision a server, configure DNS, obtain TLS
certificates, install Tailscale, or introduce n8n/RAG/CI.

Cloudflare Tunnel terminates public HTTPS. Keep production settings outside Git.

## Target topology

```text
Cloudflare Tunnel -> bundled Nginx (127.0.0.1:8081) or shared Nginx (finel-proxy)
                      | /api/ -> finel-backend -> postgres (finel-db)
                      | /     -> finel-frontend
```

Compose allocates subnets automatically. The bundled proxy, frontend and backend
share `finel-internal`. Only the backend and PostgreSQL join the internal-only
`finel-db`. Spring calls Next directly for cache invalidation. In the shared
deployment the override removes bundled Nginx and attaches both application
services to the external `finel-proxy` network.

## Repository deliverables

| Path | Responsibility |
| --- | --- |
| `frontend/Dockerfile` | Builds and runs the production Next.js server without copying development files or `.env` files into the image. |
| `docker-compose.yml` | App services, isolated database network, persistent volume and loopback-only proxy binding. |
| `nginx/conf.d/finel.tunnel.conf` | Bundled Cloudflare Tunnel origin. |
| `deploy/ops/` | Shared proxy proposal, override, verification and rollback instructions. |
| `.dockerignore` | Excludes repository secrets, Git metadata, build outputs, dependencies, IDE files, and unrelated local artifacts from the Compose build context. |
| `backend/.dockerignore` | Excludes backend secrets, Gradle output, and local artifacts from the backend image context. |
| `frontend/.dockerignore` | Excludes frontend secrets, dependencies, Next build output, and local artifacts from the frontend image context. |
| `frontend/.env.production.example` | Documents frontend production variable names and safe example values; contains no secret. |
| `deploy/README.md` | Documents server prerequisites, first deployment, update, rollback, logs, backup, and restore verification. |

## Compose services and network rules

### `postgres`

- Uses a pinned PostgreSQL major image and a named volume mounted at
  `/var/lib/postgresql`.
- Reads only `POSTGRES_DB`, `POSTGRES_USER`, and `POSTGRES_PASSWORD` from the
  untracked root `.env`.
- Has no `ports` entry. Its only consumer is `finel-backend`.
- Provides a `pg_isready` health check.

### `finel-backend`

- Builds from `backend/Dockerfile` using `backend/` as the build context.
- Has no `ports` entry and is addressed by the Compose service hostname
  `finel-backend`.
- Receives DB/JWT/mail/Cloudinary settings, `FRONTEND_ORIGIN`, cookie settings,
  Flyway setting, `NEXT_REVALIDATE_URL`, and `REVALIDATE_SECRET`.
- Uses `DB_URL=jdbc:postgresql://postgres:5432/${POSTGRES_DB}`; `localhost` is
  never used for container-to-container traffic.
- Uses `NEXT_REVALIDATE_URL=http://finel-frontend:3000/internal/revalidate`.
- Keeps `ddl-auto=validate`. Flyway activation is an explicit deployment choice:
  `true` only for a new Flyway-owned database or an already approved baseline.

### `finel-frontend`

- Builds from `frontend/Dockerfile` using `frontend/` as its build context.
- Has no `ports` entry and is addressed as `finel-frontend:3000`.
- Receives `REVALIDATE_SECRET` at runtime only.
- Receives `NEXT_PUBLIC_API_BASE_URL=/api`, `SERVER_API_BASE_URL=http://finel-backend:8080`,
  and `NEXT_PUBLIC_SITE_URL=https://<public-domain>` as build arguments because
  Next.js can inline or evaluate these during `next build`.
- Optionally receives `NEXT_PUBLIC_GA_MEASUREMENT_ID` (from `GA_MEASUREMENT_ID`) as a build
  argument. It is a public GA4 ID in `G-XXXXXXXXXX` form; empty or malformed values render no
  analytics code. Changing it requires rebuilding the frontend image.
- `NEXT_PUBLIC_API_BASE_URL` must never contain a Docker hostname: browser code
  cannot resolve the private Compose DNS name.

### `nginx`

The bundled proxy publishes only `127.0.0.1:8081:80`. The shared proxy uses the
Finel server block described in [the operations guide](../deploy/ops/README.md).

## Nginx behavior

- Route `/api/` to Spring and other public paths to Next. Deny `/internal` and
  descendants with 403. Limit request bodies to 10 MiB.
- Trust CF-Connecting-IP only from the configured tunnel peer. Replace both CF
  and XFF headers with the resolved address. The bundled configuration trusts
  only container loopback until the operator verifies the actual tunnel peer.
- Spring trusts no proxy by default. Configure comma-separated literal IPv4 or
  IPv6 CIDRs, preferably /32 or /128. Invalid entries and /0 fail startup.
  Trusted peers may supply one CF address or, only when absent, one XFF address.
  Without trust, requests share the direct peer's rate limit.
- HTTPS security headers include HSTS and Report-Only CSP with Google Maps
  frames and Cloudinary images. The report endpoint discards payloads.

## Production environment contract

The server-local root `.env` is never committed. It supplies Compose interpolation
and backend/PostgreSQL runtime variables. Required categories are:

| Category | Variables | Consumer |
| --- | --- | --- |
| Database | `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | PostgreSQL, Spring |
| Rate limiting | `TRUSTED_PROXY_CIDRS` (empty by default) | Spring |
| Public routing | `PUBLIC_SITE_URL`, `FRONTEND_ORIGIN` | Compose build, Spring CORS |
| Analytics (optional) | `GA_MEASUREMENT_ID` | Compose build (frontend) |
| Cookie/auth | `JWT_SECRET`, `AUTH_COOKIE_SECURE=true`, `AUTH_COOKIE_DOMAIN` | Spring |
| External services | `MAIL_*`, `CLOUDINARY_*` | Spring |
| Migration | `SPRING_FLYWAY_ENABLED` | Spring |
| Cache invalidation | `NEXT_REVALIDATE_URL`, `REVALIDATE_SECRET` | Spring; secret also frontend runtime |

`PUBLIC_SITE_URL` is a public HTTPS URL. `FRONTEND_ORIGIN` must exactly match its
origin. `AUTH_COOKIE_DOMAIN` remains blank for a single-host deployment.

## Cache invalidation contract

This behavior already exists in application code and is configured, not rebuilt:

1. Product/category mutation commits successfully.
2. Spring's `AFTER_COMMIT` listener posts to `NEXT_REVALIDATE_URL` with
   `x-revalidate-secret`.
3. Next validates the secret and expires relevant product/category tags and paths.
4. A timeout, network error, or non-2xx response logs a warning and does not undo
   the successful mutation.

The initial deployment verifies one successful mutation and an external `403` for
the same `/internal/revalidate` path through Nginx.

## Operational procedures and acceptance criteria

`deploy/README.md` must document these exact operations:

- first deployment: clone, create root `.env`, configure the tunnel, then
  `docker compose up -d --build`;
- update: fetch the intended Git revision, build/start, and inspect status/logs;
- rollback: check out the previous known-good revision and rerun Compose build/start;
- backup: run `pg_dump` from the PostgreSQL container to a host backup location;
- restore verification: restore a dump into an empty disposable PostgreSQL
  instance, then start the backend with that database and confirm it validates;
- sensitive-data rule: never copy `.env`, certificate private keys, cookies, or
  production logs into Git or issue reports.

The implementation is accepted when the following are demonstrated in a safe
deployment environment:

- `docker compose config` resolves successfully with the production `.env`;
- `docker compose up -d --build` starts all services;
- public traffic reaches Nginx, `/api/*` reaches Spring, and normal paths reach Next;
- login, CSRF, admin product/category mutations, Cloudinary signing/upload, and
  inquiry SMTP flow work;
- cache invalidation occurs after a successful mutation, but a forced frontend
  invalidation failure does not fail the mutation;
- database data persists through `docker compose restart`;
- no application ports are publicly bound and `/internal/*` is `403` externally;
- logs do not contain secret values;
- backup and restore verification succeeds.
