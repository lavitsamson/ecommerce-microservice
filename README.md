# E-commerce Microservices

A microservice-based e-commerce backend built with Java 21, Spring Boot 4.2 and Spring Cloud 2026.0.
Each business capability runs as its own service with its own MySQL database (database-per-service).
Clients talk only to the API gateway. Services find each other through Eureka, call each other synchronously with OpenFeign, and publish events to each other asynchronously through Kafka.

> Status: complete. Every phase of the improvement roadmap in [PLAN.md](PLAN.md) is done (Phases 0–8). Continuous deployment is out of scope: the project is built and tested in CI but not deployed anywhere.

## Architecture

```
                 ┌──────────────┐
  client ──────▶ │ api-gateway  │ :8080
                 └──────┬───────┘
                        │ lb:// (Eureka)
   ┌──────────┬─────────┼───────────┬─────────────┬────────────┐
   ▼          ▼         ▼           ▼             ▼            ▼
 auth      product   inventory    cart          order       payment
 :8081      :8082     :8083       :8085         :8084        :8086
                         ▲           │ Feign       │ Feign
                         └───────────┼─────────────┤ (stock pre-check, cart)
                                     └─▶ product ◀─┘ (prices)

 Kafka:  product   ── product-events ───────────▶ inventory
         order     ── order-events ─────────────▶ inventory, cart (after a checkout), payment (refunds)
         inventory ── stock-reservation-result ─▶ order
         order     ── payment-requests ─────────▶ payment
         payment   ── payment-results ──────────▶ order
         order     ── order-status ─────────────▶ notification :8087 ──SMTP──▶ Mailpit :8025

 eureka-server :8761  (service registry)
 config-server :8888  (configuration of every service except Eureka, from config-repo/)
```

| Service | Port | Database | Responsibility |
|---|---|---|---|
| eureka-server | 8761 | – | Service registry |
| config-server | 8888 | – | Central configuration: serves [`config-repo/`](config-repo) to the other services at startup |
| api-gateway | 8080 | – | Single entry point and routing |
| auth-service | 8081 | `ecommerce_auth_db` | Register, login, issue JWT |
| product-service | 8082 | `ecommerce_product_db` | Product catalogue (name, description, price); publishes `product-events` |
| inventory-service | 8083 | `ecommerce_inventory_db` | Stock per SKU (single source of truth); consumes `product-events`, `order-events`; publishes `stock-reservation-result` |
| order-service | 8084 | `ecommerce_order_db` | Places and cancels orders (saga); publishes `order-events`, `payment-requests`, `order-status`; consumes `stock-reservation-result`, `payment-results` |
| cart-service | 8085 | `ecommerce_cart_db` | Shopping cart; validates products; consumes `order-events` (empties the cart after a checkout) |
| payment-service | 8086 | `ecommerce_payment_db` | Charges orders through a simulated payment provider, refunds cancelled ones; consumes `payment-requests`, `order-events`; publishes `payment-results` |
| notification-service | 8087 | `ecommerce_notification_db` | Emails customers when an order is confirmed or cancelled; consumes `order-status`. No API |

### Order flow (saga)

