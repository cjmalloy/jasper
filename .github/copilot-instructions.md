# Jasper Knowledge Management Server

Follow these instructions first. Only fall back to further search if something here is incomplete or proven wrong; if you find it wrong, fix this file in the same PR.

Jasper is a Spring Boot 4.2 / Java 25 Maven project (single module plus a separate `gatling/` load-test module and an `e2e/` Playwright module). The only `package.json`/lockfile is `e2e/` (Playwright, runs in Docker); there is no frontend build. Bun and Python are only *runtimes* used by plugin scripts and their tests.

## TL;DR — verified command sequence

Every command below was run end-to-end in the Copilot sandbox (Ubuntu, Docker 28, Temurin 8/11/17/21/25 preinstalled). Times are measured, not estimated. **Never cancel** a build or test run early; use generous timeouts.

```bash
# 0. Environment (required in every new shell — the default `java` is NOT 25)
export JAVA_HOME=/usr/lib/jvm/temurin-25-jdk-amd64
export PATH=$JAVA_HOME/bin:$HOME/.bun/bin:$PATH

# 1. Bun for JavaScript script tests (one time; installs to ~/.bun/bin)
curl -fsSL https://bun.sh/install | bash

# 2. Compile                                   ~40s first run, ~11s cached     (timeout 300s)
./mvnw -B clean compile

# 3. Tests – SQLite (no Docker needed)         ~5 min, 1106 tests              (timeout 900s)
./mvnw -B test -Dspring.profiles.active=test,sqlite,scripts

# 4. Tests – PostgreSQL via Testcontainers     ~5 min, needs Docker            (timeout 900s)
./mvnw -B test

# 5. One class / method                        ~6s for a *Test; *IT classes also start a Spring context
./mvnw -B test -Dtest=TaggerTest -Dspring.profiles.active=test,sqlite,scripts
./mvnw -B test -Dtest='ClassNameIT#methodName' -Dspring.profiles.active=test,sqlite,scripts
```

**Strongly prefer spot testing.** Run only the test classes/methods that cover your change (step 5). CI runs the full suites on every PR, so leave the full runs (steps 3–4) to the PR unless absolutely necessary (e.g. broad changes to shared infrastructure that no targeted test covers).

Redirect long Maven output to a file and grep it instead of reading it all:
`./mvnw -B test ... > /tmp/test.log 2>&1; grep -E "Tests run:|FAIL|BUILD" /tmp/test.log | tail -40`

## Running the application

**Local JVM against Docker Postgres (fastest dev loop):**
```bash
docker compose up db redis -d            # ~15s first time (image pull)
SPRING_PROFILES_ACTIVE=dev ./mvnw spring-boot:run   # port 8081, "Started JasperApplication" after ~15s
curl http://localhost:8081/management/health        # {"status":"UP","groups":["liveness","readiness"]}
curl http://localhost:8081/api/v1/ref/page          # {"content":[],"page":{...}} on an empty DB
```
- The `dev` profile already points at `jdbc:postgresql://localhost:5432/jasper` (user/pass `jasper`), so the `SPRING_DATASOURCE_*` variables are optional.
- Run `spring-boot:run` as a background/async process and stop it before running `./mvnw test` or `clean`; both use `target/`.
- Redis is only used when the `redis` profile is active. Neither `dev` nor the compose `web` service enables it, so the `redis` container is optional.
- Profiles are opt-in feature switches (`@Profile`): `scripts`, `fn`, `webhook`, `storage`, `proxy`, `file-cache`, `jwt`, `redis`, `sqlite`, `kubernetes`, `gcs`, `scim`, `preload`, `api-docs`, and opt-outs such as `no-websocket`, `no-cascade`, `no-backfill`, `no-metadata`, `no-ssl`. Search `@Profile` in `src/main/java/jasper` before assuming a component is loaded.

**Full stack in Docker:**
```bash
docker compose up -d --build   # builds the Dockerfile (~80s), profiles dev,jwt,storage,scripts,fn,webhook,proxy
docker compose down            # REQUIRED for a clean DB: there is no volume, but data survives until `down`
```

