# SCM Platform – Architecture & Service Contracts

This is the single source of truth for ports, databases, security rules, Kafka topics/event
schemas and REST contracts. Every service MUST follow it.

## 1. Services

| Service | Port | Database | Base paths (service-local) | Gateway path |
|---|---|---|---|---|
| eureka-server | 8761 | – | – | – |
| api-gateway | 8080 | – | – | `/api/**` |
| user-service | 8085 | `scm_user` | `/api/auth/**`, `/users/**` | `/api/auth/**`, `/api/users/**` |
| product-service | 8081 | `scm_product` | `/products/**`, `/suppliers/**` | `/api/products/**`, `/api/suppliers/**` |
| inventory-service | 8082 | `scm_inventory` | `/inventory/**` | `/api/inventory/**` |
| order-service | 8083 | `scm_order` | `/orders/**` | `/api/orders/**` |
| recommendation-service | 8084 | – (in-memory) | `/recommendations/**` | `/api/recommendations/**` |
| procurement-service | 8086 | `scm_procurement` | `/purchase-orders/**` | `/api/purchase-orders/**` |
| warehouse-service | 8087 | `scm_warehouse` | `/warehouses/**`, `/transfers/**` | `/api/warehouses/**`, `/api/transfers/**` |
| shipment-service | 8088 | `scm_shipment` | `/shipments/**` | `/api/shipments/**` |
| billing-service | 8089 | `scm_billing` | `/invoices/**` | `/api/invoices/**` |
| notification-service | 8090 | `scm_notification` | `/notifications/**` | `/api/notifications/**` |

The gateway rewrites `/api/<x>` → `/<x>` for every route **except** `/api/auth/**` (forwarded unchanged).

Database-per-service (MySQL 8). Each service creates its own schema via `createDatabaseIfNotExist=true`.

## 2. Shared library `scm-common` (depend on it, do not copy it)

```xml
<dependency><groupId>com.example</groupId><artifactId>scm-common</artifactId></dependency>
```

It auto-configures (servlet services):

* **JWT authentication middleware** (`JwtAuthenticationFilter`) + stateless `SecurityFilterChain`:
  every request needs `Authorization: Bearer <jwt>` (scheme case-insensitive) except `/actuator/health/**`,
  `/actuator/info`, `/error` and paths listed in `security.public-paths`. JSON 401 (with
  `WWW-Authenticate: Bearer`) / 403 bodies. CORS for `security.cors.allowed-origins`
  (env `SECURITY_CORS_ALLOWED_ORIGINS`; the gateway strips `Origin` before forwarding, so this only
  matters for direct calls).
* **SERVICE tokens are audience-scoped**: a SERVICE token carries `aud` = the target service's
  `spring.application.name` (the Feign client name) and every service rejects SERVICE tokens addressed to
  another service. The gateway rejects SERVICE tokens outright.
* `@EnableMethodSecurity` → use `@PreAuthorize(Authz.X)` on controller methods
  (`com.example.common.security.Authz`).
* `SecurityUtils.currentUser()/currentUsername()/hasRole()/isPrivileged()`.
* `Paging.of(page, size[, sort[, max]])`: page/size from clients (400 for page < 0, size outside 1..500,
  or an offset overflow). `@ValidDate` (years 1900..9999) for request dates.
* `GlobalExceptionHandler` → throw `ResourceNotFoundException` (404), `BadRequestException` (400),
  `ConflictException` (409), `ForbiddenException` (403), `ServiceUnavailableException` (503) from
  `com.example.common.web`. Bean-validation errors (body and query parameters) → 400 with `fieldErrors`.
  Wrong `Content-Type` → 415; other Spring MVC 4xx keep their status; SQLState 22xxx (value out of range /
  too long) → 400; constraint violations → 409; lock timeouts / optimistic-lock failures → 409 "please retry".
  `FeignException` → propagated 4xx or 503. Unmapped paths → 404 with the same body. Error body:
  `{timestamp,status,error,message,path[,fieldErrors]}`. Encoded slashes (`%2F`) and other non-normalised
  URLs are rejected by the firewall with a JSON 400.
* **Feign**: the caller's JWT is forwarded automatically. For internal system operations use
  `@FeignClient(name = "...", configuration = ServiceAuthFeignConfiguration.class)` which sends a
  short-lived SERVICE token instead (authorize the user in the calling service first). `name` must be the
  target's `spring.application.name` (it becomes the token audience); use `contextId` to distinguish clients.
* **Kafka**: `EventPublisher.publish(topic, key, event)` (after-commit, async, never throws).
  Consumers: plain `@KafkaListener(topics = "${kafka.topic.x}")` with the event class as the method
  parameter – JSON is converted to the parameter type automatically. Do **not** write your own
  Kafka producer/consumer config classes.

Do **not** put `@CrossOrigin` on controllers (CORS is central). Remove Redis starters unless the
service really caches (product-service may use `spring.cache.type=${CACHE_TYPE:simple}`).

