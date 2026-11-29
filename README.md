# Supply Chain Management Platform – Spring Boot Microservices

An enterprise-style supply chain platform: catalogue & suppliers, inventory, multi-warehouse stock and
transfers, customer orders, procurement (purchase orders with approval and goods receipt), shipments and
tracking, invoicing and payments, stock recommendations and notifications. It is built from Spring Boot
microservices behind an API gateway, uses JWT authentication with role-based access control, and
connects services through Kafka events. The frontend is React.

> Binding contract for every service (ports, roles, topics, event schemas, REST endpoints):
> **[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)**. Postman collections: **[postman/](postman/README.md)**.

## Architecture

```
                         ┌──────────────────────────────┐
  React (Vite) :3000 ──► │  API Gateway :8080           │  JWT validation, routing (lb://), CORS,
                         │  Spring Cloud Gateway        │  rate limit on auth, circuit breakers,
                         └──────────────┬───────────────┘  correlation ids / access log
                                        │ (Eureka :8761 service discovery)
   ┌──────────┬──────────┬──────────┬───┴──────┬───────────┬──────────┬──────────┬──────────┬──────────┐
   ▼          ▼          ▼          ▼          ▼           ▼          ▼          ▼          ▼          ▼
 user      product   inventory    order   recommend.  procurement warehouse  shipment   billing  notification
 :8085      :8081      :8082      :8083     :8084        :8086      :8087      :8088      :8089     :8090
   │          │          │          │                     │          │          │          │          │
   └──────────┴──── MySQL (one schema per service) ───────┴──────────┴──────────┴──────────┴──────────┘
              └────────────── Kafka: product / inventory / order / procurement / warehouse / shipment / billing events
```

| Service | Responsibility |
|---|---|
| **api-gateway** | Single entry point `/api/**`, validates JWTs, strips spoofed identity headers, CORS, auth rate limiting, circuit breakers with JSON fallbacks |
| **user-service** | Sign-up/login (BCrypt + JWT), user administration, roles, bootstrap admin, optional seed file |
| **product-service** | Products and suppliers (validation, partial updates, referential checks), product events |
| **inventory-service** | Stock ledger with row locking, restock/reduce/release/adjust, transaction history, sales rate, low-stock/out-of-stock events |
| **order-service** | Order lifecycle with stock reservation and compensation, customer ownership, follows shipment events |
| **recommendation-service** | Restock recommendations (urgency, days to stock-out, quantity), top products, recent alerts |
| **procurement-service** | Purchase orders: draft → approval (segregation of duties) → send → partial/full receipt (restocks inventory); automatic replenishment POs on low stock |
| **warehouse-service** | Warehouses, per-location stock and bins, capacity/utilization, inter-warehouse transfers |
| **shipment-service** | Shipments created from confirmed orders, carrier/agent assignment, status state machine with tracking history |
| **billing-service** | Sales invoices (from orders) and purchase invoices (from received POs), tax, payments, overdue detection, summary |
| **notification-service** | In-app/email/SMS notifications for every domain event, per user and per role |
| **scm-common** | Shared library: JWT authentication middleware, `@PreAuthorize` rules, uniform JSON errors, Feign token propagation, Kafka publisher/consumer setup |

### Security model

* `POST /api/auth/login` returns a signed JWT (HS256, 1 h) carrying the user's role. Passwords are BCrypt
  hashes; after 5 consecutive failed logins an account is locked for 5 minutes (429).
* **Two layers of checks:** the gateway rejects missing or invalid tokens, and **every service validates the
  token again** through the `scm-common` filter. Each endpoint is guarded with `@PreAuthorize`, so a request
  that reaches a service port directly still needs a valid token and role.
* **Only the gateway** adds per-IP login rate limiting, CORS for browsers, URL normalisation checks and the
  refusal of `SERVICE` tokens from outside. That is why `docker-compose.yml` publishes only the frontend (3000)
  and the gateway (8080); MySQL, Kafka, Redis, Eureka and the service ports are bound to `127.0.0.1` for
  debugging. Kafka runs without authentication (keep it on a private network), Redis requires
  `REDIS_PASSWORD`, Eureka requires `EUREKA_USERNAME`/`EUREKA_PASSWORD`, and MySQL's application account
  only has rights on the `scm_*` schemas.
* Roles: `ADMIN, MANAGER, PROCUREMENT_OFFICER, WAREHOUSE_STAFF, DELIVERY_AGENT, FINANCE, SUPPLIER, CUSTOMER`
  (+ `SERVICE` for internal calls). Customers only see their own orders, invoices (sales) and shipments;
  delivery agents only see the shipments assigned to them; supplier accounts see nothing until an
  administrator links them to a supplier record (`supplierId`), then only that supplier's purchase orders and
  purchase invoices. Usernames starting with `SUP-` are reserved, and staff can only place orders for existing
  customer accounts.