1. `POST /api/order`: order-service fetches prices from product-service and pre-checks quantities with inventory-service (fast 400/409 for the client). Then it stores the order as **`PENDING`** and returns 201.
2. In the same transaction it queues `OrderPlaced {orderNumber, items, userId, fromCart}` for `order-events` (transactional outbox, see below).
3. inventory-service locks the SKU rows (`SELECT … FOR UPDATE`, in SKU order) and deducts stock for **every line or none**. It records the outcome per order number, so a redelivered event is never applied twice. Then it replies `StockReserved` or `StockRejected {reason}` on `stock-reservation-result`.
4. order-service moves the order to **`AWAITING_PAYMENT`** and queues `PaymentRequested {orderNumber, userId, amount}` on `payment-requests`, or, if the stock was rejected, to **`CANCELLED`**.
5. payment-service charges the total through the payment provider, a simulated one that approves every amount up to `PAYMENT_DECLINE_ABOVE` (default 10000.00) and declines larger ones. It records the outcome per order number, so a redelivered request is never charged twice, and replies `PaymentCompleted` or `PaymentFailed {reason}` on `payment-results`.
6. order-service moves the order to **`CONFIRMED`**, or to **`CANCELLED`** ("Payment declined"). A declined payment is the **compensating step** of the saga: order-service also queues `OrderCancelled` on `order-events`, and inventory-service puts the reserved stock back, exactly as for a customer's cancellation.
7. Whenever an order ends up `CONFIRMED` or `CANCELLED`, order-service queues `OrderStatusChanged` on `order-status`, and notification-service emails the customer (see [Emails](#emails)).

Each transition happens only from the expected state (`PENDING` → `AWAITING_PAYMENT` → `CONFIRMED`), so duplicate or late replies are harmless. Clients poll `GET /api/order/{orderNumber}`. Every message goes through the outbox, so the whole saga survives a Kafka outage, and it is one trace in Zipkin from the gateway to the email.

The pre-check is only advisory. The reservation in step 3 is what prevents overselling: of several concurrent orders for the last unit, exactly one is confirmed.

**Checkout.** `POST /api/order/checkout` orders everything in the caller's cart. order-service reads the cart from cart-service, passing on the user's token (so it is always the caller's own cart), and places the order exactly as above. It does not empty the cart itself. Its `OrderPlaced` event has `fromCart: true`, and cart-service, which consumes `order-events`, then removes the ordered quantities from that user's cart. Items added in the meantime stay. Each order number is recorded, so a redelivered event changes nothing. Because the event goes through the outbox, the cart is emptied if and only if the order was stored. A failed checkout (empty cart → 400, unknown product → 400, not enough stock → 409) leaves the cart as it was. The cart is emptied a moment after the 201, not within the same request.

**Cancellation.** `POST /api/order/{orderNumber}/cancel` lets the owner cancel any order that is not cancelled yet. order-service locks the order row (as the saga replies do, so they cannot overwrite each other), marks it `CANCELLED` ("Cancelled by customer") and queues `OrderCancelled {orderNumber, items}` on `order-events`. Placement and cancellation share that topic and key, so inventory-service always handles them in that order. It puts back the reserved stock and marks the reservation `RELEASED`, so a redelivered cancellation changes nothing. For a reservation that was rejected, there is nothing to put back. A saga reply that arrives after the cancellation finds the order in the wrong state and is ignored.

payment-service consumes `order-events` too and refunds a captured payment (`REFUNDED`, once). A payment request and a cancellation travel on different topics, so they can arrive in either order. Both lock the order's payment row, and a cancellation that comes first leaves a `CANCELLED` record, so the late request is refused instead of charged.

### Events: transactional outbox

product-, order-, inventory- and payment-service never call Kafka from a business transaction. They write the message to an `outbox_event` table **in the same transaction** as the change it announces, so the message exists if and only if the change committed. A relay in each service (`OutboxRelay`, every 250 ms by default, `OUTBOX_POLL_INTERVAL_MS`) sends the rows in id order and deletes each one once Kafka has acknowledged it. If Kafka is down, nothing is lost: orders are still accepted, stay `PENDING`, and are confirmed once Kafka is back. A failed send stops the batch, so later messages for the same key never overtake it.

Delivery is at least once (a crash between the send and the delete sends a message again), and every consumer is idempotent. All messages are keyed, product events by SKU and order messages by order number, which keeps the events for one entity in order. The wire format is a JSON body plus a logical type id (`orderPlaced`, `stockReserved`, ...) in the `__TypeId__` header, which each consumer maps to its own class.

### Emails

notification-service sends the customer a plain-text email when their order is confirmed (lines and total) or cancelled (with the reason; "If you were charged, the payment is refunded"). The address is the `email` claim of the token the order was placed with, stored with the order. Orders placed before that column existed get no emails.

- **Under Compose** the mail server is [Mailpit](https://mailpit.axllent.org), which catches every message and shows it in a web inbox at http://localhost:8025 (on `127.0.0.1` only). Nothing reaches real addresses. Point `MAIL_HOST` / `MAIL_PORT` (and `MAIL_USERNAME` / `MAIL_PASSWORD`) at a real SMTP server to deliver them.
- **Once per order and status:** a row per email is written (and flushed against a unique key) before sending, in one transaction. A redelivered event finds the row and sends nothing. A crash between sending and committing sends the email again (at least once).
- **Mail server down:** the send fails, the row is rolled back, and the message is retried every 5 s for a minute (`NOTIFICATION_RETRY_INTERVAL_MS`, `NOTIFICATION_RETRIES`), then logged and skipped.

### Caching the catalogue

product-service keeps catalogue reads in memory (Caffeine, `CacheConfig`), because they far outnumber changes: order- and cart-service look up prices on every request.

| Cache | Key | Serves |
|---|---|---|
| `products` | id | `GET /api/products/{id}` |
| `productPages` | page, size, sort | `GET /api/products` |
| `productsBySku` | SKU (any case) | `GET /api/products/prices` (only uncached SKUs are queried), `/validate` |

- **Never stale on one instance:** updating or deleting a product empties its entries, and creating one empties the pages. The cache manager is transaction-aware, so this happens after the commit and a concurrent read cannot put the old value back. Unknown SKUs are not cached, so a new product is found at once.
- **Several instances:** each has its own cache, so a change made through one instance can take up to the TTL (`PRODUCT_CACHE_TTL`, default 60 s) to reach the others. A shared cache (Redis) would close that gap if product-service were scaled out.
- **Order prices** are still taken from product-service on every order. Nothing caches them outside product-service.
- Hit ratio per cache: the Grafana dashboard, or `cache_gets_total{result="hit"|"miss"}` in Prometheus.

## Quick start (Docker)

Requires Docker with Compose v2 and about 4 GB of free RAM.

```bash
cp .env.example .env      # then fill in JWT_SECRET, the *_DB_PASSWORD values and ADMIN_EMAIL / ADMIN_PASSWORD
docker compose up -d --build --wait
scripts/e2e-smoke.sh      # optional: end-to-end test of the whole system (needs curl + python3)
```

The API is then at `http://localhost:8080` (change it with `GATEWAY_PORT`), and the shop's emails at http://localhost:8025. The first build downloads the Maven dependencies, and a cold start takes a few minutes while ten JVMs boot. `--wait` returns once every container reports healthy.

| | |
|---|---|
| Images | One multi-stage [`Dockerfile`](Dockerfile) for all services (`--build-arg SERVICE=<module>`). It builds with the JDK and a cached Maven repository, then runs on `eclipse-temurin:21-jre-alpine` as a non-root user, from a layered jar. The heap is 75 % of the container limit |
| Network | Only `api-gateway` publishes a port to the network. Everything else (services, Eureka, the Config Server, MySQL, Kafka) is on the `backend` network, which is `internal`: unreachable from the host and without internet access. The observability UIs (Zipkin, and with `--profile monitoring` Prometheus and Grafana) and Mailpit's inbox are published on `127.0.0.1` only |
| MySQL | One container, with data in the `mysql-data` volume. The one-shot `mysql-init` container runs [a script](docker/mysql/init/01-databases.sh) on every `up` that creates the seven databases, each with its own user that can access only that database. It is idempotent, so a service added later gets its database on an existing volume too |
| Kafka | Single node in KRaft mode (no ZooKeeper) |
| Mail | Mailpit catches every email (see [Emails](#emails)) |
| Startup order | `depends_on` with health checks (`/actuator/health`): MySQL → `mysql-init`, Kafka, Mailpit, Eureka, Config Server → services → gateway |
| Memory | 512 MB per service (Eureka and the Config Server 384 MB), 1 GB each for Kafka and MySQL, 384 MB for Zipkin, 128 MB for Mailpit. About 4.6 GB in use once running; the monitoring profile adds about 200 MB |

```bash
docker compose logs -f order-service       # follow one service
docker compose down                        # stop (keeps the data volume)
docker compose down -v                     # stop and delete all data
```

`mysql-init` creates missing databases and users but never changes an existing user's password. If you change the DB passwords later, run `docker compose down -v`.

## Observability

Every request gets a **trace** that follows it through the gateway, the services, their Feign calls and Kafka, including the outbox. **Metrics** for all services go to Prometheus and a Grafana dashboard.

```bash
docker compose --profile monitoring up -d --wait   # Zipkin always runs; this adds Prometheus + Grafana
```

| UI | URL | What it shows |
|---|---|---|
| Zipkin | http://localhost:9411 | One trace per request. Placing an order shows the gateway, order-service's calls to product- and inventory-service, then every saga step through the outbox and Kafka: the stock reservation, the payment, the confirmation and the email |
| Grafana | http://localhost:3001 | Dashboard "E-commerce microservices": requests per second, p95 latency, 4xx/5xx, orders per minute (placed/confirmed/rejected/declined/cancelled), outbox backlog, open circuit breakers, JVM heap. Anonymous visitors can view; `admin` / `GRAFANA_ADMIN_PASSWORD` (default `admin`) can edit |
| Prometheus | http://localhost:9090 | Raw metrics, scraped every 15 s from each service's `/actuator/prometheus` |

All three are published on `127.0.0.1` only.

- **Finding a request:** every gateway response has an `X-Trace-Id` header (browsers can read it too). Search Zipkin for that id. The same id is in every log line the request caused, in every service: `[order-service] [...] [6b0eb293c5e84c0374277f0f23943014-6eafe7eb9a0868b2]`, so `docker compose logs | grep <trace-id>` shows the whole story.
- **Across Kafka and the outbox:** each outbox row stores the W3C `traceparent` of the transaction that wrote it. The relay sends the message in a span of that trace, and Kafka's observation passes the context on in the message headers. So the trace continues even when the message waited in the outbox (e.g. while Kafka was down).
- **Left out on purpose:** Docker health checks and Prometheus scrapes (actuator), the outbox relay's polling every 250 ms, and Spring Security's per-filter spans. They would bury the useful traces.
- **Metrics of our own:** `orders_total{event}`, `payments_total{result}`, `notifications_total{status}`, `outbox_pending` and `outbox_send_failures_total` (per service), in addition to the standard HTTP, JVM, Resilience4j and Kafka metrics. Every metric has an `application` label.
- **The gateway's actuator** (health, metrics) is on port 8090, which Compose does not publish. The public port 8080 serves only the API.
- **Settings:** `TRACING_SAMPLING_PROBABILITY` (default `1.0`: every request is traced; lower it under real load), `TRACING_EXPORT_ENABLED=false` (trace ids in logs, nothing sent to Zipkin), `ZIPKIN_ENDPOINT`. Zipkin keeps spans in memory (the last 100,000), so they are gone after a restart.

## Prerequisites (without Docker)

- JDK 21
- MySQL 8 (the databases are created automatically on first start)
- Kafka on `localhost:9092`

There's no need to install Maven: use the bundled `./mvnw` (or `mvnw.cmd` on Windows).

## Configuration

**Where the settings live.** Every service except Eureka gets its configuration from the **Config Server** at startup. The files are in [`config-repo/`](config-repo): `application.yml` holds what all services share (database and JPA defaults, Kafka serialisation and tracing, observability, Eureka, the JWT secret's placeholder), and `<service>.yml` holds one service's own settings (its database, consumer group and event types, routes for the gateway, ...), winning over the shared file. A service's own `src/main/resources/application.yml` only names the service, sets its port and points at the Config Server (`CONFIG_SERVER_URL`).

- **Secrets never go through it.** The files contain placeholders such as `${JWT_SECRET}` and `${DB_PASSWORD:}`, and the Config Server serves them unresolved. Each service fills them in from its own environment, so the variables below still work exactly as before, per service.
- **Changing a setting:** edit the file in `config-repo/` and restart the services that use it (`docker compose restart order-service`). Under Compose the folder is mounted into the Config Server, so it needs no rebuild or restart itself. Running services are not refreshed live.
- **The server is required:** a service that cannot reach it refuses to start (Compose starts the Config Server first). The server uses Spring Cloud Config's `native` backend (plain files instead of a Git repository), on the internal network only.
- **Tests** don't use the server: each module's test `application.yml` loads the same `config-repo/` files directly, so the tests run against the real shared configuration.

Copy `.env.example` to `.env` and set `JWT_SECRET` (e.g. `openssl rand -base64 64`). `.env` is git-ignored and never copied into images. Docker Compose reads it for variable substitution. Services started with `java -jar` load it themselves when run from the repo root or a service folder, and real environment variables override it.

| Variable | Default | Used by |
|---|---|---|
| `JWT_SECRET` | **required**, ≥ 32 bytes | auth-service (signs), api-gateway and every service with an API (verify) |
| `JWT_EXPIRATION` | `PT1H` | auth-service |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | *(unset)* | auth-service: creates an ADMIN account at startup if it doesn't exist |
| `LOGIN_MAX_ATTEMPTS` / `LOGIN_LOCK_DURATION` | `5` / `PT15M` | auth-service brute-force lockout |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:3000,http://localhost:5173` | api-gateway |
| `CONFIG_SERVER_URL` | `http://localhost:8888` | every service except Eureka |
| `CONFIG_REPO` | `file:./config-repo/,file:../config-repo/` | config-server: where the files are (Compose: `file:/config-repo/`) |
| `EUREKA_URL` | `http://localhost:8761/eureka/` | all clients |
| `DB_HOST` / `DB_PORT` | `localhost` / `3306` | services with a DB |
| `DB_USERNAME` / `DB_PASSWORD` | `root` / *(empty)* | services with a DB |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | product, inventory, order, cart, payment, notification |
| `PAYMENT_DECLINE_ABOVE` | `10000.00` | payment-service: the simulated provider declines larger amounts |
| `MAIL_HOST` / `MAIL_PORT` | `localhost` / `1025` (Compose: Mailpit) | notification-service |
| `MAIL_USERNAME` / `MAIL_PASSWORD` | *(empty)* | notification-service |
| `MAIL_FROM` | `orders@shop.example` | notification-service |
| `SERVER_PORT` | see table above | all |
| `SHOW_SQL` | `false` | services with a DB |
| `MYSQL_ROOT_PASSWORD`, `AUTH_DB_PASSWORD`, `PRODUCT_DB_PASSWORD`, `INVENTORY_DB_PASSWORD`, `CART_DB_PASSWORD`, `ORDER_DB_PASSWORD`, `PAYMENT_DB_PASSWORD`, `NOTIFICATION_DB_PASSWORD` | **required** for Compose | docker-compose.yml (MySQL users) |
| `GATEWAY_PORT` / `MAILPIT_PORT` | `8080` / `8025` | docker-compose.yml |

## Security model

- **Authentication at the gateway.** Every route except the public ones needs `Authorization: Bearer <jwt>`. The gateway verifies the signature and expiry, then forwards `X-User-Id`, `X-User-Email` and `X-User-Role` to the service. It always removes any `X-User-*` headers the client sent, so they can't be spoofed.
- **And again in every service (defence in depth).** product-, inventory-, cart-, order- and payment-service verify the token themselves, with the same `JWT_SECRET` (`JwtAuthenticationFilter`). They take `X-User-*` from the token's claims, whatever the request carried, and enforce the ADMIN rules again. So a request that reaches a service without passing the gateway (a misconfigured network, another compromised container) cannot act as any user. It gets 401, or 403 for a customer token on an admin endpoint. When order-service calls inventory-service, it forwards the user's token. auth-service already authenticates every request with its own Spring Security filter.
- **Public:** `POST /api/users/register`, `POST /api/users/login`, `GET /api/products/**`.
- **Admin only:** writes to `/api/products/**` and `/api/inventory/**`. Registration always creates `CUSTOMER` accounts. The first admin comes from `ADMIN_EMAIL` / `ADMIN_PASSWORD`.
- **Per-user data:** cart, order and payment use the user id from the verified token, so a user can only see their own cart, orders and payments.
- **Server-side prices:** order-service fetches prices from product-service and ignores any price the client sends.
- **Login protection:** 5 failed attempts lock an account for 15 minutes (HTTP 429). Passwords must be 8–72 characters and are hashed with BCrypt.
- **Not exposed:** the gateway exposes only the explicit routes (discovery auto-routes are off) and rejects path-traversal attempts.
- **Network isolation:** with Docker Compose only the gateway is published, and the rest runs on an internal network. This is a second layer now that every service checks the token itself. With `java -jar` the services' ports are open on the host, but they still need a valid token.
- **Least-privilege databases:** under Compose, each service connects with its own MySQL user, limited to its own database.

## Tests and CI

```bash
./mvnw verify          # all modules; needs Docker (Testcontainers starts MySQL and Kafka)
scripts/e2e-smoke.sh   # end-to-end, against a running stack
```

Coverage reports: `<module>/target/site/jacoco/index.html`.

GitHub Actions ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)) runs on every pull request and every push to `main`:

| Job | What it does |
|---|---|
| Build and test | `./mvnw verify` with Testcontainers; uploads test and coverage reports |
| Docker images, end-to-end test, image scan | Builds all images, starts the Compose stack, runs `scripts/e2e-smoke.sh`, and scans every image with Trivy (fails on fixable CRITICAL CVEs; exceptions in [`.trivyignore`](.trivyignore)) |
| Secret scan | gitleaks over the full git history |

Also: CodeQL ([`.github/workflows/codeql.yml`](.github/workflows/codeql.yml), on pushes and PRs and weekly) and Dependabot ([`.github/dependabot.yml`](.github/dependabot.yml): Maven, Docker, Actions). There is no CD: the project is not deployed anywhere.

## Build and run without Docker

```bash
# build everything (from the repository root)
./mvnw package -DskipTests

# run, in this order: eureka and the config server first, gateway last
java -jar eureka-server/target/eureka-server-0.0.1-SNAPSHOT.jar
java -jar config-server/target/config-server-0.0.1-SNAPSHOT.jar      # from the repo root (finds config-repo/)
java -jar auth-service/target/auth-service-0.0.1-SNAPSHOT.jar
java -jar product-service/target/product-service-0.0.1-SNAPSHOT.jar
java -jar inventory-service/target/inventory-service-0.0.1-SNAPSHOT.jar
java -jar cart-service/target/cart-service-0.0.1-SNAPSHOT.jar
java -jar order-service/target/order-service-0.0.1-SNAPSHOT.jar
java -jar payment-service/target/payment-service-0.0.1-SNAPSHOT.jar
java -jar notification-service/target/notification-service-0.0.1-SNAPSHOT.jar   # needs an SMTP server (MAIL_HOST)
java -jar api-gateway/target/api-gateway-0.0.1-SNAPSHOT.jar

# or run a single service from source
./mvnw -pl product-service spring-boot:run
```

After startup, allow about 30 seconds for the services to register with Eureka before calling the gateway. The Eureka dashboard is at http://localhost:8761.

## API (through the gateway, `http://localhost:8080`)

**Interactive docs: http://localhost:8080/swagger-ui.html**. That is Swagger UI with every service's OpenAPI description (pick one top right). Log in with `POST /api/users/login`, paste the token under **Authorize**, and "Try it out" sends real requests through the gateway.

- Each service generates its description with springdoc at `/v3/api-docs`. The gateway serves it publicly as `/api-docs/<service>` (e.g. `/api-docs/order-service`), for reading only.
- Endpoints are grouped and summarised (`@Tag`, `@Operation`), with their error statuses. Public endpoints carry no security requirement; all others need the bearer token.
- The `X-User-*` headers do not appear: the gateway sets them from the verified token and drops any a client sends.

Auth column: 🌐 public · 🔑 any logged-in user · 👑 ADMIN

| Method | Path | Auth | Description |
|---|---|---|---|
| POST | `/api/users/register` | 🌐 | Register `{name, email, password}` → 201 |
| POST | `/api/users/login` | 🌐 | Login `{email, password}` → `{token, tokenType, expiresIn}` |
| GET | `/api/users/me` | 🔑 | Current user `{id, name, email, role}` |
| GET | `/api/products?page=0&size=20&sort=name,asc` | 🌐 | List products, one page at a time → `{content, page, size, totalElements, totalPages}`. `page` starts at 0; `size` 1–100 (default 20); `sort` is `id` (default), `name` or `price`, optionally `,asc`/`,desc` |
| GET | `/api/products/{id}` | 🌐 | Get one product (404 if missing) |
| GET | `/api/products/validate?skuCode=` | 🌐 | Does the SKU exist? |
| GET | `/api/products/prices?skuCode=a&skuCode=b` | 🌐 | Prices by SKU |
| POST | `/api/products` | 👑 | Create `{name, description?, price, skuCode, initialStock?}` → 201 (409 on duplicate SKU). `initialStock` goes to inventory |
| PUT | `/api/products/{id}` | 👑 | Update `{name, description?, price}` (the SKU is immutable) |
| DELETE | `/api/products/{id}` | 👑 | Delete → 204; inventory row removed via Kafka |
| GET | `/api/inventory?skuCode=a&skuCode=b` | 🔑 | Batch stock `[{skuCode, inStock, quantity}]` (unknown SKU → quantity 0) |
| GET | `/api/inventory/{skuCode}` | 🔑 | Stock of one SKU (404 if unknown) |
| PUT | `/api/inventory/{skuCode}` | 👑 | Set stock level `{quantity}` |
| POST | `/api/cart/add?skuCode=&quantity=` | 🔑 | Add item to *my* cart. Same SKU again increases the quantity (max 100 per SKU; 404 unknown product) |
| POST | `/api/cart/items` | 🔑 | Add several items at once: `{"items":[{"skuCode":"A","quantity":2}, ...]}` (max 50 lines). All or nothing; same SKU lines are summed; one product-service call checks every SKU (404 lists the unknown ones) |
| GET | `/api/cart` | 🔑 | *My* cart `{userId, items:[{skuCode, quantity}]}` (empty if none) |
| DELETE | `/api/cart/remove?skuCode=` | 🔑 | Remove item → 204 (idempotent) |
| POST | `/api/order` | 🔑 | Place order `{orderLineItemsDtoList:[{skuCode, quantity}]}` → 201 `{orderNumber, status: PENDING, totalAmount, items…}`. 400 unknown SKU, 409 insufficient stock. The outcome is also emailed |
| POST | `/api/order/checkout` | 🔑 | Order everything in *my* cart → 201 like `POST /api/order`; the ordered items leave the cart a moment later. 400 empty cart (or more than 50 products), 409 insufficient stock |
| GET | `/api/order` | 🔑 | *My* orders, newest first |
| GET | `/api/order/{orderNumber}` | 🔑 | One of *my* orders: `status` is `PENDING`, `AWAITING_PAYMENT`, `CONFIRMED` (paid) or `CANCELLED` (+ `statusReason`) |
| POST | `/api/order/{orderNumber}/cancel` | 🔑 | Cancel one of *my* orders that is not cancelled yet → 200 with status `CANCELLED`; the reserved stock goes back to inventory and a captured payment is refunded. 404 someone else's order, 409 already cancelled |
| GET | `/api/payments/{orderNumber}` | 🔑 | The payment for one of *my* orders `{orderNumber, amount, status, reason, createdAt, updatedAt}`: `CAPTURED`, `DECLINED` or `REFUNDED`. 404 before the payment is requested, and for someone else's order |

**Errors** use [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem details (`application/problem+json`): `{type, title, status, detail, instance}`. Validation failures add `errors: {field: message}`. The gateway answers in the same format for the errors it produces itself (401/403, a path with no route, a service with no running instance or a refused connection → 503, its response timeout → 504), with a fixed `detail` text that never names internal hosts or services. Status codes: 400 invalid input · 401/403 at the gateway · 404 not found · 409 conflict (duplicate, out of stock) · 503 a downstream service is unavailable (failed, timed out, or its circuit breaker is open) · 504 the gateway's 10 s response timeout · 500 unexpected (no stack traces). Prices are `BigDecimal` (2 decimals) end to end.

**SKUs** contain only letters, digits, `.`, `_` and `-` (anything else is a 400) and are matched without regard to case, as MySQL's collation does: `sku-1` and `SKU-1` are the same product, and a second product differing only in case is a 409. The product's own spelling is canonical: cart lines, orders and stock answers always use it, whatever spelling the request used.

### Example flow

```bash
G=http://localhost:8080; J='Content-Type: application/json'

# admin (from ADMIN_EMAIL / ADMIN_PASSWORD) creates a product
ADMIN=$(curl -s -H "$J" -d '{"email":"admin@example.com","password":"<ADMIN_PASSWORD>"}' $G/api/users/login | sed -E 's/.*"token":"([^"]+)".*/\1/')
curl -H "$J" -H "Authorization: Bearer $ADMIN" $G/api/products \
     -d '{"name":"Phone","description":"Smartphone","price":499.00,"initialStock":5,"skuCode":"SKU-PHONE"}'

# customer registers, logs in, shops
curl -H "$J" $G/api/users/register -d '{"name":"Alice","email":"alice@example.com","password":"Passw0rd!"}'
TOKEN=$(curl -s -H "$J" -d '{"email":"alice@example.com","password":"Passw0rd!"}' $G/api/users/login | sed -E 's/.*"token":"([^"]+)".*/\1/')
A="Authorization: Bearer $TOKEN"
curl -H "$A" "$G/api/inventory?skuCode=SKU-PHONE"              # inventory created via Kafka
curl -X POST -H "$A" "$G/api/cart/add?skuCode=SKU-PHONE&quantity=2"
curl -H "$J" -H "$A" $G/api/order -d '{"orderLineItemsDtoList":[{"skuCode":"SKU-PHONE","quantity":2}]}'
curl -H "$A" $G/api/order                                       # my orders: PENDING, then CONFIRMED a moment later
curl -H "$A" "$G/api/inventory/SKU-PHONE"                       # stock reduced 5 -> 3
curl -H "$A" "$G/api/payments/<orderNumber>"                    # CAPTURED 998.00
# and the confirmation email is in Mailpit: http://localhost:8025
```

## Known limitations

Deliberate limits of a development stack, not open work:

- **Not deployed.** CI builds, tests and scans everything, but there is no continuous deployment (see [PLAN.md](PLAN.md)).
- **Single nodes.** One Kafka broker, one MySQL server, one Eureka server and one Config Server, each without replicas. Losing one stops the parts of the system that depend on it until it is back.
- **Simulated payments.** payment-service approves every amount up to `PAYMENT_DECLINE_ABOVE` and declines larger ones; no real payment provider is connected.
- **Emails stay local.** Under Compose they go to Mailpit, not to real addresses.
- **Configuration changes need a restart.** Services read `config-repo/` at startup; there is no live refresh.
- **Traces are in memory.** Zipkin keeps the last 100,000 spans and loses them on restart.

## Database schema

Each service owns its schema as [Flyway](https://documentation.red-gate.com/fd) migrations in `src/main/resources/db/migration` (`V1__create_schema.sql`, `V2__...`). They run on startup. Hibernate only validates (`ddl-auto: validate`): a service whose entities don't match its tables refuses to start.

- **Changing the schema:** add a new file with the next version (e.g. `V6__add_order_notes.sql` in order-service) next to the entity change. Never edit a migration that has been released: Flyway checks their checksums and stops on a change.
- **Databases from before Flyway** (created by Hibernate's `ddl-auto: update`) have the tables but no history. They are recorded as version 1 on first start and get only the later migrations (`baseline-on-migrate`). No need to drop them.

## Tech stack

Java 21 · Spring Boot 4.2 · Spring Cloud Gateway (WebFlux) · Netflix Eureka · Spring Cloud Config · OpenFeign · Spring Data JPA · MySQL · Apache Kafka · Spring Security · JJWT · Spring Mail · Mailpit · Micrometer (Brave tracing, Prometheus) · Zipkin · Grafana · springdoc-openapi · Caffeine · Lombok · Maven