### Standard `application.properties`

```properties
spring.application.name=<name>
server.port=${PORT:<port>}
spring.datasource.url=${DB_URL:jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/<db>?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC}
spring.datasource.username=${DB_USERNAME}
spring.datasource.password=${DB_PASSWORD}
spring.jpa.hibernate.ddl-auto=update
spring.jpa.open-in-view=false
spring.jpa.show-sql=false
eureka.client.service-url.defaultZone=${EUREKA_URL:http://${EUREKA_USERNAME}:${EUREKA_PASSWORD}@${EUREKA_HOST:localhost}:${EUREKA_PORT:8761}/eureka/}
eureka.instance.prefer-ip-address=true
spring.kafka.bootstrap-servers=${KAFKA_BOOTSTRAP_SERVERS:localhost:29092}
spring.kafka.consumer.group-id=<name>-group
security.jwt.secret=${JWT_SECRET}
security.jwt.expiration-ms=${JWT_EXPIRATION_MS:3600000}
management.endpoints.web.exposure.include=health,info
kafka.topic.<x>=<x>-events      # one line per topic used
```

Every service also depends on `spring-boot-starter-actuator`, `spring-boot-starter-validation`,
`spring-cloud-starter-netflix-eureka-client` (+ `spring-cloud-starter-openfeign` if it calls
others, + `spring-kafka` if it publishes/consumes, + `mysql-connector-j` runtime, + lombok optional).
Parent POM already manages versions.

## 3. Roles & authorization

Roles (JWT claim `roles`, authorities `ROLE_<role>`): `ADMIN, MANAGER, PROCUREMENT_OFFICER,
WAREHOUSE_STAFF, DELIVERY_AGENT, FINANCE, SUPPLIER, CUSTOMER, SERVICE`.

`Authz` constants (ADMIN and SERVICE are always included):

| Constant | Roles |
|---|---|
| `AUTHENTICATED` | any logged-in user |
| `ADMIN` / `INTERNAL` | ADMIN (`INTERNAL` marks endpoints meant for other services) |
| `ADMIN_ONLY` | ADMIN only, SERVICE refused (user administration) |
| `MANAGEMENT` | MANAGER |
| `STAFF` | MANAGER, PROCUREMENT_OFFICER, WAREHOUSE_STAFF, DELIVERY_AGENT, FINANCE |
| `CATALOG_WRITE` | MANAGER, PROCUREMENT_OFFICER |
| `INVENTORY_WRITE` | MANAGER, WAREHOUSE_STAFF |
| `PROCUREMENT` | MANAGER, PROCUREMENT_OFFICER |
| `PROCUREMENT_READ` | MANAGER, PROCUREMENT_OFFICER, WAREHOUSE_STAFF, FINANCE, SUPPLIER |
| `WAREHOUSE` | MANAGER, WAREHOUSE_STAFF |
| `LOGISTICS` | MANAGER, WAREHOUSE_STAFF, DELIVERY_AGENT |
| `DELIVERY` | MANAGER, DELIVERY_AGENT, WAREHOUSE_STAFF |
| `FINANCE` | MANAGER, FINANCE |
| `ORDER_CREATE` | MANAGER, CUSTOMER |
| `ORDER_MANAGE` | MANAGER, WAREHOUSE_STAFF |

No accounts are built into the code. user-service always ensures the bootstrap admin (`ADMIN_USERNAME`,
`ADMIN_EMAIL`, `ADMIN_PASSWORD`; no defaults) and, when `SEED_USERS_FILE` names a JSON file, creates the accounts
listed there. `infra/seed/demo-users.json` holds one demo account per role (password `<Name>@123`, the `supplier`
login linked to `SUP-1001`).

## 4. Kafka topics & event schemas (JSON, ISO-8601 timestamps)

| Topic | Producer | Consumers |
|---|---|---|
| `product-events` | product | inventory, notification |
| `inventory-events` | inventory | recommendation, procurement, notification |
| `order-events` | order | inventory (log), recommendation, shipment, billing, notification |
| `procurement-events` | procurement | billing, notification |
| `warehouse-events` | warehouse | notification |
| `shipment-events` | shipment | order, notification |
| `billing-events` | billing | notification |