* Service-to-service calls forward the user's token. System operations (for example stock reservation for a
  customer's order) use a short-lived `SERVICE` token whose audience is the target service; it is rejected by
  any other service and by the gateway.
* Purchase orders follow segregation of duties: nobody (except ADMIN) approves a PO they created, edited or
  submitted.

### Event flows (Kafka)

* Order **confirmed** → shipment-service creates a shipment and billing-service creates a sales invoice.
* Shipment **dispatched** → shipment-service first moves the order to SHIPPED synchronously (so a cancelled
  order can never be dispatched and a dispatched order can no longer be cancelled); **delivered** →
  order-service moves the order to DELIVERED (event).
* Inventory **low stock / out of stock** → procurement-service drafts a replenishment PO, recommendation-service
  records an alert, and notification-service notifies managers and procurement.
* PO **received** → billing-service creates a purchase invoice.
* Product **deleted** → inventory-service removes the stock record.
* Every event → notification-service.

Events are published only after the database transaction commits, and every consumer is idempotent.
Stock changes made by other services carry an `operationId`: a retried call is applied once, and when the
outcome of a call is unknown (timeout) the caller voids the whole attempt, so stock can neither leak nor be
double-counted.

## Configuration (read first)

All configuration lives in **one `.env` file** in the project root (template: `.env.example`, the real file is
git-ignored). Nothing secret is hardcoded: `JWT_SECRET`, `DB_USERNAME`/`DB_PASSWORD`, `EUREKA_USERNAME`/
`EUREKA_PASSWORD`, `ADMIN_USERNAME`/`ADMIN_EMAIL`/`ADMIN_PASSWORD`, `MYSQL_ROOT_PASSWORD` and `REDIS_PASSWORD`
have no defaults, and a service (or `docker compose`) refuses to start with a message naming the missing value.

```bash
cp .env.example .env    # then edit the values
```

* `docker compose` reads `.env` automatically.
* Services started with `java -jar` or `mvn spring-boot:run` read it too: each `application.properties` imports
  `.env` from the working directory or up to two levels above it. Real environment variables win over the file.
* No user data is built into the code. user-service creates only the bootstrap admin (`ADMIN_*`). To create
  demo accounts as well, point `SEED_USERS_FILE` at a JSON file such as `infra/seed/demo-users.json`
  (`/seed/demo-users.json` inside docker), whose accounts are `manager`, `procurement`, `warehouse`, `delivery`,
  `finance`, `supplier` and `customer` with password `<Name>@123`.

## Debugging

* Every request gets an `X-Request-Id` at the gateway. All services put it in every log line
  (`INFO [<requestId>] ...`), forward it on service-to-service calls, return it as a response header and include it
  as `requestId` in every JSON error body. The UI shows it as `(ref …)` on server errors: search the service
  logs for that id to find the cause.
* While Kafka is down, the Kafka clients retry with a backoff of 1 s growing to 30 s instead of logging a
  reconnect attempt every few milliseconds.

## Quick start (Docker – everything)

```bash
cp .env.example .env    # fill in the secrets first
docker compose up -d --build
```

| URL | |
|---|---|
| http://localhost:3000 | React app (log in as `ADMIN_USERNAME` / `ADMIN_PASSWORD`) |
| http://localhost:8080 | API gateway |
| http://127.0.0.1:8761 | Eureka dashboard (`EUREKA_USERNAME` / `EUREKA_PASSWORD`, loopback only) |

Other settings in `.env`: `SEED_USERS_FILE`, `CORS_ALLOWED_ORIGINS` (the browser origins of the UI, e.g.
`https://scm.example.com`), `AUTH_RATE_LIMIT_PER_MINUTE`, `CACHE_TYPE`.

* The MySQL variables only take effect when the `mysql-data` volume is first created
  (`infra/mysql/init/01-scm-databases.sh` then creates the schemas and grants the application account rights
  on `scm_*` only). To change them later use `ALTER USER`, or recreate the volume with `docker compose down -v`.
* The frontend container (nginx) has the fixed address `SCM_FRONTEND_IP` (default `172.28.0.10` in the
  `SCM_SUBNET` network); the gateway trusts `X-Real-IP` / `X-Forwarded-For` only from that address
  (`AUTH_RATE_LIMIT_TRUSTED_PROXIES`), so login rate limits apply per real client. Change both if
  `172.28.0.0/24` collides with a network on your host.

## Local development