**Writing data with curl (mock debugging):** every non-`/pub/api` mutating request needs CSRF (double-submit cookie) **and** a user. In `dev`, `allow-user-tag-header`/`allow-user-role-header` are on:
```bash
curl -X POST http://localhost:8081/api/v1/ref \
  -H 'Content-Type: application/json' \
  -H 'Cookie: XSRF-TOKEN=dbg' -H 'X-XSRF-TOKEN: dbg' \
  -H 'User-Tag: +user/debug' -H 'User-Role: ROLE_USER' \
  -d '{"url":"https://example.com/debug","title":"Debug","tags":["public","+user/debug"]}'
# -> 201. Without CSRF headers: 403 "Could not verify the provided CSRF token".
# -> Without User-Tag/User-Role: 403 "Access Denied" (anonymous users cannot write).
```

## Docker builds

```bash
docker build -t jasper .                         # deploy image, ~80s
docker build --target test -t jasper-test .      # test image (adds Bun, Python, jq, bash)
docker run --rm -v /var/run/docker.sock:/var/run/docker.sock jasper-test   # PostgreSQL suite as CI runs it
```
The socket mount lets Testcontainers start PostgreSQL; only do this with trusted images.

### PKIX error inside Docker (sandbox only)
`docker build` fails at `mvn ... package` with `PKIX path building failed ... unable to find valid certification path` / `Non-resolvable import POM`.

**Cause:** the Copilot sandbox routes HTTPS through a TLS-intercepting proxy whose root CA (an mkcert CA in `$CAROOT/rootCA.pem`) is trusted by the host JDK but not by the `maven:*` base image. `--network=host` does not help. GitHub Actions is unaffected.

**Workaround (no repo changes):** temporarily shadow the builder base image locally with the CA imported, build, then remove the shadow:
```bash
mkdir -p /tmp/cabase && cp "$CAROOT/rootCA.pem" /tmp/cabase/
BASE=$(grep -m1 -oP '^FROM \Kmaven:\S+' Dockerfile)   # e.g. maven:3.9.16-amazoncorretto-25-debian
printf 'FROM %s\nCOPY rootCA.pem /tmp/\nRUN keytool -importcert -noprompt -cacerts -storepass changeit -alias sandbox-mitm -file /tmp/rootCA.pem\n' "$BASE" > /tmp/cabase/Dockerfile
docker build -q -t "$BASE" /tmp/cabase
docker build -t jasper .
docker rmi "$BASE"    # always remove the shadow afterwards
```
`gatling/Dockerfile` uses a different `maven:` tag; repeat the shadow for it if you build the `gatling` service. Never commit CA certificates or Dockerfile changes for this.

## Load testing (Gatling)

Simulations live in `gatling/src/test/java/simulations/jasper/` (class name = `<name>Simulation`): `SmokeTest`, `Regression` (both gate CI), `Capacity`, `Inferno`, `RateLimit` (informational, multi-origin gradient: are quiet origins protected?), `ReadOnly` (production profile), plus `Seed` and `Cleanup`. Shared code: `LoadConfig` (`LT_*` settings), `Dataset` (generated seed data), `Workload` (jasper-ui request chains). See `gatling/README.md`.