```jsonc
// product-events  (initialStock/reorderLevel/maxCapacity only on CREATED, null otherwise)
{ "eventType": "CREATED|UPDATED|DELETED", "productId": 1, "name": "Milk", "category": "Dairy",
  "price": 2.5, "supplierId": "SUP-1001", "initialStock": 50, "reorderLevel": 10, "maxCapacity": 200,
  "timestamp": "..." }
// inventory-events  (quantity = current stock after the change, threshold = reorder level)
{ "eventType": "STOCK_UPDATED|LOW_STOCK_ALERT|OUT_OF_STOCK", "productId": 1, "productName": "Milk",
  "quantity": 4, "threshold": 10, "change": -6, "transactionType": "SALE", "timestamp": "..." }
// order-events
{ "eventType": "CREATED|CONFIRMED|SHIPPED|DELIVERED|CANCELLED", "orderId": 7, "customerId": "customer",
  "status": "CONFIRMED", "totalAmount": 25.0, "shippingAddress": "...",
  "items": [ { "productId": 1, "productName": "Milk", "quantity": 2, "unitPrice": 2.5 } ],
  "timestamp": "..." }
// procurement-events
{ "eventType": "PO_CREATED|PO_SUBMITTED|PO_APPROVED|PO_SENT|PO_PARTIALLY_RECEIVED|PO_RECEIVED|PO_CANCELLED",
  "purchaseOrderId": 3, "poNumber": "PO-20261116-0003", "supplierId": "SUP-1001", "status": "RECEIVED",
  "totalAmount": 500.0, "autoGenerated": false, "timestamp": "..." }
// warehouse-events
{ "eventType": "TRANSFER_REQUESTED|TRANSFER_DISPATCHED|TRANSFER_COMPLETED|TRANSFER_CANCELLED|CAPACITY_WARNING",
  "warehouseId": 1, "warehouseCode": "WH-NORTH", "transferId": 2, "productId": 1, "quantity": 20,
  "message": "...", "timestamp": "..." }
// shipment-events  (eventType == new status)
{ "eventType": "CREATED|ASSIGNED|DISPATCHED|IN_TRANSIT|OUT_FOR_DELIVERY|DELIVERED|FAILED|CANCELLED",
  "shipmentId": 5, "trackingNumber": "SHP-...", "orderId": 7, "customerId": "customer",
  "status": "DELIVERED", "deliveryAgentId": "delivery", "timestamp": "..." }
// billing-events
{ "eventType": "INVOICE_CREATED|PAYMENT_RECEIVED|INVOICE_PAID|INVOICE_OVERDUE|INVOICE_CANCELLED",
  "invoiceId": 4, "invoiceNumber": "INV-...", "invoiceType": "SALES|PURCHASE", "orderId": 7,
  "purchaseOrderId": null, "partyId": "customer", "amount": 29.5, "balanceDue": 0.0, "timestamp": "..." }
```

Consumers must be **idempotent** (e.g. don't create a second shipment/invoice for the same order).

## 5. REST contracts

All bodies are JSON. List endpoints that take `page`/`size` return a Spring `Page`
(`content,totalElements,totalPages,number,size`) unless stated otherwise. Errors use the common body.

### user-service
* `POST /api/auth/signup` (public) `{id, fullName, email, password, role?}` – role only `CUSTOMER`
  (default) or `SUPPLIER` (any other role → 400; duplicate id/email → 409; ids starting with `SUP-`
  (any case) are reserved → 400, also for `POST /users`; the bootstrap admin's username/email are always taken
  → 409) → 201 `{message, token, tokenType:"Bearer", expiresIn, user}`.
  A self-registered SUPPLIER account sees no supplier data until an ADMIN links it (`supplierId`).
* `POST /api/auth/login` (public) `{email | username, password}` (email field may hold a username)
  → 200 `{message, token, tokenType, expiresIn, user}`; 401 on bad credentials / inactive; after 5 consecutive
  failures (`LOGIN_MAX_FAILURES`) the account is locked for 5 minutes (`LOGIN_LOCKOUT_DURATION`, ISO-8601) → 429
  with `Retry-After` (even with the right password); a successful login or a password reset clears the counter.
  Login never rewrites the user row (only `lastLoginAt` / lockout counters via targeted updates), so it cannot
  undo a concurrent admin change.
* `GET /api/auth/me` → current user; `POST /api/auth/logout` → `{message}`
* `GET /users?role=&search=&page=&size=` (ADMIN or MANAGER; size 1..100) · `POST /users` (ADMIN_ONLY, any role except SERVICE, 201 → plain User JSON)
* `GET /users/{id}` (self, MANAGEMENT, or SERVICE – order-service checks that a staff-named customer exists)
  · `PUT /users/{id}` (self: fullName/email; ADMIN: + role/isActive/supplierId; never SERVICE)
* `PUT /users/{id}/role {role}` (ADMIN_ONLY) · `PUT /users/{id}/status {active}` (ADMIN_ONLY)
* `PUT /users/{id}/password {oldpassword, newpassword}` (self needs old password; ADMIN may reset; never SERVICE)
* `DELETE /users/{id}` (ADMIN_ONLY; cannot delete self)
* Concurrent writes to the same user (admin edits racing each other) → 409 "please retry" (optimistic locking).
* Business-rule status codes: deleting/deactivating yourself → 409; demoting/deactivating/deleting the last
  active ADMIN → 409; wrong or missing old password → 400 (never 401, so clients do not log the user out);
  a disabled account gets 401 on login and on `/api/auth/me`.
* User JSON: `{id, fullName, email, role, type, isActive, createdAt, lastLoginAt, supplierId}` – **never** the password.
* `supplierId` (ADMIN only, `POST /users` / `PUT /users/{id}`, SUPPLIER accounts only, `""` clears) links a supplier
  login to its product-service supplier record; it is issued as the JWT claim `supplierId`. A seed-file account can
  set it with `supplierId` (`infra/seed/demo-users.json` links `supplier` to `SUP-1001`).
* Passwords hashed with BCrypt; min length 8.
* Seeding (bootstrap admin + demo users) completes before the HTTP port opens. If no active ADMIN exists, only an
  account that already has the ADMIN role is re-enabled; a non-ADMIN account holding the bootstrap username stops
  startup with an error instead of being promoted.

### api-gateway (responses produced by the gateway itself)
* 401 JSON `{timestamp,status,error,message,path}` + `WWW-Authenticate: Bearer` for a missing/invalid token on any
  non-public path; 403 for a `SERVICE` token presented from outside (`GATEWAY_REJECT_SERVICE_TOKENS`).
* 404 JSON for unknown routes; 429 + `Retry-After` when `/api/auth/login|signup` exceed
  `AUTH_RATE_LIMIT_PER_MINUTE` (default 20) per client IP; 503 JSON
  `{status:503,error:"Service Unavailable",message:"<service> is temporarily unavailable"}` when a route's
  circuit breaker is open or no instance is registered.
* Headers: `X-Request-Id` (propagated or generated, echoed on every response and exposed via CORS);
  downstream requests get `X-User-Name` / `X-User-Roles` from the validated token (client-sent values are stripped).
  The browser's `Origin` is removed before forwarding (CORS is decided once, at the gateway, for
  `CORS_ALLOWED_ORIGINS`); a request whose Host matches its Origin (UI behind nginx) is same-origin.