Prerequisites: JDK 17+, Maven 3.9+ (or the wrapper), Node 18+, Docker (for MySQL/Kafka/Redis), bash (any
version, including the macOS default) for the helper scripts.

```bash
# 1. infrastructure
docker compose up -d mysql kafka redis

# 2. build everything (shared library first – the reactor handles the order)
cd Supply-Chain-Management-With-Springboot-main
mvn clean package -DskipTests

# 3a. start everything in the background (logs + pids in ./.run, stop with scripts/stop-all.sh)
cd .. && scripts/start-all.sh && cd Supply-Chain-Management-With-Springboot-main

# 3b. ...or start services one by one (each in its own terminal, eureka first, gateway last)
java -jar eureka-server/target/eureka-server-0.0.1-SNAPSHOT.jar
java -jar user-service/target/user-service-0.0.1-SNAPSHOT.jar
java -jar product-service/target/product-service-0.0.1-SNAPSHOT.jar
java -jar inventory-service/target/inventory-service-0.0.1-SNAPSHOT.jar
java -jar order-service/target/order-service-0.0.1-SNAPSHOT.jar
java -jar recommendation-service/target/recommendation-service-0.0.1-SNAPSHOT.jar
java -jar procurement-service/target/procurement-service-0.0.1-SNAPSHOT.jar
java -jar warehouse-service/target/warehouse-service-0.0.1-SNAPSHOT.jar
java -jar shipment-service/target/shipment-service-0.0.1-SNAPSHOT.jar
java -jar billing-service/target/billing-service-0.0.1-SNAPSHOT.jar
java -jar notification-service/target/notification-service-0.0.1-SNAPSHOT.jar
java -jar api-gateway/target/api-gateway-0.0.1-SNAPSHOT.jar

# 4. frontend
cd ../supply-chain-frontend && npm install && npm run dev
```

Settings are read from `.env` or from environment variables (environment variables win):

* required, no default: `JWT_SECRET`, `DB_USERNAME`, `DB_PASSWORD`, `EUREKA_USERNAME`, `EUREKA_PASSWORD`
  (and `ADMIN_USERNAME`, `ADMIN_EMAIL`, `ADMIN_PASSWORD` for user-service);
* addresses, with a default for a local setup: `DB_HOST` (`localhost`), `DB_PORT` (`3306`),
  `KAFKA_BOOTSTRAP_SERVERS` (`localhost:29092`), `EUREKA_HOST` (`localhost`), `EUREKA_PORT` (`8761`), `PORT`
  (each service's own port); `EUREKA_URL` replaces the whole Eureka address if you set it;
* product-service only: `CACHE_TYPE` (`simple` or `redis`), `REDIS_HOST`, `REDIS_PASSWORD`.

Each service creates its own schema (`scm_user`, `scm_product`, …) on first start.

On Windows use `scripts\start-all.ps1` and `scripts\stop-all.ps1` instead of the `.sh` scripts.

### Calling the API

```bash
TOKEN=$(curl -s localhost:8080/api/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"manager","password":"Manager@123"}' | python3 -c 'import sys,json;print(json.load(sys.stdin)["token"])')
curl -H "Authorization: Bearer $TOKEN" localhost:8080/api/products
```

For local testing without user-service, `python3 scripts/dev-token.py <username> <ROLE>` mints a dev token.

### Tests

```bash
cd Supply-Chain-Management-With-Springboot-main && mvn test                       # unit tests of all modules
npx newman@6 run postman/collections/00-SCM-E2E-Flow.postman_collection.json \
  -e postman/environments/SCM-Local.postman_environment.json                     # end-to-end against a running stack
```

## Repository layout

```
docs/ARCHITECTURE.md                     contracts: ports, roles, topics, event schemas, endpoints
postman/                                 Postman collections + environments (see postman/README.md)
scripts/                                 start-all.sh, stop-all.sh, dev-token.py, generate-postman.py
infra/mysql/init/01-scm-databases.sh     schemas + scoped grants for the app DB user (docker compose)
docker-compose.yml                       full stack (infra + services + frontend)
Supply-Chain-Management-With-Springboot-main/
  pom.xml                                parent POM (all modules)
  Dockerfile                             one image recipe for every service (--build-arg MODULE=...)
  scm-common/                            shared security / error / Kafka library
  eureka-server/ api-gateway/ user-service/ product-service/ inventory-service/ order-service/
  recommendation-service/ procurement-service/ warehouse-service/ shipment-service/
  billing-service/ notification-service/
supply-chain-frontend/                   React 18 + Vite app
```

## Author

**Mitanshu**: [@MitanshuDS23](https://github.com/MitanshuDS23) · [Supply-Chain-Management](https://github.com/MitanshuDS23/Supply-Chain-Management)

Open source under the MIT License.
