# E-commerce Microservices

A microservice-based e-commerce backend built with Java 21, Spring Boot 3.5 and Spring Cloud 2025.0.
Each business capability runs as its own service with its own MySQL database (database-per-service).
Clients talk only to the API gateway. Services find each other through Eureka, call each other synchronously with OpenFeign, and publish events to each other asynchronously through Kafka.

> Status: work in progress. See [PLAN.md](PLAN.md) for the improvement roadmap. Security hardening is in Phase 2.

## Architecture

```
                 ┌──────────────┐
  client ──────▶ │ api-gateway  │ :8080
                 └──────┬───────┘
                        │ lb:// (Eureka)
   ┌──────────┬─────────┼───────────┬─────────────┐
   ▼          ▼         ▼           ▼             ▼
 auth      product   inventory    cart          order
 :8081      :8082     :8083       :8085         :8084
              │          ▲  ▲        │ Feign       │ Feign
              │          │  └────────┼─────────────┤ (stock check)
              │          │           └─▶ product   │
              │  Kafka   │  Kafka                  │
              └─product-created     stock-deduct-topic ◀┘

 eureka-server :8761  (service registry)
```

| Service | Port | Database | Responsibility |
|---|---|---|---|
| eureka-server | 8761 | – | Service registry |
| api-gateway | 8080 | – | Single entry point and routing |
| auth-service | 8081 | `ecommerce_auth_db` | Register, login, issue JWT |
| product-service | 8082 | `ecommerce_product_db` | Product catalogue; publishes `product-created` |
| inventory-service | 8083 | `ecommerce_inventory_db` | Stock per SKU; consumes `product-created`, `stock-deduct-topic` |
| order-service | 8084 | `ecommerce_order_db` | Places orders; checks stock; publishes `orderPlacedTopic`, `stock-deduct-topic` |
| cart-service | 8085 | `ecommerce_cart_db` | Shopping cart; validates products |

## Prerequisites

- JDK 21
- MySQL 8 (the databases are created automatically on first start)
- Kafka on `localhost:9092`

There's no need to install Maven: use the bundled `./mvnw` (or `mvnw.cmd` on Windows).

Quick local infrastructure with Docker:

```bash
docker run -d --name mysql -p 3306:3306 -e MYSQL_ROOT_PASSWORD=secret mysql:8.4
docker run -d --name kafka -p 9092:9092 apache/kafka:3.9.1
```

## Configuration

Every setting has a local default and can be overridden with an environment variable:

| Variable | Default | Used by |
|---|---|---|
| `EUREKA_URL` | `http://localhost:8761/eureka/` | all clients |
| `DB_HOST` / `DB_PORT` | `localhost` / `3306` | services with a DB |
| `DB_USERNAME` / `DB_PASSWORD` | `root` / *(empty)* | services with a DB |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | product, inventory, order |
| `JWT_SECRET` | dev placeholder | auth-service, api-gateway |
| `SERVER_PORT` | see table above | all |
| `SHOW_SQL` | `false` | services with a DB |

## Build and run

```bash
# build everything (from the repository root)
./mvnw package -DskipTests

# run, in this order: eureka first, gateway last
java -jar eureka-server/target/eureka-server-0.0.1-SNAPSHOT.jar
java -jar auth-service/target/auth-service-0.0.1-SNAPSHOT.jar
java -jar product-service/target/product-service-0.0.1-SNAPSHOT.jar
java -jar inventory-service/target/inventory-service-0.0.1-SNAPSHOT.jar
java -jar cart-service/target/cart-service-0.0.1-SNAPSHOT.jar
java -jar order-service/target/order-service-0.0.1-SNAPSHOT.jar
java -jar api-gateway/target/api-gateway-0.0.1-SNAPSHOT.jar

# or run a single service from source
./mvnw -pl product-service spring-boot:run
```

After startup, allow about 30 seconds for the services to register with Eureka before calling the gateway. The Eureka dashboard is at http://localhost:8761.

## API (through the gateway, `http://localhost:8080`)

| Method | Path | Description |
|---|---|---|
| POST | `/api/users/register` | Register `{name, email, password}` |
| POST | `/api/users/login` | Login `{email, password}` → `{token}` |
| GET | `/api/products` | List products |
| GET | `/api/products/{id}` | Get one product |
| POST | `/api/products` | Create product `{name, description, price, stock, skuCode}` |
| DELETE | `/api/products/{id}` | Delete product |
| GET | `/api/products/validate?skuCode=` | Does the SKU exist? |
| GET | `/api/inventory?skuCode=a&skuCode=b` | Batch stock check |
| GET | `/api/inventory/{skuCode}` | Single stock check |
| POST | `/api/cart/add?userId=&skuCode=&quantity=` | Add item to cart |
| GET | `/api/cart?userId=` | Get cart |
| DELETE | `/api/cart/remove?userId=&skuCode=` | Remove item |
| POST | `/api/order` | Place order `{orderLineItemsDtoList:[{skuCode, price, quantity}]}` |

### Example flow

```bash
G=http://localhost:8080
curl -X POST $G/api/users/register -H 'Content-Type: application/json' \
     -d '{"name":"Alice","email":"alice@example.com","password":"Passw0rd!"}'
curl -X POST $G/api/users/login -H 'Content-Type: application/json' \
     -d '{"email":"alice@example.com","password":"Passw0rd!"}'
curl -X POST $G/api/products -H 'Content-Type: application/json' \
     -d '{"name":"Phone","description":"Smartphone","price":499.0,"stock":5,"skuCode":"SKU-PHONE"}'
curl "$G/api/inventory?skuCode=SKU-PHONE"            # inventory created via Kafka
curl -X POST "$G/api/cart/add?userId=1&skuCode=SKU-PHONE&quantity=2"
curl -X POST $G/api/order -H 'Content-Type: application/json' \
     -d '{"orderLineItemsDtoList":[{"skuCode":"SKU-PHONE","price":499.0,"quantity":2}]}'
curl "$G/api/inventory/SKU-PHONE"                     # stock reduced 5 -> 3
```

## Known limitations

These are being addressed. See [PLAN.md](PLAN.md):

- JWT is issued, but the gateway doesn't enforce it on routes yet, and cart/order take the user from a request parameter (Phase 2).
- Order prices come from the client (Phase 2).
- Stock is deducted asynchronously, without reservation or compensation (Phase 3).
- Errors are returned as generic 500 responses (Phase 3).
- The `contextLoads` tests need MySQL, Kafka and Eureka to be running (Phase 6).

## Tech stack

Java 21 · Spring Boot 3.5 · Spring Cloud Gateway (WebFlux) · Netflix Eureka · OpenFeign · Spring Data JPA · MySQL · Apache Kafka · Spring Security · JJWT · Lombok · Maven