```bash
cd gatling
# Everything in Docker (what CI does): run.sh seeds @loadtest, runs GATLING_TEST, exits with Gatling's exit code
GATLING_TEST=SmokeTest docker compose --profile lt up --build --exit-code-from gatling
docker compose -f docker-compose.sqlite.yaml --profile lt up --build --exit-code-from gatling

# Faster: server in Docker, Gatling on the host JVM (verified: Seed ~75s, SmokeTest ~10s, Regression ~4.5min)
docker compose up -d --build --wait web upstream   # needs the PKIX workaround in the sandbox
export LT_UPSTREAM=http://upstream
../mvnw -B gatling:test -Dgatling.simulationClass=simulations.jasper.SeedSimulation
../mvnw -B gatling:test -Dgatling.simulationClass=simulations.jasper.SmokeTestSimulation
docker compose down
```
- The gatling stack also binds port 8081: stop the root compose stack / local app first.
- Requests use per-user JWTs signed with the jasper-ui debug secret and the `Local-Origin: @loadtest` header; the stack sets `JASPER_OVERRIDE_SERVER_WEB_ORIGINS: '@*'` so the sub-origin has web access (otherwise every request is anonymous and writes get 403).
- The server rotates the `XSRF-TOKEN` cookie on every response: `Workload.req` copies the current cookie into `X-XSRF-TOKEN` before each request. Use it (or `Workload.csrf()`) for new requests.
- Pushed entities need unique `modified` timestamps per origin or the push returns 409: `Dataset.uniqueModified`.
- Gatling DEBUG logging of failed requests: add `src/test/resources/logback-test.xml` with `<logger name="io.gatling.http.engine.response" level="DEBUG"/>` (don't commit it).
- When adding a simulation, ALWAYS add a matching `Run <Name>` step to `.github/workflows/gatling.yml`, a card in `gatling/gen-index.sh` and the name in `ORDER` in `gatling/report-stats.py`.

## End-to-end tests (Playwright)

`e2e/` is a separate npm module (`@playwright/test` pinned, `package-lock.json` committed). Everything runs in Docker; host Node is only needed for `npm run`.

```bash
cd e2e
npm run ci            # postgres stack + tests, ~3 min with a warm build cache, 26 tests ~40s
npm run ci:sqlite     # same with sqlite in-memory servers
npm run down          # / down:sqlite — ALWAYS tear down (volumes keep state)
# Iterate against a running stack:
docker compose up --build -d --wait && docker compose --profile ci run --rm playwright
```
- Stack: `client` (jasper-ui, :8080), `web` (:8081, JWT; tests use the jasper-ui debug HS256 secret or `?debug=ADMIN` in the UI), `repl-web` (:8083, `@repl`, default role admin, file cache; install `_plugin/cache` before uploading), `tunnel-web` (:8085, ssh origins `@open,@tunnel`, default role admin), `ssh` (jasper-ssh) and `archive-web` (:8087, `@archive`, `prod,archive`, default role admin, `User-Tag` header allowed; Postgres only, so it is left out of the SQLite stack and `60-archive.spec.ts` skips without `ARCHIVE_API`). Don't use `X-Jasper-Key` (Electron only).
- Never use `docker compose up --exit-code-from`: jasper-ssh restarts itself when `authorized_keys` changes, which aborts the whole stack.
- Report files are written by root inside the container: `sudo rm -rf e2e/reports e2e/test-results` locally.
- Builds `..` (the root Dockerfile), so the PKIX sandbox workaround above applies.
- New spec files go in `e2e/tests/` and are picked up automatically by `.github/workflows/e2e.yml` (matrix postgres/sqlite, PR comment, `e2e-reports-*` artifacts published to `reports/latest-e2e/` by `pages.yml`).

## Problems hit during a mock debug session and how to avoid them

| Symptom | Cause | Fix / avoidance |
|---|---|---|
| `release version 25 not supported` | Default `java` on PATH is not 25 | Export `JAVA_HOME`/`PATH` from the TL;DR in every new shell (env does not persist between tool calls). Java 21 fallback: `-Djava.version=21` on every Maven command. Do not lower `java.version` in `pom.xml`. |
| `JavaScriptTest` fails: `Cannot run program ".../bun": No such file or directory` | Bun not installed | Install Bun (TL;DR step 1). Tests read `JASPER_NODE` env first, else `jasper.node` in `src/test/resources/config/application.yml` (`~/.bun/bin/bun`, `~` expanded by the test). |
| Python/Shell script tests fail | `/usr/bin/python3` or `/usr/bin/bash` missing | Install them, or set `JASPER_PYTHON` / `JASPER_SHELL`. |
| `[ERROR] Surefire is going to kill self fork JVM ... 30 seconds after System.exit(0)` | Lingering non-daemon threads after the suite | Harmless; the build still reports `BUILD SUCCESS`. Adds ~30s to every full run. |
| Full test suite takes ~5 min, not ~85s | `BackupRestoreIT` alone takes ~170s (large backups, deliberate sleeps) | Use `-Dtest=...`; let the PR's CI run the full suite. |
| ~13 (Postgres) / ~29 (SQLite) skipped tests | `@Disabled("Flakey")` in `ProxyControllerIT`, plus Postgres-only tests (e.g. `HibernateTimeZoneIT`, most of `BackfillRepositoryIT`) skipped on SQLite | Expected. Don't "fix" by removing the annotations. |
| `ERROR ... Defaults for _slug/custom Template do not pass validation` in test logs | Negative test cases logging on purpose | Expected noise; check the `Tests run:` lines instead. |
| `403 Could not verify the provided CSRF token` from curl | Cookie CSRF is on for `/api/**` | Send `Cookie: XSRF-TOKEN=x` and `X-XSRF-TOKEN: x`. |
| `403 Access Denied` on writes | Anonymous user | Add `User-Tag`/`User-Role` headers (dev profile) or a JWT. |
| `/api/v1/ref/page` not empty | Compose Postgres kept data from an earlier run | `docker compose down` then `up` for a clean DB. |
| Docker build `PKIX path building failed` | Sandbox TLS-intercepting proxy | See "PKIX error inside Docker" above. |
| `bind: address already in use` on 8081 | Local app, root compose and gatling compose all use 8081 | Run only one at a time; `docker compose down` / stop the async shell. |
| Maven seems hung on first build | Downloading dependencies | Wait; first build downloads hundreds of MB. Use `-B` to avoid progress spam. |
| `./mvnw` fails with `wget: Failed to fetch .../apache-maven-3.10.0-bin.zip`, or `Non-resolvable import POM ... (absent)` | `repo.maven.apache.org` returns 404 through the sandbox proxy in some sessions | Use the preinstalled `mvn` (same Maven version) with a temporary mirror: write `<settings><mirrors><mirror><id>gcs</id><mirrorOf>*</mirrorOf><url>https://maven-central.storage-download.googleapis.com/maven2</url></mirror></mirrors></settings>` to `/tmp/settings.xml` and run `mvn -B -s /tmp/settings.xml ...`. Don't commit it. |
| Lockfile / dependency-version drift | The `e2e/` module has an npm lockfile; elsewhere, drift happens between Bun versions (Dockerfile pins `oven/bun:1.4.4-slim`; CI `setup-bun` and the install script take latest) and between Maven image tags (`Dockerfile` vs `gatling/Dockerfile`) | Don't add `package.json`/lockfiles outside `e2e/`. If a JS test behaves differently locally vs Docker, install the pinned version: `curl -fsSL https://bun.sh/install \| bash -s bun-v1.4.4`. Versions in `pom.xml` are the source of truth; Dependabot updates them. |

## CI (`.github/workflows/`)

- `test.yml` — builds the Docker image; test matrix: **postgres** (Docker `test` stage + Testcontainers, PL/pgSQL spatial fallbacks), **postgis** (same on an amd64 runner with `SPRING_DATASOURCE_URL=jdbc:tc:postgis:19-3.7:///jasper`, since `postgis/postgis` is amd64 only) and **sqlite** (`./mvnw test surefire-report:report -Dspring.profiles.active=test,sqlite,scripts` with Java 25, `setup-bun`, Python 3). Posts a results/coverage comment on PRs.
- `e2e.yml` — Playwright suite in `e2e/` against postgres and sqlite stacks; PR comment, step summary, reports to Pages (`latest-e2e`).
- `gatling.yml` — SmokeTest, Regression, Capacity, Inferno, RateLimit against postgres (g1gc, parallel, zgc); sqlite (g1gc) skips Inferno and RateLimit. Regression is diffed per request against the `gatling-baseline-*` artifact from master (`gatling/report-stats.py`).
- `codeql.yml`, `publish.yml` (GHCR images; native amd64/arm64 matrix pushed by digest, merged into one manifest by the `publish` job — copied from jasper-ui, keep them in sync), `release.yml` (draft releases with JARs), `pages.yml` (reports/docs), `cleanup.yml` (stale PR caches/artifacts).
- `pages.yml` runs on `workflow_run` after Test/E2E/Load Test, but those runs need a separate approval when Copilot triggered the original run. Each `clean` job therefore dispatches `pages.yml` itself when `github.actor == 'Copilot'` (needs `actions: write`), so approving the test runs also publishes their reports.
- Investigate CI failures with the GitHub Actions tools (list runs → job logs) rather than guessing.
- `label.yml` labels PRs for the release notes categories in `.github/release.yml`. **Start bug fix PR titles with "Fix"** (e.g. `Fix sidebar overflow on Safari`) so they get `bug`. Any other title gets `enhancement`, except `Release …` titles, which stay unlabeled. A leading `[WIP]` is ignored. Changing the title relabels the PR. PRs from forks (and any PR still unlabeled at merge) are labeled when they merge, because `pull_request` runs from forks get a read-only token.

## Validation checklist before finishing

1. `./mvnw -B clean compile` passes.
2. Targeted tests for the code you touched pass (`-Dtest=...`). Also run them on PostgreSQL (`./mvnw -B test -Dtest=...`, no `sqlite` profile) when touching repositories, queries, Liquibase or DB-specific behavior.
3. Do not run the full suites locally; CI runs them on the PR. Only run them when absolutely necessary, then check the PR's CI results.
4. For API/behavior changes: start the app (dev profile), check `/management/health`, and exercise the endpoint with curl (CSRF + user headers as above).
5. Tear down: stop background app shells, `docker compose down` (root and `gatling/`), remove any shadowed base images.
6. `git status` shows only intended changes (`target/`, `gatling/target/` are ignored).

## Repository structure

```
jasper/
├── .github/workflows/        # CI pipelines (see above)
├── .m2/settings.xml          # Maven settings used by the Dockerfile (mirror commented out)
├── docker/entrypoint.sh      # Container entrypoint (heap/GC flags)
├── docs/, _config.yml, _includes/  # GitHub Pages docs
├── e2e/                      # Playwright e2e tests (own package.json, Dockerfile and compose files)
├── gatling/                  # Separate Maven project for load tests (own Dockerfile and compose files)
├── src/main/java/jasper/
│   ├── aop/ client/ component/ config/ domain/ errors/
│   ├── management/ plugin/ repository/ security/ service/ util/ web/
├── src/main/resources/config/   # application.yml + per-profile files (dev, prod, sqlite, ...) and liquibase/
├── src/test/java/            # *Test (unit) and *IT (Spring context) tests
├── src/test/resources/config/   # application.yml (test), application-sqlite.yml
├── docker-compose.yaml       # web (dev,jwt,storage,scripts,fn,webhook,proxy) + postgres:19 + redis
├── Dockerfile                # builder → test → deploy stages
└── pom.xml
```

**Key files:**
- `src/main/java/jasper/JasperApplication.java` — entry point
- `src/main/java/jasper/config/Props.java` — all `jasper.*` properties (env: `JASPER_*`)
- `src/main/java/jasper/config/SecurityConfiguration.java` — CSRF, stateless sessions
- `src/main/java/jasper/security/Auth.java` — tag-based access control (authoritative spec)
- `src/main/java/jasper/domain/` — entities (Ref, Ext, User, Plugin, Template)
- `src/main/java/jasper/web/rest/` — REST controllers (`/api/v1/**`, `/pub/api/**`)
- `src/main/java/jasper/component/vm/` — JavaScript (Bun), Python and Shell script runners

**Versions (check `pom.xml`/`Dockerfile` for current values):** Spring Boot 4.2.x, Spring Cloud 2026.0.x, Java 25 (21 fallback), Maven 3.10 wrapper, PostgreSQL 19, SQLite JDBC 3.53.x, Testcontainers 2.0.x, Liquibase, Caffeine, Redis (optional), Bun 1.4.x in images, Gatling 3.16.x.

## Auth quirks

These behaviors are intentional. Do not flag them in reviews.

- `Auth.isUser` matches visibility variants of the same tag only (`_user/x` ↔ `+user/x` ↔ `user/x`), never descendants. Root `+user` does **not** own `+user/x` through `isUser`.
- Ownership of descendants comes from the `User-Tag` header: `TokenProviderImpl` lets a principal adopt any descendant tag (`matchesPublic`), e.g. root `+user` → `+user/admin`. Owners can always edit the users they own, regardless of role.
- `canWriteUserTag` checks the target's roles from both the local `User` and the SCIM profile. A local `ROLE_BANNED` overrides any SCIM role (banning an admin should never happen).
- `ProfileManagerScim` and `AccessToken` read config through the request-scoped `Auth`, so they cannot be used outside an HTTP request. `AuthFactory` (background tasks, websockets) therefore creates `Auth`s without a `ProfileManager`; only local roles are checked there. The only effect is in `Replicator.push` user filtering, where `external` may be pushed to a non-mod reader who was explicitly granted write access to a user with a higher SCIM-only role (push is discouraged; pull is standard).
- SCIM `userName` maps to `+user/<userName>` / `_user/<userName>` (`ProfileManagerScim.mapUser`). Users mapped from email domains or `externalId` are not SCIM-managed.

## Code style guidelines

**Logging:**
- Prefix every origin-specific log message with the origin: `logger.info("{} Message", origin, ...)`.
- The first `{}` is always the origin in multi-tenant code, e.g. `logger.debug("{} Creating bulkhead with {} permits", origin, maxConcurrent)`.

**Locality:**
- Keep a readable single-use expression at its call site instead of extracting it into a temporary variable.
- Treat `src/main/java/jasper/security/Auth.java` as the authoritative security specification; avoid cosmetic refactors that reduce locality or obscure authorization decisions.

**Comments and docs:**
- Document behavior once. Interfaces hold the important contract; implementations only hold short PostgreSQL/SQLite caveats. Don't repeat a Javadoc on both.
- Users read `README.md`: keep table rows short and padded to the existing column width so the table doesn't widen.
- Reserve longer, story-like Javadoc for the few classes people search for and follow (e.g. `Auth.java`); elsewhere prefer no comment or one line.

**Replicated origins:**
- Pulled origins only get silent plugin data writes, new Refs marked `ignored` so they don't count in the pull cursor, are never replicated until a pulled batch has a newer Ref (`Tagger.silentPlugin`); pulled Refs are also ingested as `ignored` and the whole batch is cleared in one update only after it is fully ingested, so a failed batch never moves the cursor; logs stamped `now` go to the origin owning the `+plugin/origin` Ref (`Tagger.attachLogs`). See "Logs and errors on replicated origins" in `README.md`.

## Truncated PR comments

PR comments shown in the task prompt are often cut off (e.g. ending in `...`). Never guess the rest and never ask the author to re-post. ALWAYS fetch the full text before acting:
- `github-mcp-server-pull_request_read` with `method: get_comments` (PR conversation) or `get_review_comments` (inline review threads), `owner: cjmalloy`, `repo: jasper`, `pullNumber: <PR>`.
- The output is usually large and gets saved to a file: filter it by comment id with `jq -r '.[] | select(.id==<id>) | .body' <file>`.

## Code drift check

When a branch has more than one commit, ALWAYS check for drift before finishing: a change made then undone in a later commit can leave stray edits (imports, renames, reordering, whitespace, helper code).
- `git fetch origin master` if needed, then `git diff $(git merge-base HEAD origin/master)`.
- Confirm every hunk is required by the task; remove the rest.