* 400 JSON "Malformed request URL" for non-normalised paths, before routing and authentication: `//`, `.`/`..`
  segments, `;`, `\`, non-printable or non-ASCII characters, and the encodings `%2F %5C %2E %25 %3B %00 %0D %0A`
  (any case). Only the path is checked, never the query string.
* Login rate limiting keys on the TCP peer; `X-Real-IP` / the right-most `X-Forwarded-For` entry are used only
  when the peer is listed in `AUTH_RATE_LIMIT_TRUSTED_PROXIES` (comma-separated IPs/CIDRs, default none;
  docker-compose: the nginx container). The old `AUTH_RATE_LIMIT_TRUST_XFF=true` is deprecated and now means
  "trust peers in the private ranges" (logged as a warning at startup).
* Tokens are stateless: role changes/deactivation take effect at the latest when the token expires
  (`JWT_EXPIRATION_MS`, default 1 h); logout is client-side.

### eureka-server
* HTTP Basic on the registry API and dashboard (`EUREKA_USERNAME` / `EUREKA_PASSWORD`, default `eureka`/`eureka`);
  `/actuator/health/**` and `/actuator/info` stay public. Clients put the credentials in `EUREKA_URL`
  (`http://user:pass@host:8761/eureka/`; percent-encode reserved characters, no `:` in the password). Spring Cloud
  2022.0.1's Eureka client can print that URL (with the credentials) in a WARN when the registry is unreachable –
  use a dedicated password and keep logs private.

### product-service
* `POST /products` (CATALOG_WRITE) `{name*, price*>0, category, description, barcode(unique if set),
  supplierId (must exist → supplierName filled), quantity (initial stock, default 0), reorderLevel?, maxCapacity?}`
  → 201 `{message, product}`; creates inventory via inventory-service.
* `GET /products?pageNo=&pageSize=` → Page · `GET /products/{id}` → 404 if missing
* `PUT /products/{id}` (CATALOG_WRITE) partial update (null fields untouched) → `{message, product}`; sending
  `quantity` → 400 (stock is owned by inventory-service; the product's `quantity` is the initial stock only)
* `DELETE /products/{id}` (CATALOG_WRITE) → `{message}`; 409 while the product is on an open purchase order
  (asked from procurement-service; 503 if it cannot be checked). Publishes DELETED → inventory writes off the
  remaining stock in the ledger and removes its record.
* Concurrent updates of the same product/supplier → 409 "please retry" (optimistic locking; Product and Supplier
  JSON carry a read-only `version`).
* `CACHE_TYPE=redis` caches products as JSON (no Java serialization); a Redis outage only logs and falls back to
  the database (`REDIS_HOST`, `REDIS_PASSWORD`, `REDIS_TIMEOUT`/`REDIS_CONNECT_TIMEOUT`, default 500 ms).
  procurement-service is called with `PROCUREMENT_CONNECT_TIMEOUT_MS`/`PROCUREMENT_READ_TIMEOUT_MS` (2 s / 3 s).
* `GET /products/category/{c}`, `/products/supplier/{id}`, `/products/search?keyword=` → arrays
* `POST /suppliers` (CATALOG_WRITE) `{id?, name*, contactPerson, email, phone, address, rating 0..5}`
  (id auto `SUP-xxxx` if blank) → 201 `{message, supplier}`
* `GET /suppliers?pageNo=&pageSize=` → array · `GET /suppliers/{id}` → 404 if missing
* `PUT /suppliers/{id}` partial · `DELETE /suppliers/{id}` (409 if products reference it)
* `PUT /suppliers/{id}/rating {rating}` · `GET /suppliers/top-rated?minRating=`

### inventory-service
Inventory JSON: `{id, productId, productName, currentStock, reorderLevel, maxCapacity, location,
lastRestocked, averageDailyConsumption, lowStock}`.
* `GET /inventory?pageNo=&pageSize=` → **array** (kept for compatibility) · `GET /inventory/{productId}` → 404 if missing
* `POST /inventory` (INVENTORY_WRITE) `{productId, reorderLevel, maxCapacity, location}` → 201 / 409 exists
* `POST /inventory/create-from-product?productId=&productName=&initialStock=&reorderLevel=&maxCapacity=` (INTERNAL;
  checks the product exists in product-service → 404, or 503 when product-service is down)
* `PUT /inventory/restock/{productId} {quantity>0, performedBy?, notes?, operationId?}` (INVENTORY_WRITE) → `{message, inventory}`; 409 over capacity
* `PUT /inventory/reduce/{productId} {quantity>0, performedBy?, notes?, transactionType?, operationId?}` (INVENTORY_WRITE) → `{message, inventory}`; 409 insufficient
* `PUT /inventory/release/{productId} {quantity>0, performedBy?, notes?, operationId?}` (INVENTORY_WRITE) – return stock from a cancelled order (type RETURNED, no capacity check)
* **Idempotent stock operations**: with `operationId` (`[A-Za-z0-9:._-]{1,100}`) a restock/reduce/release is applied
  at most once – a replay returns 200 with the current stock and changes nothing; a voided id → 409; an id already
  used for another product or for a different change → 409. Rows in `stock_operations` are kept (no purge yet).
* `POST /inventory/operations/void {operationId*, productId*}` (INTERNAL) – undoes an applied operation with an
  inverse ledger entry (SALE ↔ RETURNED, others ADJUSTMENT) or, if it never arrived, records a tombstone so a
  late arrival is refused → 200 `{operationId, status:"VOIDED", applied, inventory?}`; idempotent; 409 if released/
  restocked stock was already consumed, or when the product's inventory record no longer exists. Callers void every
  line of a failed attempt (also on timeouts).
* `PUT /inventory/adjust/{productId} {newStock>=0, reason}` (INVENTORY_WRITE) – type ADJUSTMENT
* `GET /inventory/low-stock` → array · `GET /inventory/{productId}/transactions?page=&size=` (STAFF) → Page
* `GET /inventory/{productId}/sales-rate?days=30` → `{productId, days, totalSold, dailySalesRate}`
* `POST /inventory/sales-rates {productIds*:[..≤500], days?=30 (1..3650)}` → array of the same objects, one per
  distinct id in request order (one grouped query; unknown products get 0 instead of a 404)
* `PUT /inventory/reorder-level/{productId} {reorderLevel}` · `PUT /inventory/consumption/{productId} {averageDailyConsumption}`
* Row-level locking for stock changes (lock wait ≤ 3 s, then 409 "please retry"); every change writes a
  `StockTransaction` and publishes events.

### order-service
Order JSON (field names kept for the frontend): `{id, customerid, producerid, deliveryboyid, status,
orderDate, totalAmount, shippingAddress, notes, items:[{id, orderId, productId, productName, quantity, unitPrice, totalPrice}]}`.
Status: `PLACED → CONFIRMED → SHIPPED → DELIVERED`, `PLACED|CONFIRMED → CANCELLED`.
* `POST /orders` (ORDER_CREATE) `{items*:[{productId, quantity>0}], shippingAddress, notes, customerid?}` –
  prices/names come from product-service, stock reserved via inventory (SERVICE token, one `operationId` per
  line); any failure (including a timeout) → every line of the attempt is voided + 409/400, nothing persisted.
  Unknown product → 400; product without an inventory record → 409. CUSTOMER orders are always for themselves;
  a `customerid` named by staff must be an existing, active CUSTOMER account (checked with user-service) → else 400.
  Ledger entries name `order-service` and the order, never the customer.
* `GET /orders?pageNo=&pageSize=` (staff: all; CUSTOMER: own) · `GET /orders/my` · `GET /orders/{id}` (owner or staff) · `GET /orders/status/{status}`
* `PUT /orders/{id}/accept` (ORDER_MANAGE) → CONFIRMED · `PUT /orders/{id}/transfer/{deliveryAgentId}` (ORDER_MANAGE) → SHIPPED
* `PUT /orders/{id}/deliver` (DELIVERY) → DELIVERED · `PUT /orders/{id}/cancel` (owner while PLACED, or ORDER_MANAGE) → CANCELLED + stock released
* `DELETE /orders/{id}` (ADMIN) – releases stock if still active
* `PUT /orders/{id}/ship` (INTERNAL, called by shipment-service before it commits DISPATCHED) → `{message, order}`:
  CONFIRMED → SHIPPED under the order row lock; SHIPPED/DELIVERED → 200 unchanged; anything else (e.g.
  CANCELLED) → 409. A SHIPPED order can no longer be cancelled (409).
* Consumes `shipment-events`: DISPATCHED/IN_TRANSIT/OUT_FOR_DELIVERY → SHIPPED (no-op when already), DELIVERED → DELIVERED.

### recommendation-service (STAFF)
* `GET /recommendations` · `GET /recommendations/{productId}` (404 if no recommendation needed)
* `GET /recommendations/alerts` · `GET /recommendations/threshold/{percent}`
* `GET /recommendations/summary` → `{total, critical, high, medium}`
* `GET /recommendations/top-products?limit=10` → `[{productId, productName, unitsOrdered}]` (from order-events)
* `GET /recommendations/events` → recent low-stock alerts received from Kafka
* StockRecommendation: `{productId, productName, currentStock, reorderLevel, maxCapacity, recommendedQuantity,
  urgencyLevel CRITICAL|HIGH|MEDIUM, supplierId, supplierName, daysUntilStockout, dailySalesRate}`

### procurement-service
PurchaseOrder: `{id, poNumber, supplierId, supplierName, status, expectedDeliveryDate, notes, totalAmount,
autoGenerated, createdBy, approvedBy, createdAt, updatedAt, items:[{id, productId, productName, quantity, receivedQuantity, unitCost, lineTotal}]}`.
Status: `DRAFT → PENDING_APPROVAL → APPROVED → SENT → PARTIALLY_RECEIVED → RECEIVED`; `CANCELLED` from any non-received state.
* `POST /purchase-orders` (PROCUREMENT) `{supplierId*, expectedDeliveryDate, notes, items*:[{productId, quantity>0, unitCost?}]}` (supplier & products validated; unitCost defaults to product price) → 201 `{message, purchaseOrder}`
* `GET /purchase-orders?status=&supplierId=&page=&size=` (PROCUREMENT_READ) · `GET /purchase-orders/{id}`
* `PUT /purchase-orders/{id}` (PROCUREMENT, DRAFT only) · `PUT .../{id}/submit` (PROCUREMENT)
* `PUT .../{id}/approve` (MANAGEMENT) · `PUT .../{id}/send` (PROCUREMENT) · `PUT .../{id}/cancel` (PROCUREMENT)
* `PUT .../{id}/receive {items:[{productId, quantity>0}]}` (PROCUREMENT or WAREHOUSE) → restocks inventory
  (one `operationId` per line; a failed receipt voids every line), updates received qty/status
* Every create/transition returns `{message, purchaseOrder}`.
* **Segregation of duties**: the approver may not be the PO's creator, last editor or submitter (case-insensitive)
  → 403, unless ADMIN. For auto-generated POs (`createdBy: "system"`) the editor/submitter counts as author.
* `GET /purchase-orders/summary` → counts by status + `openValue` = Σ (ordered − received) × unitCost of open POs
* `GET /purchase-orders/open-count?productId=` (INTERNAL) → `{productId, openPurchaseOrders}` (used by product deletion)
* Consumes `inventory-events` LOW_STOCK_ALERT/OUT_OF_STOCK → creates an auto-generated DRAFT PO for the
  product's supplier unless an open PO for that product exists.

### warehouse-service
Warehouse `{id, code (unique), name, address, city, country, capacity, managerUsername, active, createdAt}`;
WarehouseStock `{id, warehouseId, productId, productName, binLocation, quantity}`;
StockTransfer `{id, transferNumber, sourceWarehouseId, destinationWarehouseId, productId, productName, quantity, status REQUESTED|IN_TRANSIT|COMPLETED|CANCELLED, requestedBy, notes, createdAt, dispatchedAt, completedAt}`.
* `POST /warehouses` (WAREHOUSE→MANAGEMENT) → 201 `{message, warehouse}` · `GET /warehouses?activeOnly=` (array) · `GET /warehouses/{id}` · `PUT /warehouses/{id}` → `{message, warehouse}` · `DELETE /warehouses/{id}` (deactivate; 409 if stock left)
* `GET /warehouses/{id}/stock` · `GET /warehouses/{id}/utilization` → `{warehouseId, capacity, used, available, utilizationPercent}`
* `POST /warehouses/{id}/stock/receive {productId, quantity, binLocation?}` · `POST /warehouses/{id}/stock/pick {productId, quantity}` · `PUT /warehouses/{id}/stock/adjust {productId, quantity>=0, reason}` (WAREHOUSE)
* `POST /transfers {sourceWarehouseId, destinationWarehouseId, productId, quantity, notes}` · `GET /transfers?status=` · `GET /transfers/{id}`
* `PUT /transfers/{id}/dispatch` · `PUT /transfers/{id}/complete` · `PUT /transfers/{id}/cancel` (WAREHOUSE);
  create (201) and every transition return `{message, transfer}`

### shipment-service
Shipment `{id, trackingNumber, orderId, customerId, carrier, deliveryAgentId, originWarehouseCode, destinationAddress,
status, estimatedDeliveryDate, dispatchedAt, deliveredAt, createdAt, updatedAt, trackingEvents:[{id, status, location, description, recordedBy, timestamp}]}`.
Status flow: `PENDING → ASSIGNED → DISPATCHED → IN_TRANSIT → OUT_FOR_DELIVERY → DELIVERED`; `FAILED` from DISPATCHED..OUT_FOR_DELIVERY (FAILED → ASSIGNED retry); `CANCELLED` before DISPATCHED.
* `POST /shipments` (WAREHOUSE = dispatchers) `{orderId*, customerId?, carrier, originWarehouseCode, destinationAddress?, estimatedDeliveryDate}`
  → 201 `{message, shipment}`. Checks in order: active shipment for the order → 409; the order (read from
  order-service) must exist (else 400) and be CONFIRMED (else 409); customerId and destinationAddress are taken
  from the order (a different value in the request → 400).
* `GET /shipments?status=&page=&size=` (LOGISTICS; DELIVERY_AGENT sees own) · `GET /shipments/my?status=&page=&size=` (any authenticated; the caller's own shipments as customer) · `GET /shipments/{id}` · `GET /shipments/order/{orderId}`
* `GET /shipments/track/{trackingNumber}` – same visibility as viewing the shipment: dispatchers all, delivery
  agents their assigned ones, customers their own; other roles 403
* `PUT /shipments/{id}/assign {deliveryAgentId*, carrier}` (WAREHOUSE) · `PUT /shipments/{id}/status {status*, location, description}` (DELIVERY; agents only their assigned shipments) · `PUT /shipments/{id}/cancel` (WAREHOUSE) – all return `{message, shipment}`
* DISPATCHED is committed only after order-service accepted `PUT /orders/{id}/ship` (409 from there → 409, the
  shipment is unchanged; order-service unreachable → 503).
* Consumes `order-events`: CONFIRMED → auto-create PENDING shipment (idempotent); CANCELLED → cancel if not dispatched.

### billing-service
Invoice `{id, invoiceNumber, type SALES|PURCHASE, orderId, purchaseOrderId, partyId, status ISSUED|PARTIALLY_PAID|PAID|OVERDUE|CANCELLED,
subtotal, taxRate, taxAmount, totalAmount, amountPaid, balanceDue, issueDate, dueDate, notes, createdAt}`;
Payment `{id, invoiceId, amount, method CARD|BANK_TRANSFER|CASH|UPI|CHEQUE, reference, paidAt, recordedBy}`. Money as `BigDecimal` (2 dp).
* `POST /invoices` (FINANCE) `{type*, partyId*, subtotal*>0, orderId?, purchaseOrderId?, taxRate?, dueDate?, notes}` → 201 `{message, invoice}`;
  409 when the order/PO already has an open invoice (enforced by a unique key, also under concurrency)
* `GET /invoices?status=&type=&partyId=&page=&size=` (FINANCE; customers see their own SALES invoices, linked
  suppliers their own PURCHASE invoices, unlinked supplier accounts nothing) · `GET /invoices/{id}` · `GET /invoices/order/{orderId}`
* `POST /invoices/{id}/payments {amount*>0, method*, reference}` (FINANCE) – 409 if exceeds balance or invoice cancelled/paid
* `GET /invoices/{id}/payments` · `PUT /invoices/{id}/cancel` (FINANCE, 409 if payments exist) → `{message, invoice}`
* `GET /invoices/summary` → `{totalInvoiced, totalPaid, totalOutstanding, receivables:{totalInvoiced, totalPaid,
  totalOutstanding}, payables:{…}, overdueCount, countsByStatus}` – the top-level totals are receivables (SALES)
  only; payables are PURCHASE invoices; CANCELLED excluded
* `POST /invoices/overdue-check` (FINANCE) + daily scheduler → marks past-due invoices OVERDUE
* Consumes `order-events` CONFIRMED → SALES invoice (idempotent per orderId); `procurement-events` PO_RECEIVED → PURCHASE invoice (idempotent per PO). Tax rate `billing.tax-rate` (default 0.18).

### notification-service
Notification `{id, recipient (username or "ROLE:<ROLE>"), channel IN_APP|EMAIL|SMS, type LOW_STOCK|ORDER|SHIPMENT|PROCUREMENT|WAREHOUSE|BILLING|PRODUCT|SYSTEM,
severity INFO|WARNING|CRITICAL, title, message, referenceType, referenceId, read, createdAt, readAt}`.
* `GET /notifications/me?unreadOnly=&page=&size=` (own username + own roles) · `GET /notifications/me/unread-count` → `{count}`
* `PUT /notifications/{id}/read` (idempotent, also for concurrent duplicates; returns the first `readAt`) · `PUT /notifications/me/read-all`
* `GET /notifications?type=&severity=&page=&size=` (MANAGEMENT) · `POST /notifications` (MANAGEMENT) · `DELETE /notifications/{id}` (MANAGEMENT)
* Consumes every topic and creates notifications (e.g. LOW_STOCK_ALERT → ROLE:MANAGER and ROLE:PROCUREMENT_OFFICER, WARNING;
  OUT_OF_STOCK → CRITICAL; order events → the customer; shipment events → the customer; PO events → ROLE:PROCUREMENT_OFFICER;
  billing events → ROLE:FINANCE and the party). EMAIL/SMS are delivered by a pluggable `NotificationSender` (default: log).

## 6. Identity of business parties

`AuthUser.partyId()` (scm-common) is the identity used for row-level visibility:
customers → their **username** (orders, shipments, sales invoices use `customerId/partyId = username`);
suppliers → the **linked `supplierId`** (purchase orders and purchase invoices use `supplierId/partyId = SUP-xxxx`).
A SUPPLIER account that is not linked has **no party** (`AuthUser.UNLINKED_SUPPLIER`, `hasParty() == false`) and
sees no purchase orders, purchase invoices or supplier notifications – usernames are self-chosen at signup, so they
are never used as a supplier identity. Usernames starting with `SUP-` are reserved, and staff-placed orders must name
an existing CUSTOMER account, so a signup can never adopt someone else's party. Notifications addressed to the party
id are visible to that user as well (`/notifications/me`).

## 7. Pinned behaviour (decisions made during implementation)

| Area | Behaviour |
|---|---|
| Responses | Create/transition endpoints return `{message, <entity>}` (order, purchaseOrder, warehouse, transfer, shipment, invoice, inventory, product, supplier); DELETE returns `{message}` (warehouse: `{message, warehouse}`); `POST /users` returns the plain User JSON; `POST /invoices/{id}/payments` returns 201 with the Payment JSON; `POST /inventory/operations/void` returns `{operationId, status, applied[, inventory]}` |
| Paging | `page`/`size` (or `pageNo`/`pageSize`): page ≥ 0, size 1..500 (some lists cap at 100), offset must fit an int → else 400 |
| URLs | Non-normalised URLs (`//`, `/../`, `%2F`, …) → JSON 400, at the gateway and on direct service calls |
| Lists | `/orders/my`, `/orders/status/{status}`, `/inventory`, `/inventory/low-stock`, `/suppliers`, `/warehouses`, `/products/search|category|supplier` return plain arrays; every endpoint taking `page/size` (or `pageNo/pageSize`) returns a Spring Page |
| Orders | Customers see/cancel only their own orders (others' → 404); delivery agents may only `deliver` orders assigned to them |
| Recommendations | `daysUntilStockout = 999` means "no stock-out forecast" (no sales); `threshold/{percent}` accepts 0–100; `top-products?limit` 1–100 |
| Procurement | `GET /purchase-orders/summary` → `{total, countsByStatus, openValue}` (openValue counts only what is still to be received); PARTIALLY_RECEIVED POs cannot be cancelled; a failed receipt voids its restock operations |
| Inventory | `PUT /inventory/reduce` accepts optional `transactionType` (`SALE` default, `ADJUSTMENT`, `DAMAGED`); only SALE − RETURNED counts towards the sales rate |
| Warehouse | Transfer events name the source warehouse, except TRANSFER_COMPLETED (destination); CAPACITY_WARNING on every receive/completion at ≥ 90 % |
| Shipments | `/shipments/order/{orderId}` returns one object (the active shipment, else the latest); customers may read only their own shipments; delivery agents only those assigned to them |
| Billing | `/invoices/order/{orderId}` returns one object; an order CANCELLED event cancels its unpaid sales invoice; in billing events `amount` is the payment amount for PAYMENT_RECEIVED and the invoice total otherwise; `POST /invoices/overdue-check` → `{message, markedOverdue}`; summary requires FINANCE |
| Notifications | `PUT /notifications/me/read-all` → `{message, count}`; automatic EMAIL copies of CRITICAL alerts are not listed twice in `/me`; read state is **per user** (table `notification_reads`): a role-addressed notification read by one manager stays unread for the others; `read`/`readAt` in `/me` are the caller's own |
| Errors | Lock timeouts/deadlocks → 409 "please retry"; non-normalised URLs (e.g. `//`) → 400; Kafka records that keep failing are retried twice then logged with their root cause and skipped |
