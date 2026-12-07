# Improvement Plan — ecommerce-microservice

Status legend: `[ ]` todo · `[~]` in progress · `[x]` done

Phases are ordered so that each one leaves the system in a runnable state. Do not start Phase 4 (Docker) before Phase 1 — containers won't help if the services don't compile or talk to each other.

---

## Phase 0 — Repo hygiene (½ day) ✅ done 2026-11-27

- [x] Stop ignoring `.mvn/` in `.gitignore` and commit `.mvn/wrapper/maven-wrapper.properties` for every service (the `mvnw` scripts are committed but can't run on a fresh clone).
- [x] Add a root aggregator `pom.xml` (`<packaging>pom</packaging>`, `<modules>` for all 7 services) so `./mvnw verify` builds everything in one command — needed for CI.
- [x] Align versions in a shared parent: one stable Spring Boot (**3.5.16** + Spring Cloud **2025.0.3** at the time; now Boot 4.2 + Cloud 2026.0, see Phase 5), one Spring Cloud train, Java 21 everywhere, jjwt version as a property.
- [x] Pick one config format per service (`application.yml`) and delete the duplicate `application.properties`.
- [x] Replace `Readme.docx` with `README.md` (architecture, ports, startup order, sample curl requests). Delete `inventory-service/HELP.md`.
- [x] Unify package names (done 2026-12-01): `api_gateway`, `eureka_server`, `product_service` and `com.ecommerce.auth_service` became `com.ecommerce.apigateway`, `.eurekaserver`, `.productservice` and `.authservice`, like the other three services. Moved with `git mv`, so history follows the files. Nothing outside the Java code referred to them (the MySQL user names `auth_service`/`product_service` are not packages and stay).

## Phase 1 — Make it work end-to-end (1–2 days) ✅ done 2026-11-27

- [x] **product-service compile error** — `ProductController.isProductValid` uses undefined `productService`; use `service`.
- [x] **cart → product Feign path** — `/api/product/validate` → `/api/products/validate`.
- [x] **order → inventory Feign path** — client calls `/api/inventory/isInStock?skuCode=`, controller exposes `/{skuCode}`. Added batch `GET /api/inventory?skuCode=a&skuCode=b`; order-service now makes one call per order.
- [x] **Kafka deserialization across services** — producer type headers reference classes that don't exist in the consumer. Set `spring.json.use.type.headers: false` + `spring.json.type.mapping` (e.g. `productCreated:com.ecommerce.inventoryservice.event.ProductCreatedEvent`) on both sides, or extract a shared `ecommerce-events` module.
- [x] **order-service KafkaTemplate** — delete `KafkaProducerConfig`, rely on Boot auto-config, inject a single `KafkaTemplate<String, Object>` in `OrderProducer` (since Phase 8 the outbox relay is the only producer).
- [x] **Cart NPE** — add `@Builder.Default` on `Cart.items`.
- [x] **Cart JSON recursion** — return a `CartDTO` (or `@JsonManagedReference`/`@JsonBackReference`).
- [x] **Gateway routes** — add `order-service` and `inventory-service`; product → `lb://PRODUCT-SERVICE`. Remove the placeholder `/secured/**` → `lb://your-service` route.
- [x] Externalise every `localhost` (Eureka, Kafka, MySQL) as `${ENV_VAR:default}` — prerequisite for Docker.
- [x] Smoke test: register → login → create product → inventory row appears → add to cart → place order → stock decremented.
- [x] Also: actuator added to every service, `open-in-view: false`, Kafka `ErrorHandlingDeserializer`, topics declared as `NewTopic` beans, messages keyed by SKU/order number, null stock defaults to 0.

## Phase 2 — Security (2–3 days) ✅ done 2026-11-27 (deferred items finished in Phase 4; Flyway in Phase 8)

**Authentication at the edge**
- [x] Apply `AuthFilter` as a default filter on all routes; whitelist exact paths (`/api/users/register`, `/api/users/login`, `GET /api/products/**`) using `startsWith`/`PathPattern`, not `contains`.
- [x] Return `401` from the filter (`exchange.getResponse().setStatusCode(...)`; `setComplete()`) instead of throwing.
- [x] Add `userId` and `role` claims to the JWT. Gateway strips any incoming `X-User-Id`/`X-User-Role` headers and sets them from the validated token.
- [x] Disable `discovery.locator.enabled` (it exposes every service at `/<service-id>/**`).
- [x] Services are not reachable except through the gateway: under Compose they sit on an `internal` Docker network and only the gateway is published (done in Phase 4).
- [x] Defence in depth (done 2026-12-01): product-, inventory-, cart- and order-service **validate the JWT themselves** (`JwtAuthenticationFilter`, jjwt, the shared `JWT_SECRET`), so the `X-User-*` headers are no longer trusted.
  - Without a valid token (signature, expiry, subject, role): 401 problem+json. Public paths match the gateway's (product reads), plus actuator and `/v3/api-docs`.
  - The `X-User-*` headers the controllers read are replaced with the token's claims by a request wrapper, so controllers are unchanged. On public paths they are removed.
  - ADMIN rules are enforced again in product and inventory (403).
  - order-service forwards the caller's token on Feign calls (`AuthorizationRelay`), since inventory-service now requires one. auth-service already authenticated every request itself.
  - Tests: a filter test per service (forged, expired and role-less tokens; spoofed headers replaced; public paths; admin rules); cart/order tests send real tokens; product/inventory MockMvc tests act as admin by default. Smoke test: from inside the Compose network, a forged `X-User-Id` without a token gets 401 and a customer token cannot create a product (403).

**Authorisation / business rules**
- [x] Cart: drop `@RequestParam userId`; read it from `X-User-Id`.
- [x] Order: store `userId`; add `GET /api/order` (my orders).
- [x] Order: **ignore client-supplied price** — fetch prices from product-service.
- [x] Add `Role` (`CUSTOMER`, `ADMIN`) to `User`; product create/update/delete require `ADMIN`.
- [x] Product: accept a `ProductRequest` DTO (no `id`), never the entity.

**Secrets & config**
- [x] Remove JWT secret and DB credentials from committed config; read from env (`JWT_SECRET`, `DB_USERNAME`, `DB_PASSWORD`). Generate a new secret — the committed one is public.
- [x] Add `.env.example` (committed) and keep `.env` ignored.
- [x] Dedicated DB user per service, limited to its own database (MySQL init script, done in Phase 4).
- [x] Kafka `trusted.packages` → explicit event packages, not `*`.

**auth-service hardening**
- [x] Fix `SecurityConfig`: permit only `/api/users/register`, `/api/users/login`, actuator health; everything else authenticated.
- [x] Single `PasswordEncoder` `@Bean`; remove the two `new BCryptPasswordEncoder()`.
- [x] `@Valid` on login; password policy (min length) on register.
- [x] Duplicate email → `409` with generic message (no 500/stack trace).
- [x] `JwtFilter`: catch parse exceptions for malformed tokens.
- [x] Shorter access token: 1 h, configurable via `JWT_EXPIRATION` (refresh tokens not implemented).
- [x] Brute-force protection: 5 failed logins lock the account for 15 min (429). In-memory per instance.

**Ops**
- [x] `show-sql: false` by default; `ddl-auto` configurable via `DDL_AUTO` (→ done in Phase 8: Flyway migrations, `ddl-auto: validate`, `DDL_AUTO` removed).
- [x] Eureka dashboard kept on the internal network only (done in Phase 4).
- [x] CORS config on the gateway for the frontend origin.
- [x] Also: `GET /api/users/me`, bootstrap admin via `ADMIN_EMAIL`/`ADMIN_PASSWORD`, emails normalised to lowercase, timing-safe login for unknown emails, path-traversal rejection at the gateway, 400/404/409 in auth and product, `/api/products/prices` batch endpoint.

## Phase 3 — Correctness & data integrity (2–3 days) ✅ done 2026-11-28

- [x] `@RestControllerAdvice` per service with custom exceptions → RFC 9457 problem details: 400/404/409, Feign failures → 503, unexpected → 500 without internals. Handlers extend `ResponseEntityExceptionHandler`, so standard MVC errors are covered too.
- [x] `ProductService.getProductById` → 404 instead of `null` (done in Phase 2).
- [x] Unique constraint on `skuCode` (Product, Inventory). Product-created consumer is idempotent (skip if the row exists), and so is delete.
- [x] Atomic stock deduction: rows locked with `SELECT … FOR UPDATE` in SKU order (no deadlocks), all-or-nothing per order. Verified with 5 concurrent orders for 1 unit: exactly 1 confirmed.
- [x] Stock check considers **quantity** (inventory returns `quantity`; order-service compares per SKU, duplicate lines summed).
- [x] Order saga: `PENDING` → inventory replies `StockReserved` / `StockRejected` on `stock-reservation-result` → `CONFIRMED` / `CANCELLED` (+ reason). Idempotent on both sides (reservation record per order number; transitions only from `PENDING`). Replaces the per-line `stock-deduct-topic`.
- [x] `@Transactional` on service write methods. Kafka events were first published after commit via `@TransactionalEventListener`; now through a transactional outbox (Phase 8).
- [x] → **Phase 8:** Transactional outbox, so an event is not lost if Kafka is down right after a commit. Also order cancellation that releases reserved stock (both done 2026-12-01).
- [x] Single source of truth for stock: `Product.stock` removed. `initialStock` on create goes to inventory via the event. Admin `PUT /api/inventory/{sku}` sets stock.
- [x] Product update (`PUT /api/products/{id}`, SKU immutable, so inventory needs no event) and delete → `ProductDeleted`. Created and deleted events share the `product-events` topic keyed by SKU, so they stay in order.
- [x] Cart: merge same SKU (max 100 per SKU), `quantity >= 1`, `@Transactional`, one cart per user and one line per SKU (unique constraints), `CartResponse` DTO, empty cart instead of 404, idempotent remove.
- [x] SKUs are matched without regard to case everywhere (done 2026-11-30). MySQL's default collation already compared them that way (`sku-1` found `SKU-1`, and the unique index made them one product) but the Java code compared exactly, so the services disagreed: cart's single add stored `sku-1`, bulk add rejected it, an order for it was a 400 "unknown product", and the inventory batch lookup reported it as 0 in stock. Now the product's stored spelling is canonical: cart and order resolve the request's spelling through product-service and store the product's; inventory and order compare case-insensitively (`String.CASE_INSENSITIVE_ORDER`). The reservation also sums lines case-insensitively, so `A-1` and `a-1` in one order can no longer each pass the stock check against the same row. Every SKU input now has the product SKU alphabet, so no accented SKU reaches MySQL's accent-insensitive comparison. No data migration needed. Smoke test: 51 checks.
- [x] `BigDecimal` for prices everywhere (entity `DECIMAL(19,2)`, DTOs, Feign).
- [x] Bean Validation on all request DTOs / params (SKU pattern, price digits, batch size limits).
- [x] `Location` header after register (done in Phase 2: `/api/users/me`).
- Note: `ddl-auto: update` doesn't change existing columns. Drop the dev databases after this upgrade.

## Phase 4 — Docker (1–2 days) ✅ done 2026-11-28

- [x] Multi-stage `Dockerfile`: builds with `eclipse-temurin:21-jdk`, runs on `eclipse-temurin:21-jre-alpine`. Layered jar, non-root user, `-XX:MaxRAMPercentage=75`. It is **one parameterised Dockerfile** (`--build-arg SERVICE=…`) instead of seven copies, with a BuildKit cache mount for `~/.m2`.
- [x] `.dockerignore` (`target/`, `.git`, IDE files and **`.env`**, so secrets never enter the build context).
- [x] Root `docker-compose.yml`:
  - `mysql` (single container; the init script creates the 5 databases and per-service users with grants on their own DB only)
  - `kafka` in KRaft mode (no ZooKeeper)
  - `eureka-server`, then all services, then `api-gateway`, the **only** service with a published port. The `backend` network is `internal` (no host access, no egress)
  - `healthcheck` on `/actuator/health` + `depends_on: condition: service_healthy`, so `docker compose up --wait` returns when everything is up
  - named volume for MySQL data; secrets from `.env` (`${VAR:?}`: Compose fails fast if one is missing)
- [x] Add `spring-boot-starter-actuator` to every service (health endpoints for compose/CI).
- [x] Hostnames via env vars (no `docker` profile needed). Eureka and load-balancer refresh intervals shortened in Compose, so a fresh stack is routable in seconds.
- [x] Memory: 512 MB per service (Eureka 384 MB), 1 GB each for Kafka and MySQL. Measured about 3.2 GB in use.
- [x] `scripts/e2e-smoke.sh`: 42 end-to-end checks through the gateway (saga, oversell race, errors, access control). Passes against the Compose stack, and Phase 6/7 will reuse it.
- Note: a cold `up` takes about 3–5 minutes on a laptop (7 JVMs starting at once). A single service starts in about 18 s.

## Phase 5 — Performance & resilience (1–2 days) ✅ done 2026-12-01

- [x] **Spring Boot 4.2 / Spring Framework 7.1 / Spring Cloud 2026.0 migration** (done 2026-11-29). Fixes the three Framework 6.2 CVEs (CVE-2026-47884, -47890, -47892) that were accepted in `.trivyignore`; that file is now empty. Spring Cloud 2026.0 was chosen over 2025.1 because 2025.1 is built on Boot 4.0, whose open-source support is ending.
  - Modular Boot 4 starters: `spring-boot-starter-webmvc`, `spring-boot-starter-kafka` (plain `spring-kafka` no longer gets auto-configuration), and the `*-test` starters for the test slices (`webmvc-test`, `webflux-test`, `kafka-test`, `security-test`). Moved packages: `@WebMvcTest`/`@AutoConfigureMockMvc`, `KafkaConnectionDetails`, `UserDetailsServiceAutoConfiguration`.
  - Jackson 3 (`tools.jackson`): Kafka uses `JacksonJsonSerializer`/`JacksonJsonDeserializer` (the old `Json*` classes are Jackson 2 and deprecated), and the tests inject the Jackson 3 `ObjectMapper`. Jackson 2 stays on the classpath only through libraries (jjwt-jackson, Eureka).
  - Testcontainers 2 (`testcontainers-*` artifacts, `org.testcontainers.mysql.MySQLContainer`). Framework 7's `HttpHeaders` is no longer a `Map` (`containsHeader`).
  - Removed the Boot-managed patch overrides (Tomcat, Netty, Jackson, FreeMarker, httpcore5): Boot 4.2 manages newer versions. Kept the pins for Bouncy Castle, Guava, lz4 and snappy, whose transitive versions are still older. Dependabot no longer holds back Spring Cloud trains.
  - Kafka clients are now 4.4 against the 3.9 broker image (supported: clients talk to brokers ≥ 2.1).
- [x] Batch inventory check (one Feign call per order, not per line item) — done in Phase 1
- [x] Same for cart product validation if multiple items (done 2026-11-30). The cart only added one SKU per request, so there was nothing to batch. New `POST /api/cart/items` (`{"items":[{skuCode, quantity}, ...]}`, at most 50 lines) adds several SKUs at once, all or nothing: lines with the same SKU are summed, every SKU is checked with **one** call to the existing `/api/products/prices` batch endpoint (404 names every unknown SKU), and every quantity is checked against the 100-per-SKU limit before anything changes. No product-service change. Smoke test: 47 checks.
- [x] Feign timeouts + Resilience4j circuit breaker/retry with fallbacks (done 2026-11-29, cart and order).
  - Timeouts: Feign connect 2 s / read 3 s (was 60 s read); gateway connect 2 s / response 10 s (504). All overridable by env var.
  - Gateway errors as problem+json (done 2026-11-30): a `WebExceptionHandler` ahead of Boot's default one answers every error the gateway raises itself in the services' RFC 9457 format: 504 response timeout, 503 for a service with no instance **or a refused/timed-out connection** (was a 500), 404 for a path with no route. The authentication filter's 401/403/400 use the same writer (they were `{status, error}`). Fixed `detail` text per status, never an exception message. Tested against the real gateway with a slow stub, a closed port and an unknown service; smoke test: 49 checks.
  - Circuit breaker per Feign client method (Spring Cloud OpenFeign + Resilience4j, settings in `ResilienceConfig`, overridable under `downstream.circuit-breaker.*`): opens at ≥ 50 % failures over the last 10 calls (after at least 5), fails fast for 10 s, then lets 2 trial calls through. 4xx answers do not count. The Resilience4j time limiter is off, so the Feign read timeout is the only timeout and calls stay on the request thread.
  - Fallbacks fail fast with `ServiceUnavailableException` → 503 problem response. No substitute data: an unchecked SKU, a guessed price or assumed stock would be worse than a clear error.
  - Retry only when the connection could not be opened (`ConnectFailureRetryer`, 3 attempts, 100/200 ms backoff, through the load balancer again). Read timeouts are not retried.
  - Tests: stub HTTP servers behind the real clients (timeout cut-off, circuit opens and stops calling, 4xx ignored, per-client circuits through `POST /api/order`). Checked on the Compose stack: with inventory-service stopped, the first order waits for the 2 s connect timeout, the next ones fail in ~30 ms, and orders work again ~5 s after a restart.
- [x] Pagination on `GET /api/products` (done 2026-11-29): `?page=0&size=20&sort=price,desc` → `{content, page, size, totalElements, totalPages}`. Explicit, validated parameters instead of a raw `Pageable` (which would sort by any entity property and turn an unknown one into a 500): `size` 1–100, `sort` limited to `id`/`name`/`price`, anything else is a 400. `id` is always the last sort key, so pages never overlap or skip equal values. Own response record, because Spring Data's `Page` JSON is not a stable format. Breaking change for the list endpoint (no client depended on the array yet). Smoke test: 44 checks.
- [x] `@EntityGraph`/fetch join for cart items and order line items to avoid N+1 (done in Phase 2).
- [x] **Cache product lookups** (done 2026-12-01). Caffeine in product-service, with three fixed caches: `products` (id), `productPages` (page/size/sort) and `productsBySku` (lower-case SKU).
  - `getPrices` answers cached SKUs from the cache and queries only the rest, in one query; `/validate` uses the same cache. Unknown SKUs are never cached.
  - Update and delete empty that product's entries and all pages; create empties the pages. The `TransactionAwareCacheManagerProxy` defers this until after the commit, so a concurrent read cannot repopulate the old value.
  - TTL 60 s (`PRODUCT_CACHE_TTL`) bounds staleness across instances. Caffeine rather than Redis: one instance today, no extra container, and the TTL covers scale-out. Callers (cart, order) deliberately cache nothing, so order prices stay authoritative.
  - `recordStats` feeds `cache_gets_total` to Prometheus, and a dashboard panel shows the hit ratio (the smoke run: 70 % for prices by SKU).
  - Tests: `ProductCachingTest` (real caches, counted repository calls: reads cached, not-found not cached, only uncached SKUs queried in any case, changes visible at once, pages per key). Smoke test: a price change is seen at once by id and by SKU (69 checks).

## Phase 6 — Testing (2–3 days) ✅ done 2026-11-29

181 tests (was 7); `./mvnw verify` runs all of them, with Docker for Testcontainers.

- [x] Unit tests for every service class (JUnit 5 + Mockito): `UserService` (real BCrypt), `LoginAttemptService` (controllable clock), `JwtService`, `CartService` (quantity limit, overflow), `ProductService` (events only on success), `InventoryService` (all-or-nothing reservation, duplicate lines summed, lock order, redelivery), `OrderService` (server-side prices, pre-check, idempotent saga transitions), and the Kafka consumers.
- [x] Controller slice tests (`@WebMvcTest`) for cart, product, inventory and order: validation (body and parameters), the problem+json error mapping (404/409/400/503/500 without internal details) and the gateway identity header.
- [x] Gateway `JwtAuthenticationFilter` tests: missing, malformed, expired, forged, unsigned and role-less tokens; public paths; spoofed `X-User-*` headers stripped; ADMIN-only writes; path traversal and encoded separators.
- [x] **Integration tests on Testcontainers** (MySQL, Kafka):
  - auth-service: register → login → `/me` through the real security chain; duplicate email (any case), validation errors, lockout after failed logins, admin bootstrap, a deleted user's token rejected.
  - product-service: create/delete events arrive on `product-events` keyed by SKU, with the logical type ids; a rejected create sends nothing.
  - inventory-service: 10 concurrent orders for 3 units reserve exactly 3 (real `SELECT … FOR UPDATE`); order-placed → stock-reserved / stock-rejected replies; redelivery deducts once; a malformed message does not block the partition; product events create/remove stock rows.
  - order-service: placing an order emits order-placed after commit; the reply moves it to CONFIRMED or CANCELLED (with reason), and late replies are ignored; orders are only visible to their owner.
- [x] E2E smoke test against `docker compose up`: `scripts/e2e-smoke.sh`, 42 checks (done in Phase 4, runs in CI).
- [x] JaCoCo report per module plus a `check` rule in the root `pom.xml`: `verify` fails if any `*.service` or `*.security` package drops below 70 % line coverage. Currently 95–100 %.
- Test Kafka image aligned with Compose (`apache/kafka:3.9.2`).

## Phase 7 — CI (1 day) — CD out of scope (not deploying anywhere) ✅ done 2026-11-28

- [x] `.github/workflows/ci.yml`, on PRs, pushes to `main` and manual runs (a newer push cancels the run in progress). Three parallel jobs:
  1. **Build and test:** `setup-java@v5` (Temurin 21, Maven cache) → `./mvnw -B verify` (Testcontainers) → upload surefire + JaCoCo reports
  2. **Docker + E2E:** throwaway secrets in `.env` → `docker compose build` → `up --wait` → `scripts/e2e-smoke.sh` → container logs on failure → Trivy scan of every image → `down -v`
  3. **Secret scan:** gitleaks over the full git history (clean locally: 16 commits, no leaks)
- [x] Security scanning:
  - Dependabot (`.github/dependabot.yml`): Maven (minor/patch grouped, Boot/Cloud majors ignored), Dockerfile, Compose, Actions
  - CodeQL (`.github/workflows/codeql.yml`): Java + Actions, `security-extended` queries, also weekly
  - Trivy fails the build on fixable CRITICAL CVEs; accepted exceptions are in `.trivyignore`, with reasons and expiry dates
  - gitleaks
- [x] First Trivy run found CRITICAL/HIGH CVEs in every image (Tomcat, Netty, Jackson, Bouncy Castle, FreeMarker, httpcore5, Guava, lz4, snappy). Fixed with same-minor patch overrides in the root `pom.xml`, and verified by the E2E run. Now 0 CRITICAL / 0 HIGH (with 3 documented exceptions).
- [x] The runtime image runs `apk upgrade` (2026-12-06): Alpine publishes security fixes before the Temurin image is rebuilt with them. Trivy had reported 9 fixable HIGH CVEs in every image, all in the base image's OS packages (OpenSSL 3.5.9, busybox 1.37.0-r31).
- [x] `mvnw` is now committed as executable (it was `100644`, which breaks `./mvnw` on Linux runners).
- [x] Branch protection on `main`: the `Build and test`, `Docker images, end-to-end test, image scan` and `Secret scan` checks are required; no force pushes or deletions. Admins are not enforced, so the owner can still push directly.
- [x] First runs on GitHub found two issues invisible locally, both fixed: parallel image builds raced while unpacking Maven into the shared cache (Maven now comes from a shared image layer), and gitleaks flagged the dummy test JWT secret (allowlisted in `.gitleaksignore`). CodeQL flagged a possible int overflow in the cart quantity check (fixed) and disabled CSRF in auth-service (expected: stateless JWT API without cookies).
- **Deferred:** CD (image publishing to GHCR, deploy job) — revisit only if a deployment target is chosen.

## Phase 8 — Nice to have ✅ done 2026-12-07

- [x] **Transactional outbox** (done 2026-12-01) in product-, order- and inventory-service, which replaces the after-commit `@TransactionalEventListener` publishers. Each service writes its Kafka messages to an `outbox_event` table in the business transaction (`Outbox.add`, `Propagation.MANDATORY`). `OutboxRelay` runs every 250 ms (`OUTBOX_POLL_INTERVAL_MS`), locks the oldest 100 rows (`SELECT … FOR UPDATE`, READ COMMITTED so there are no gap locks to block new inserts), sends them in id order and deletes each one once Kafka has acknowledged it. A failed send stops the batch, so messages for one key are never reordered; a second instance waits on the row locks. Wire format unchanged (JSON + logical `__TypeId__`), so producers now use a plain `StringSerializer` and `max.block.ms` is 5 s. At least once; every consumer was already idempotent. Kept as three small copies instead of a shared module (a shared JPA library would need entity scanning set up in each service and Dockerfile changes, for ~150 lines). Migrations: product V2, inventory V2, order V3. Checked on the Compose stack: with Kafka stopped, an order is accepted and held as 1 outbox row; it is sent ~10 s after Kafka returns, and the order is confirmed.
- [x] **Order cancellation** (done 2026-12-01): `POST /api/order/{orderNumber}/cancel`, owner only, from `PENDING` or `CONFIRMED` (409 if already cancelled, 404 for someone else's order). Saga replies and cancellation both lock the order row, so a reply racing a cancellation is either released or ignored. `orderPlacedTopic` was renamed `order-events` and now carries `orderPlaced` and `orderCancelled`, keyed by order number, so inventory always handles a cancellation after its placement. inventory-service puts back the stock of a `RESERVED` reservation once and marks it `RELEASED` (new enum value). A rejected reservation has nothing to put back. A cancellation that arrives before any reservation records a rejection, so a late placement cannot deduct stock. Smoke test: 56 checks (verified on the upgraded local volume).
- [x] **Observability** (done 2026-12-01). Micrometer Tracing (Brave) with Zipkin export, and the Prometheus registry, in the gateway and the five services (`spring-boot-starter-zipkin`, `micrometer-registry-prometheus`, `feign-micrometer` in cart/order). Property names checked against Boot 4.2's metadata (`management.tracing.export.zipkin.endpoint`).
  - **One trace per request**, across the gateway (Reactor context propagation), Feign and Kafka (`spring.kafka.template/listener.observation-enabled`). The trace also crosses the **outbox**: each row stores the writer's W3C `traceparent` (product V3, inventory V3, order V4), and the relay sends the message in a child span of it. The smoke test checks that the place-order trace in Zipkin contains all four services and Kafka consumer spans in inventory and order.
  - **Correlation id:** the trace id. It is in every log line (Boot's default correlation pattern), in every service, and returned by the gateway as `X-Trace-Id` (exposed to browsers via CORS).
  - **Noise filtered:** an `ObservationPredicate` drops actuator requests (health checks, scrapes); `management.observations.enable` turns off scheduled-task and Spring Security observations. Checked: after a smoke run, every trace in Zipkin starts at a gateway request.
  - **Metrics:** HTTP latency histograms, `application` tag on everything, plus `orders_total{event}`, `outbox_pending` and `outbox_send_failures_total`. The gateway's actuator moved to an unpublished management port (8090), so metrics are not public; the auth-service security chain permits `/actuator/prometheus`.
  - **Compose:** Zipkin (`zipkin-slim`, in memory) always runs. Prometheus and Grafana run under `--profile monitoring`, with the data source and an 8-panel dashboard provisioned from `docker/`. All three are on `127.0.0.1` only. Zipkin's own image health check breaks on two networks (`hostname -i` returns two addresses), so Compose overrides it.
  - Smoke test: 60 checks.
- [x] Flyway migrations replacing `ddl-auto` (done 2026-11-30). Each service with a database has `db/migration/V1__create_schema.sql`, which is exactly the schema Hibernate generated (taken from Hibernate's own DDL output against MySQL, constraint names included, so later migrations can refer to them on old and new databases alike). Hibernate now only validates; `DDL_AUTO` is gone. Databases created by Hibernate before are baselined at version 1 on first start (`baseline-on-migrate`) and only get later migrations: checked on the local Compose volume and in `FlywayBaselineTest` (Hibernate-generated schema with data → baseline → V2 → validation passes, data kept). First real migration: order-service `V2__index_orders_by_user.sql`, an index on `t_orders (user_id, order_date)` for "my orders", which was a full table scan. Verified on a fresh Compose project and on the upgraded volume (smoke test 51/51 on both).
- [x] **OpenAPI** (done 2026-12-01). springdoc-openapi 3.2.1 (the release built against Boot 4.2) in every service. `springdoc-openapi-starter-webmvc-api` in the five services, `-webflux-ui` in the gateway.
  - Each service: `OpenApiConfig` with title and description, a JWT bearer scheme required globally, and a relative server `/`, so "Try it out" goes through the gateway. An `OperationCustomizer` hides the `X-User-*` headers, which the gateway sets. `@Tag`/`@Operation` on all 22 endpoints, with their error statuses in the description. Public endpoints (login, register, catalogue reads) have an empty `@SecurityRequirements`. `override-with-generic-response: false`, because the exception handlers return a bare `ProblemDetail`, so the generated error responses would have no correct status.
  - Gateway: Swagger UI at `/swagger-ui.html`, listing the five specs, which load through public GET routes `/api-docs/<service>` → `lb://<SERVICE>/v3/api-docs` (added to the JWT filter's public list; other methods and deeper paths stay protected). auth-service's security chain permits `/v3/api-docs`.
  - Tests: spec checks in the order, product and auth integration tests: no `X-User-Id`; public reads without a security requirement; `@AuthenticationPrincipal` not exposed as a parameter; 201 responses. Plus a gateway filter test. Smoke test: 64 checks (UI, the five specs without a token, cancel documented, no gateway header).
- [x] **Spring Cloud Config Server** (centralised config, done 2026-12-07).
  - New `config-server` module (port 8888, `@EnableConfigServer`, `native` backend: plain YAML in [`config-repo/`](config-repo) instead of a Git repository). Under Compose the folder is mounted read-only; the server is on the internal network only and does not register with Eureka.
  - **Everything moved:** `config-repo/application.yml` holds the shared settings (datasource credentials' placeholders, Flyway/JPA, Kafka serialisation and observation, outbox interval, springdoc, `jwt.secret`, management/tracing, Eureka client), and `<service>.yml` each service's own (database URL, consumer group, trusted packages and type mapping, Feign/Resilience4j, gateway routes/CORS/Swagger UI, mail, ...). A service's `application.yml` keeps only its name, port and `spring.config.import: ...,configserver:${CONFIG_SERVER_URL}`. Eureka stays standalone.
  - **No secrets in it:** values are served with their `${...}` placeholders unresolved, and each service resolves them from its own environment (Compose variables or `.env`), so per-service DB passwords keep working.
  - **Required, applied on restart:** the import is not optional, so a service without the Config Server fails at startup; Compose starts it before every client (`depends_on: service_healthy`). No `/actuator/refresh` or Spring Cloud Bus: edit, then `docker compose restart <service>`.
  - **Tests:** each module's test `application.yml` replaces the main one (test resources come first on the class path), disables the config client and imports `../config-repo/application.yml` and `../config-repo/<service>.yml`, so the tests run against the real central configuration. Imported files win over the importing one, so tests set `JWT_SECRET` instead of `jwt.secret`. `ConfigServerApplicationTests`: every client gets its own file then the shared one, placeholders come back unresolved, health is UP.
- [x] **Payment and notification services** (done 2026-12-06).
  - **Payment is a saga step.** Once inventory reserved the stock, order-service moves the order to the new `AWAITING_PAYMENT` status and queues `paymentRequested {orderNumber, userId, amount}` on `payment-requests`. payment-service (port 8086, own database) charges through a simulated provider that approves amounts up to `PAYMENT_DECLINE_ABOVE` (10000.00) and declines larger ones, stores the outcome per order number (a redelivered request is answered again, never charged twice) and replies on `payment-results` through its own outbox. `paymentCompleted` → `CONFIRMED`; `paymentFailed` → `CANCELLED` ("Payment declined") plus `orderCancelled` on `order-events`, so inventory puts the stock back (the compensating step, reusing the cancellation path). Transitions only from the expected state, so late replies are ignored.
  - **Refunds.** payment-service consumes `order-events` and refunds a captured payment on `orderCancelled` (once). The request and the cancellation travel on different topics, so they can cross: both lock the payment row, and a cancellation that comes first records `CANCELLED`, so the late request is refused. `GET /api/payments/{orderNumber}` (owner only) through the gateway and in Swagger UI.
  - **New topics instead of new types on `order-events`:** inventory- and cart-service map every type id on that topic to a class, so an unknown type would fail to deserialize there.
  - **Notification.** order-service stores the customer's email (the token's claim, order V5 `user_email`; V5 also adds the status) and queues `orderStatusChanged` on `order-status` whenever an order ends `CONFIRMED` or `CANCELLED`, for any reason. notification-service (port 8087, own database, no API, not in Eureka) emails the customer through Spring Mail: a row per order and status, flushed against a unique key before sending, makes redelivery harmless; a failed send rolls back and is retried every 5 s for a minute. Under Compose the SMTP server is Mailpit (`axllent/mailpit:v1.34.0`, inbox on `127.0.0.1:8025`).
  - **Compose:** the MySQL init script moved from `docker-entrypoint-initdb.d` (fresh volumes only) to a one-shot `mysql-init` container that runs it on every `up`, so the two new databases are also created on existing volumes. New `.env` entries: `PAYMENT_DB_PASSWORD`, `NOTIFICATION_DB_PASSWORD`.
  - Tests: saga transitions in `OrderServiceTest`; the payment step and `order-status` in `OrderSagaIntegrationTest`; `PaymentServiceTest` and `PaymentIntegrationTest` (real Kafka and MySQL: charge once, decline, refund, cancellation first); `NotificationIntegrationTest` with a Mailpit container (content, once per status, no address). Smoke test: payment captured and refunded, a declined order with its stock put back, the emails in Mailpit, and one trace from the gateway to notification-service.
- [x] **Checkout endpoint** converting cart → order (done 2026-12-01): `POST /api/order/checkout` in order-service.
  - It reads the caller's cart through a new `CartServiceClient` (Feign, the user's token forwarded, circuit breaker and fallback like the other clients) and places the order through the same path as `POST /api/order`. Empty cart or more than 50 lines → 400.
  - The cart is emptied by an event, not by a call: `OrderPlaced` now carries `userId` and `fromCart`, and cart-service consumes `order-events` (its first Kafka use; `cart-group`) and removes the ordered quantities from that cart. A call after the commit could fail and leave a full cart (and a retry would order twice); the outbox event is sent if and only if the order was stored. Removing quantities, rather than clearing, keeps items added meanwhile. `cart_checkout` (cart V2) records processed order numbers, so redelivery is harmless. The cart row is locked (`SELECT … FOR UPDATE`) for adds and removals, so they cannot overwrite each other. Inventory ignores the two new fields.
  - Tests: checkout in `OrderServiceTest` (lines and event, empty cart, too many lines, out of stock), the controller and the saga integration test (the event carries the user and `fromCart`); removal in `CartServiceTest` (partial quantities, other spellings, lines gone meanwhile, redelivery); `CartCheckoutIntegrationTest` with real Kafka and MySQL (removed once, direct orders and cancellations ignored). Smoke test: checkout of Alice's cart → 201 with the cart's lines at server prices, cart empty a moment later, order confirmed and stock reduced; an empty cart → 400.

---

## Docker + CI: scope decision

**Docker: yes, strongly recommended.** Today running the project needs MySQL, Kafka and 7 services started by hand in the right order with matching `localhost` ports. One `docker compose up` fixes that for you, reviewers and CI.

**CI: in scope.** Build, unit tests, Testcontainers integration tests, `docker compose build`, and security scans all run on free GitHub-hosted runners (they have Docker).

**CD: out of scope for now** — the project is not being deployed anywhere. If that changes, the cheapest path is publishing images to GHCR on merge to `main`, then an SSH deploy job to a VM with ≥ 4–8 GB RAM running `docker compose pull && up -d`.

---

## Suggested order & rough effort

| Phase | Effort | Blocks |
|---|---|---|
| 0 Hygiene | ½ day | CI |
| 1 Make it work | 1–2 days | everything |
| 2 Security | 2–3 days | — |
| 3 Correctness | 2–3 days | — |
| 4 Docker | 1–2 days | E2E in CI |
| 5 Performance | 1–2 days | — |
| 6 Testing | 2–3 days (ongoing) | meaningful CI |
| 7 CI | 1 day | — |

Phases 2, 3 and 6 can run in parallel once Phase 1 is done. A sensible minimal path for a capstone demo: **0 → 1 → 4 → 7 (CI) → 2 → 6 → 3 → 5**.
