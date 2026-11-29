#!/usr/bin/env python3
"""Generates the Postman collections + environments in /postman from one request catalogue.

    python3 scripts/generate-postman.py

Output
  postman/collections/00-SCM-E2E-Flow.postman_collection.json   full business flow with assertions (newman-ready)
  postman/collections/NN-<Service>.postman_collection.json       one collection per service (same requests, grouped)
  postman/environments/SCM-Local.postman_environment.json        http://localhost:8080 (API gateway)
  postman/environments/SCM-Docker.postman_environment.json       same, for docker compose

Every request authenticates as a role through "Authorization: Bearer {{token_<role>}}". A collection-level
pre-request script logs in as that role automatically (credentials in the environment) and caches the token,
so any request can be run on its own. Ids created along the way (productId, orderId, ...) are stored in the
environment and shared by all collections.
"""
import json
import os
import uuid

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "postman")

ROLES = {
    "admin": "Admin@123", "manager": "Manager@123", "procurement": "Procurement@123",
    "warehouse": "Warehouse@123", "delivery": "Delivery@123", "finance": "Finance@123",
    "supplier": "Supplier@123", "customer": "Customer@123",
}

# --------------------------------------------------------------------------- JS snippets
AUTO_LOGIN = r"""
// Auto-login: requests declare their role with "Authorization: Bearer {{token_<role>}}".
const auth = (pm.request.headers.get('Authorization') || '');
const m = auth.match(/\{\{token_(\w+)\}\}/);
if (m) {
  const role = m[1], key = 'token_' + role;
  const tok = pm.environment.get(key);
  const exp = Number(pm.environment.get(key + '_exp') || 0);
  if (!tok || Date.now() > exp - 60000) {
    pm.sendRequest({
      url: pm.environment.get('baseUrl') + '/api/auth/login',
      method: 'POST',
      header: { 'Content-Type': 'application/json' },
      body: { mode: 'raw', raw: JSON.stringify({
        email: pm.environment.get(role + '_username'),
        password: pm.environment.get(role + '_password') }) }
    }, (err, res) => {
      if (err || res.code !== 200) { console.error('Auto-login failed for ' + role, err || res.text()); return; }
      const j = res.json();
      pm.environment.set(key, j.token);
      pm.environment.set(key + '_exp', Date.now() + (Number(j.expiresIn) || 3600) * 1000);
    });
  }
}
if (!pm.environment.get('runId')) { pm.environment.set('runId', String(Date.now()).slice(-8)); }
// Eventual consistency (Kafka): retried requests wait 2s between attempts.
if (Number(pm.environment.get('retry_' + pm.info.requestName) || 0) > 0) { setTimeout(() => {}, 2000); }
""".strip("\n")

HELPERS = r"""
const _txt = pm.response.text();
let body = {}; try { body = _txt ? JSON.parse(_txt) : {}; } catch (e) { body = {}; }
const one = (k) => (body && body[k] && typeof body[k] === 'object' && !Array.isArray(body[k])) ? body[k] : body;
const list = () => Array.isArray(body) ? body : (body && Array.isArray(body.content) ? body.content : []);
""".strip("\n")


def status_test(expected):
    exp = expected if isinstance(expected, list) else [expected]
    return f"pm.test('status is {' or '.join(map(str, exp))}', () => pm.expect(pm.response.code).to.be.oneOf({json.dumps(exp)}));"


class R:
    def __init__(self, name, method, path, role=None, body=None, status=200, tests=(), pre=(), retry=None,
                 service=None, desc="", headers=None, scheme="Bearer"):
        self.name, self.method, self.path, self.role = name, method, path, role
        self.body, self.status, self.tests, self.pre = body, status, list(tests), list(pre)
        self.retry, self.service, self.desc = retry, service, desc
        self.headers, self.scheme = dict(headers or {}), scheme

    def to_item(self):
        extra = dict(self.headers)
        headers = [{"key": "Content-Type", "value": extra.pop("Content-Type", "application/json")}]
        if self.role:
            token = self.role if self.role.startswith("{{") or " " in self.role else "{{token_" + self.role + "}}"
            headers.append({"key": "Authorization", "value": self.scheme + " " + token})
        headers += [{"key": k, "value": v} for k, v in extra.items()]
        raw_url = "{{baseUrl}}" + self.path
        req = {"method": self.method, "header": headers, "url": raw_url,
               "description": self.desc or f"Role: {self.role or 'public'}"}
        if self.body is not None:
            raw = self.body if isinstance(self.body, str) else json.dumps(self.body, indent=2)
            req["body"] = {"mode": "raw", "raw": raw, "options": {"raw": {"language": "json"}}}
        test_lines = [HELPERS]
        if self.retry:
            # self.retry = JS boolean expression; retried up to 15 times (~30s) before asserting.
            test_lines.append(f"""
const _rk = 'retry_' + pm.info.requestName;
const _n = Number(pm.environment.get(_rk) || 0);
let _ready = false; try {{ _ready = !!({self.retry}); }} catch (e) {{ _ready = false; }}
if (!_ready && _n < 15) {{
  pm.environment.set(_rk, _n + 1);
  postman.setNextRequest(pm.info.requestName);
}} else {{
  pm.environment.unset(_rk);
  pm.test('eventually consistent condition reached', () => pm.expect(_ready).to.be.true);
""".strip("\n"))
        test_lines.append(status_test(self.status))
        test_lines += self.tests
        if self.retry:
            test_lines.append("}")
        events = [{"listen": "test", "script": {"type": "text/javascript", "exec": "\n".join(test_lines).split("\n")}}]
        if self.pre:
            events.append({"listen": "prerequest", "script": {"type": "text/javascript", "exec": "\n".join(self.pre).split("\n")}})
        return {"name": self.name, "event": events, "request": req}


def setenv(var, expr):
    return f"if ({expr} !== undefined && {expr} !== null) {{ pm.environment.set('{var}', {expr}); }}"


def expect(expr, msg=None):
    return f"pm.test({json.dumps(msg or expr)}, () => pm.expect({expr}).to.be.ok);"


# --------------------------------------------------------------------------- request catalogue
F = []  # (folder, service, [R...])

F.append(("00 Health & Security", "Auth & Users", [
    R("Gateway health (public)", "GET", "/actuator/health", tests=[expect("body.status === 'UP'", "gateway is UP")]),
    R("No token -> 401", "GET", "/api/products", status=401, tests=[expect("body.message", "JSON error body")]),
    R("Invalid token -> 401", "GET", "/api/products", role="not-a-real-token x", status=401),
    R("Unknown route -> 404", "GET", "/api/does-not-exist", role="admin", status=404),
    R("Login as admin", "POST", "/api/auth/login", body={"email": "{{admin_username}}", "password": "{{admin_password}}"},
      tests=[expect("body.token", "token returned"), expect("body.tokenType === 'Bearer'", "Bearer token"),
             expect("body.user && body.user.role === 'ADMIN'", "role ADMIN"),
             expect("body.user && body.user.password === undefined", "password never returned"),
             setenv("token_admin", "body.token"),
             "pm.environment.set('token_admin_exp', Date.now() + (Number(body.expiresIn)||3600)*1000);"]),
    R("Login with wrong password -> 401", "POST", "/api/auth/login",
      body={"email": "{{admin_username}}", "password": "wrong-password"}, status=401),
    R("Signup new customer", "POST", "/api/auth/signup",
      body={"id": "cust{{runId}}", "fullName": "Postman Customer", "email": "cust{{runId}}@example.com",
            "password": "Customer@123"}, status=201,
      tests=[expect("body.token", "token returned on signup"), expect("one('user').role === 'CUSTOMER'", "defaults to CUSTOMER"),
             setenv("signupToken", "body.token")]),
    R("Signup cannot self-assign ADMIN", "POST", "/api/auth/signup",
      body={"id": "evil{{runId}}", "fullName": "Evil", "email": "evil{{runId}}@example.com", "password": "Password@123",
            "role": "ADMIN"}, status=[400, 403]),
    R("Signup cannot take a supplier id -> 400", "POST", "/api/auth/signup",
      body={"id": "sup-{{runId}}", "fullName": "Squatter", "email": "squat{{runId}}@example.com",
            "password": "Password@123", "role": "SUPPLIER"}, status=400,
      tests=[expect("/SUP-/i.test(body.message || JSON.stringify(body.fieldErrors || {}))", "supplier namespace reserved")]),
    R("Signup unlinked supplier account", "POST", "/api/auth/signup",
      body={"id": "usup{{runId}}", "fullName": "Unlinked Supplier", "email": "usup{{runId}}@example.com",
            "password": "Supplier@123", "role": "SUPPLIER"}, status=201,
      tests=[setenv("unlinkedSupplierToken", "body.token"), expect("one('user').role === 'SUPPLIER'", "SUPPLIER")]),
    R("Signup lockout test user", "POST", "/api/auth/signup",
      body={"id": "lock{{runId}}", "fullName": "Lockout Test", "email": "lock{{runId}}@example.com",
            "password": "Locked@123"}, status=201),
    R("Wrong password 1/5 -> 401", "POST", "/api/auth/login",
      body={"email": "lock{{runId}}", "password": "wrong-1"}, status=401),
    R("Wrong password 2/5 -> 401", "POST", "/api/auth/login",
      body={"email": "lock{{runId}}", "password": "wrong-2"}, status=401),
    R("Wrong password 3/5 -> 401", "POST", "/api/auth/login",
      body={"email": "lock{{runId}}", "password": "wrong-3"}, status=401),
    R("Wrong password 4/5 -> 401", "POST", "/api/auth/login",
      body={"email": "lock{{runId}}", "password": "wrong-4"}, status=401),
    R("Wrong password 5/5 -> 401", "POST", "/api/auth/login",
      body={"email": "lock{{runId}}", "password": "wrong-5"}, status=401),
    R("6th attempt -> 429 (account locked)", "POST", "/api/auth/login",
      body={"email": "lock{{runId}}", "password": "wrong-6"}, status=429),
    R("Locked even with the right password -> 429", "POST", "/api/auth/login",
      body={"email": "lock{{runId}}", "password": "Locked@123"}, status=429),
    R("Current user (me)", "GET", "/api/auth/me", role="customer",
      tests=[expect("one('user').id === pm.environment.get('customer_username')", "me is the customer")]),
]))

F.append(("01 Users (admin)", "Auth & Users", [
    R("List users", "GET", "/api/users?page=0&size=20", role="admin", tests=[expect("list().length > 0", "has users")]),
    R("Create staff user", "POST", "/api/users", role="admin", status=201,
      body={"id": "staff{{runId}}", "fullName": "Postman Staff", "email": "staff{{runId}}@example.com",
            "password": "Staff@12345", "role": "WAREHOUSE_STAFF"},
      tests=[setenv("newUserId", "one('user').id"), expect("one('user').role === 'WAREHOUSE_STAFF'", "role set")]),
    R("Get user", "GET", "/api/users/{{newUserId}}", role="admin",
      tests=[expect("one('user').password === undefined", "no password in response")]),
    R("Update user", "PUT", "/api/users/{{newUserId}}", role="admin", body={"fullName": "Postman Staff Updated"},
      tests=[expect("one('user').fullName === 'Postman Staff Updated'", "name updated")]),
    R("Change role", "PUT", "/api/users/{{newUserId}}/role", role="admin", body={"role": "DELIVERY_AGENT"}),
    R("Deactivate user", "PUT", "/api/users/{{newUserId}}/status", role="admin", body={"active": False}),
    R("Admin resets password", "PUT", "/api/users/{{newUserId}}/password", role="admin", body={"newpassword": "NewPass@123"}),
    R("Customer cannot list users -> 403", "GET", "/api/users", role="customer", status=403),
    R("Delete user", "DELETE", "/api/users/{{newUserId}}", role="admin", status=[200, 204]),
]))

F.append(("02 Suppliers & Products", "Catalog", [
    R("Create supplier", "POST", "/api/suppliers", role="manager", status=201,
      body={"name": "Fresh Farms {{runId}}", "contactPerson": "Jane Doe", "email": "sales{{runId}}@freshfarms.example",
            "phone": "+1-555-0100", "address": "1 Farm Road", "rating": 4.5},
      tests=[setenv("supplierId", "one('supplier').id"), expect("one('supplier').id", "supplier id generated")]),
    R("Get supplier", "GET", "/api/suppliers/{{supplierId}}", role="manager"),
    R("Partial update supplier", "PUT", "/api/suppliers/{{supplierId}}", role="manager", body={"phone": "+1-555-0199"},
      pre=[],
      tests=[]),
    R("Supplier partial update kept name", "GET", "/api/suppliers/{{supplierId}}", role="manager",
      tests=[expect("body.name && body.name.startsWith('Fresh Farms')", "name not nulled"),
             expect("body.phone === '+1-555-0199'", "phone updated")]),
    R("Rate supplier", "PUT", "/api/suppliers/{{supplierId}}/rating", role="manager", body={"rating": 4.8}),
    R("Top rated suppliers", "GET", "/api/suppliers/top-rated?minRating=4", role="manager",
      tests=[expect("list().length > 0", "has top rated")]),
    R("Unknown supplier -> 404", "GET", "/api/suppliers/NOPE-{{runId}}", role="manager", status=404),
    R("Create product (milk)", "POST", "/api/products", role="manager", status=201,
      body='{\n  "name": "Organic Milk {{runId}}",\n  "category": "Dairy",\n  "description": "1L organic whole milk",\n'
           '  "price": 2.5,\n  "barcode": "BC1{{runId}}",\n  "supplierId": "{{supplierId}}",\n  "quantity": 50,\n'
           '  "reorderLevel": 10,\n  "maxCapacity": 200\n}',
      tests=[setenv("productId", "one('product').id"),
             expect("one('product').supplierName && one('product').supplierName.startsWith('Fresh Farms')", "supplierName filled")]),
    R("Create product (bread)", "POST", "/api/products", role="manager", status=201,
      body='{\n  "name": "Whole Wheat Bread {{runId}}",\n  "category": "Bakery",\n  "price": 3.0,\n'
           '  "barcode": "BC2{{runId}}",\n  "supplierId": "{{supplierId}}",\n  "quantity": 30,\n'
           '  "reorderLevel": 20,\n  "maxCapacity": 100\n}',
      tests=[setenv("product2Id", "one('product').id")]),
    R("Invalid product -> 400", "POST", "/api/products", role="manager", status=400, body={"price": -1},
      tests=[expect("body.fieldErrors || body.message", "validation details")]),
    R("Duplicate barcode -> 409", "POST", "/api/products", role="manager", status=[400, 409],
      body={"name": "Dup", "price": 1.0, "barcode": "BC1{{runId}}"}),
    R("Customer cannot create product -> 403", "POST", "/api/products", role="customer", status=403,
      body={"name": "Nope", "price": 1.0}),
    R("Get product (customer)", "GET", "/api/products/{{productId}}", role="customer"),
    R("Partial update product price", "PUT", "/api/products/{{productId}}", role="manager", body={"price": 2.75}),
    R("Stock cannot be edited through products -> 400", "PUT", "/api/products/{{productId}}", role="manager",
      body={"quantity": 999}, status=400, tests=[expect("/inventory/i.test(body.message || '')", "points to inventory")]),
    R("Product partial update kept fields", "GET", "/api/products/{{productId}}", role="manager",
      tests=[expect("body.price === 2.75", "price updated"), expect("body.category === 'Dairy'", "category kept")]),
    R("Search products", "GET", "/api/products/search?keyword=Organic", role="customer",
      tests=[expect("list().some(p => p.id == pm.environment.get('productId'))", "found")]),
    R("Products by category", "GET", "/api/products/category/Dairy", role="customer"),
    R("Products by supplier", "GET", "/api/products/supplier/{{supplierId}}", role="manager",
      tests=[expect("list().length >= 2", "both products")]),
    R("List products (paged)", "GET", "/api/products?pageNo=0&pageSize=5", role="customer",
      tests=[expect("body.content !== undefined", "Spring Page")]),
    R("Unknown product -> 404", "GET", "/api/products/999999999", role="customer", status=404),
    R("Supplier with products cannot be deleted -> 409", "DELETE", "/api/suppliers/{{supplierId}}", role="manager", status=409),
]))

INV = "one('inventory')"
F.append(("03 Inventory", "Inventory", [
    R("Inventory created for product", "GET", "/api/inventory/{{productId}}", role="warehouse",
      retry="pm.response.code === 200",
      tests=[expect("body.currentStock === 50", "initial stock 50"), expect("body.maxCapacity === 200", "capacity 200"),
             expect("body.reorderLevel === 10", "reorder level 10")]),
    R("Restock +20", "PUT", "/api/inventory/restock/{{productId}}", role="warehouse",
      body={"quantity": 20, "notes": "Weekly delivery"}, tests=[expect(f"{INV}.currentStock === 70", "stock 70")]),
    R("Reduce -5", "PUT", "/api/inventory/reduce/{{productId}}", role="warehouse", body={"quantity": 5},
      tests=[expect(f"{INV}.currentStock === 65", "stock 65")]),
    R("Reduce more than available -> 409", "PUT", "/api/inventory/reduce/{{productId}}", role="warehouse",
      body={"quantity": 100000}, status=409),
    R("Restock over capacity -> 409", "PUT", "/api/inventory/restock/{{productId}}", role="warehouse",
      body={"quantity": 100000}, status=409),
    R("Restock zero -> 400", "PUT", "/api/inventory/restock/{{productId}}", role="warehouse", body={"quantity": 0}, status=400),
    R("Adjust (cycle count) to 60", "PUT", "/api/inventory/adjust/{{productId}}", role="warehouse",
      body={"newStock": 60, "reason": "Cycle count"}, tests=[expect(f"{INV}.currentStock === 60", "stock 60")]),
    R("Release +5 (returned)", "PUT", "/api/inventory/release/{{productId}}", role="warehouse",
      body={"quantity": 5, "notes": "Customer return"}, tests=[expect(f"{INV}.currentStock === 65", "stock 65")]),
    R("Reduce -1 with an operationId", "PUT", "/api/inventory/reduce/{{productId}}", role="warehouse",
      body={"quantity": 1, "operationId": "pm-{{runId}}-1"}, tests=[expect(f"{INV}.currentStock === 64", "stock 64")]),
    R("Replay of the same operationId is not applied twice", "PUT", "/api/inventory/reduce/{{productId}}",
      role="warehouse", body={"quantity": 1, "operationId": "pm-{{runId}}-1"},
      tests=[expect(f"{INV}.currentStock === 64", "still 64")]),
    R("Manager cannot void operations (internal) -> 403", "POST", "/api/inventory/operations/void", role="manager",
      status=403, body='{ "operationId": "pm-{{runId}}-1", "productId": {{productId}} }'),
    R("Admin voids the operation", "POST", "/api/inventory/operations/void", role="admin",
      body='{ "operationId": "pm-{{runId}}-1", "productId": {{productId}} }',
      tests=[expect("body.status === 'VOIDED' && body.applied === true", "voided and reversed"),
             expect("body.inventory && body.inventory.currentStock === 65", "stock back to 65")]),
    R("Void again is a no-op", "POST", "/api/inventory/operations/void", role="admin",
      body='{ "operationId": "pm-{{runId}}-1", "productId": {{productId}} }',
      tests=[expect("body.applied === false", "nothing applied twice")]),
    R("Replaying a voided operation -> 409", "PUT", "/api/inventory/reduce/{{productId}}", role="warehouse",
      body={"quantity": 1, "operationId": "pm-{{runId}}-1"}, status=409),
    R("Transaction history", "GET", "/api/inventory/{{productId}}/transactions?page=0&size=20", role="warehouse",
      tests=[expect("list().length >= 4", "transactions recorded")]),
    R("Customer cannot read the stock ledger -> 403", "GET", "/api/inventory/{{productId}}/transactions",
      role="customer", status=403),
    R("Manager cannot call internal create-from-product -> 403", "POST", "/api/inventory/create-from-product",
      role="manager", status=403, body='{ "productId": {{productId}}, "productName": "x" }'),
    R("Sales rate", "GET", "/api/inventory/{{productId}}/sales-rate?days=30", role="warehouse",
      tests=[expect("body.dailySalesRate !== undefined", "has dailySalesRate")]),
    R("Update reorder level", "PUT", "/api/inventory/reorder-level/{{productId}}", role="warehouse", body={"reorderLevel": 15}),
    R("Update consumption", "PUT", "/api/inventory/consumption/{{productId}}", role="warehouse",
      body={"averageDailyConsumption": 4.5}),
    R("List inventory", "GET", "/api/inventory?pageNo=0&pageSize=100", role="warehouse",
      tests=[expect("Array.isArray(body)", "array")]),
    R("Low stock items", "GET", "/api/inventory/low-stock", role="warehouse"),
    R("Customer cannot restock -> 403", "PUT", "/api/inventory/restock/{{productId}}", role="customer",
      body={"quantity": 1}, status=403),
]))

F.append(("04 Warehouses & Transfers", "Warehouse", [
    R("Create warehouse North", "POST", "/api/warehouses", role="manager", status=201,
      body={"code": "WHN{{runId}}", "name": "North Distribution Centre", "address": "10 Logistics Way", "city": "Leeds",
            "country": "UK", "capacity": 1000, "managerUsername": "warehouse"},
      tests=[setenv("warehouse1Id", "one('warehouse').id")]),
    R("Create warehouse South", "POST", "/api/warehouses", role="manager", status=201,
      body={"code": "WHS{{runId}}", "name": "South Distribution Centre", "address": "5 Harbour Rd", "city": "Bristol",
            "country": "UK", "capacity": 500, "managerUsername": "warehouse"},
      tests=[setenv("warehouse2Id", "one('warehouse').id")]),
    R("Duplicate warehouse code -> 409", "POST", "/api/warehouses", role="manager", status=409,
      body={"code": "WHN{{runId}}", "name": "Dup", "capacity": 10}),
    R("Receive stock into North", "POST", "/api/warehouses/{{warehouse1Id}}/stock/receive", role="warehouse",
      status=[200, 201], body='{ "productId": {{productId}}, "quantity": 100, "binLocation": "A-01-01" }'),
    R("North stock", "GET", "/api/warehouses/{{warehouse1Id}}/stock", role="warehouse",
      tests=[expect("list().some(s => s.productId == pm.environment.get('productId') && s.quantity === 100)", "100 units")]),
    R("North utilization", "GET", "/api/warehouses/{{warehouse1Id}}/utilization", role="warehouse",
      tests=[expect("body.used === 100 && body.capacity === 1000", "100/1000 used")]),
    R("Request transfer North -> South", "POST", "/api/transfers", role="warehouse", status=201,
      body='{ "sourceWarehouseId": {{warehouse1Id}}, "destinationWarehouseId": {{warehouse2Id}}, "productId": {{productId}}, "quantity": 30, "notes": "Rebalance" }',
      tests=[setenv("transferId", "one('transfer').id"), expect("one('transfer').status === 'REQUESTED'", "REQUESTED")]),
    R("Dispatch transfer", "PUT", "/api/transfers/{{transferId}}/dispatch", role="warehouse",
      tests=[expect("one('transfer').status === 'IN_TRANSIT'", "IN_TRANSIT")]),
    R("Complete transfer", "PUT", "/api/transfers/{{transferId}}/complete", role="warehouse",
      tests=[expect("one('transfer').status === 'COMPLETED'", "COMPLETED")]),
    R("Cancel completed transfer -> 409", "PUT", "/api/transfers/{{transferId}}/cancel", role="warehouse", status=409),
    R("South stock has 30", "GET", "/api/warehouses/{{warehouse2Id}}/stock", role="warehouse",
      tests=[expect("list().some(s => s.productId == pm.environment.get('productId') && s.quantity === 30)", "30 units")]),
    R("Pick from North", "POST", "/api/warehouses/{{warehouse1Id}}/stock/pick", role="warehouse",
      body='{ "productId": {{productId}}, "quantity": 10 }'),
    R("Adjust North stock", "PUT", "/api/warehouses/{{warehouse1Id}}/stock/adjust", role="warehouse",
      body='{ "productId": {{productId}}, "quantity": 55, "reason": "Damaged pallet" }'),
    R("Transfer to same warehouse -> 400", "POST", "/api/transfers", role="warehouse", status=400,
      body='{ "sourceWarehouseId": {{warehouse1Id}}, "destinationWarehouseId": {{warehouse1Id}}, "productId": {{productId}}, "quantity": 1 }'),
    R("List completed transfers", "GET", "/api/transfers?status=COMPLETED", role="warehouse"),
    R("List warehouses", "GET", "/api/warehouses", role="customer"),
    R("Customer cannot receive stock -> 403", "POST", "/api/warehouses/{{warehouse1Id}}/stock/receive", role="customer",
      status=403, body='{ "productId": {{productId}}, "quantity": 1 }'),
]))

F.append(("05 Orders", "Orders", [
    R("Stock before order", "GET", "/api/inventory/{{productId}}", role="warehouse",
      tests=[setenv("stockBeforeOrder", "body.currentStock")]),
    R("Customer places order", "POST", "/api/orders", role="customer", status=201,
      body='{\n  "items": [\n    { "productId": {{productId}}, "quantity": 2 },\n    { "productId": {{product2Id}}, "quantity": 1 }\n  ],\n'
           '  "shippingAddress": "221B Baker Street, London",\n  "notes": "Leave at reception"\n}',
      tests=[setenv("orderId", "one('order').id"), expect("one('order').status === 'PLACED'", "PLACED"),
             expect("Math.abs(one('order').totalAmount - 8.5) < 0.001", "total computed from catalogue prices (2x2.75 + 3.0)"),
             expect("one('order').customerid === pm.environment.get('customer_username')", "owned by customer")]),
    R("Stock reserved", "GET", "/api/inventory/{{productId}}", role="warehouse",
      tests=[expect("body.currentStock === Number(pm.environment.get('stockBeforeOrder')) - 2", "stock reduced by 2"),
             setenv("stockAfterOrder", "body.currentStock")]),
    R("Insufficient stock -> 409", "POST", "/api/orders", role="customer", status=409,
      body='{ "items": [ { "productId": {{productId}}, "quantity": 100000 } ], "shippingAddress": "x" }'),
    R("Failed order did not touch stock", "GET", "/api/inventory/{{productId}}", role="warehouse",
      tests=[expect("body.currentStock === Number(pm.environment.get('stockAfterOrder'))", "unchanged")]),
    R("Unknown product -> 400", "POST", "/api/orders", role="customer", status=400,
      body={"items": [{"productId": 999999999, "quantity": 1}], "shippingAddress": "x"}),
    R("Empty order -> 400", "POST", "/api/orders", role="customer", status=400, body={"items": []}),
    R("Staff order for an unknown customer -> 400", "POST", "/api/orders", role="manager", status=400,
      body='{ "customerid": "ghost{{runId}}", "items": [ { "productId": {{productId}}, "quantity": 1 } ], "shippingAddress": "x" }'),
    R("My orders", "GET", "/api/orders/my", role="customer",
      tests=[expect("list().some(o => o.id == pm.environment.get('orderId'))", "contains order")]),
    R("Customer sees only own orders", "GET", "/api/orders?pageNo=0&pageSize=100", role="customer",
      tests=[expect("list().every(o => o.customerid === pm.environment.get('customer_username'))", "only own")]),
    R("Manager gets order", "GET", "/api/orders/{{orderId}}", role="manager",
      tests=[expect("one('order').items.length === 2", "2 items")]),
    R("Customer cannot accept -> 403", "PUT", "/api/orders/{{orderId}}/accept", role="customer", status=403),
    R("Warehouse accepts order", "PUT", "/api/orders/{{orderId}}/accept", role="warehouse",
      tests=[expect("one('order').status === 'CONFIRMED' || /confirm|accept/i.test(body.message||'')", "CONFIRMED")]),
    R("Accept twice -> 409", "PUT", "/api/orders/{{orderId}}/accept", role="warehouse", status=409),
    R("Customer places second order", "POST", "/api/orders", role="customer", status=201,
      body='{ "items": [ { "productId": {{productId}}, "quantity": 3 } ], "shippingAddress": "221B Baker Street, London" }',
      tests=[setenv("order2Id", "one('order').id")]),
    R("Customer cancels second order", "PUT", "/api/orders/{{order2Id}}/cancel", role="customer"),
    R("Cancel restored stock", "GET", "/api/inventory/{{productId}}", role="warehouse",
      tests=[expect("body.currentStock === Number(pm.environment.get('stockAfterOrder'))", "stock restored")]),
    R("Cancel twice -> 409", "PUT", "/api/orders/{{order2Id}}/cancel", role="customer", status=409),
    R("Orders by status", "GET", "/api/orders/status/CONFIRMED", role="manager"),
]))

F.append(("06 Shipments", "Shipments", [
    R("Shipment auto-created from CONFIRMED order", "GET", "/api/shipments/order/{{orderId}}", role="warehouse",
      retry="pm.response.code === 200",
      tests=["const s = Array.isArray(body) ? body[0] : (body.content ? body.content[0] : one('shipment'));",
             setenv("shipmentId", "s.id"), setenv("trackingNumber", "s.trackingNumber"),
             expect("s.status === 'PENDING'", "PENDING"),
             expect("s.destinationAddress === '221B Baker Street, London'", "address from order")]),
    R("Assign delivery agent", "PUT", "/api/shipments/{{shipmentId}}/assign", role="warehouse",
      body={"deliveryAgentId": "{{delivery_username}}", "carrier": "DHL"},
      tests=[expect("one('shipment').status === 'ASSIGNED'", "ASSIGNED")]),
    R("Delivery agent cannot create shipments -> 403", "POST", "/api/shipments", role="delivery", status=403,
      body='{ "orderId": {{orderId}}, "carrier": "UPS" }'),
    R("Manual shipment for an unknown order -> 400", "POST", "/api/shipments", role="warehouse", status=400,
      body={"orderId": 999999999, "carrier": "UPS"}),
    R("Dispatch", "PUT", "/api/shipments/{{shipmentId}}/status", role="delivery",
      body={"status": "DISPATCHED", "location": "North Distribution Centre", "description": "Left the warehouse"},
      tests=[expect("body.message && body.shipment && body.shipment.status === 'DISPATCHED'", "{message, shipment}")]),
    R("Dispatched order cannot be cancelled -> 409", "PUT", "/api/orders/{{orderId}}/cancel", role="customer", status=409),
    R("Order became SHIPPED (event)", "GET", "/api/orders/{{orderId}}", role="manager",
      retry="one('order').status === 'SHIPPED'"),
    R("In transit", "PUT", "/api/shipments/{{shipmentId}}/status", role="delivery",
      body={"status": "IN_TRANSIT", "location": "M1 Motorway", "description": "On the way"}),
    R("Out for delivery", "PUT", "/api/shipments/{{shipmentId}}/status", role="delivery",
      body={"status": "OUT_FOR_DELIVERY", "location": "London", "description": "With courier"}),
    R("Invalid transition -> 409", "PUT", "/api/shipments/{{shipmentId}}/status", role="delivery", status=[400, 409],
      body={"status": "PENDING"}),
    R("Delivered", "PUT", "/api/shipments/{{shipmentId}}/status", role="delivery",
      body={"status": "DELIVERED", "location": "221B Baker Street", "description": "Signed by customer"},
      tests=[expect("one('shipment').deliveredAt", "deliveredAt set")]),
    R("Customer tracks shipment", "GET", "/api/shipments/track/{{trackingNumber}}", role="customer",
      tests=[expect("one('shipment').trackingEvents.length >= 5", "full tracking history")]),
    R("Finance cannot track shipments -> 403", "GET", "/api/shipments/track/{{trackingNumber}}", role="finance",
      status=403),
    R("Customer lists own shipments", "GET", "/api/shipments/my?page=0&size=50", role="customer",
      tests=[expect("list().some(s => s.id == pm.environment.get('shipmentId'))", "contains the shipment"),
             expect("list().every(s => s.customerId === pm.environment.get('customer_username'))", "only own")]),
    R("Order became DELIVERED (event)", "GET", "/api/orders/{{orderId}}", role="manager",
      retry="one('order').status === 'DELIVERED'"),
    R("List delivered shipments", "GET", "/api/shipments?status=DELIVERED&page=0&size=20", role="manager"),
    R("Second active shipment for order -> 409", "POST", "/api/shipments", role="warehouse", status=409,
      body='{ "orderId": {{orderId}}, "carrier": "UPS", "destinationAddress": "x" }'),
    R("Customer cannot list shipments -> 403", "GET", "/api/shipments", role="customer", status=403),
]))

F.append(("07 Billing", "Billing", [
    R("Sales invoice auto-created from order", "GET", "/api/invoices/order/{{orderId}}", role="finance",
      retry="pm.response.code === 200",
      tests=["const inv = Array.isArray(body) ? body[0] : (body.content ? body.content[0] : one('invoice'));",
             setenv("invoiceId", "inv.id"), setenv("invoiceBalance", "inv.balanceDue"),
             expect("inv.type === 'SALES'", "SALES"), expect("Math.abs(inv.subtotal - 8.5) < 0.001", "subtotal = order total"),
             expect("Math.abs(inv.totalAmount - 10.03) < 0.011", "18% tax applied")]),
    R("Partial payment", "POST", "/api/invoices/{{invoiceId}}/payments", role="finance", status=[200, 201],
      body={"amount": 5.00, "method": "CARD", "reference": "TXN-{{runId}}-1"}),
    R("Invoice partially paid", "GET", "/api/invoices/{{invoiceId}}", role="finance",
      tests=[expect("one('invoice').status === 'PARTIALLY_PAID'", "PARTIALLY_PAID"), setenv("invoiceBalance", "one('invoice').balanceDue")]),
    R("Overpayment -> 409", "POST", "/api/invoices/{{invoiceId}}/payments", role="finance", status=409,
      body={"amount": 99999, "method": "CARD"}),
    R("Pay remaining balance", "POST", "/api/invoices/{{invoiceId}}/payments", role="finance", status=[200, 201],
      body='{ "amount": {{invoiceBalance}}, "method": "BANK_TRANSFER", "reference": "TXN-{{runId}}-2" }'),
    R("Invoice paid", "GET", "/api/invoices/{{invoiceId}}", role="finance",
      tests=[expect("one('invoice').status === 'PAID'", "PAID"), expect("Number(one('invoice').balanceDue) === 0", "zero balance")]),
    R("Payments of invoice", "GET", "/api/invoices/{{invoiceId}}/payments", role="finance",
      tests=[expect("list().length === 2", "2 payments")]),
    R("Billing summary", "GET", "/api/invoices/summary", role="finance",
      tests=[expect("body.totalInvoiced !== undefined", "summary"),
             expect("body.receivables && body.payables", "receivables and payables reported separately"),
             expect("Math.abs(body.totalInvoiced - body.receivables.totalInvoiced) < 0.001", "top-level = receivables")]),
    R("Customer sees only own sales invoices", "GET", "/api/invoices?page=0&size=50", role="customer",
      tests=[expect("list().every(i => i.partyId === pm.environment.get('customer_username'))", "only own"),
             expect("list().every(i => i.type === 'SALES')", "only SALES")]),
    R("Second open invoice for the same order -> 409", "POST", "/api/invoices", role="finance", status=409,
      body='{ "type": "SALES", "partyId": "{{customer_username}}", "orderId": {{orderId}}, "subtotal": 1 }'),
    R("Create manual invoice", "POST", "/api/invoices", role="finance", status=201,
      body={"type": "SALES", "partyId": "{{customer_username}}", "subtotal": 100, "notes": "Consulting"},
      tests=[setenv("manualInvoiceId", "one('invoice').id"),
             expect("body.message && body.invoice && body.invoice.id", "{message, invoice}")]),
    R("Cancel manual invoice", "PUT", "/api/invoices/{{manualInvoiceId}}/cancel", role="finance",
      tests=[expect("one('invoice').status === 'CANCELLED'", "CANCELLED")]),
    R("Run overdue check", "POST", "/api/invoices/overdue-check", role="finance"),
    R("Warehouse cannot read invoices -> 403", "GET", "/api/invoices", role="warehouse", status=403),
]))

F.append(("08 Procurement", "Procurement", [
    R("Create purchase order", "POST", "/api/purchase-orders", role="procurement", status=201,
      body='{\n  "supplierId": "{{supplierId}}",\n  "expectedDeliveryDate": "2026-12-31",\n  "notes": "Monthly replenishment",\n'
           '  "items": [\n    { "productId": {{productId}}, "quantity": 40, "unitCost": 1.8 },\n    { "productId": {{product2Id}}, "quantity": 20 }\n  ]\n}',
      tests=[setenv("poId", "one('purchaseOrder').id"), expect("one('purchaseOrder').status === 'DRAFT'", "DRAFT"),
             expect("body.message && body.purchaseOrder", "{message, purchaseOrder}"),
             expect("Math.abs(one('purchaseOrder').totalAmount - 132) < 0.001", "40x1.8 + 20x3.0 (default unit cost = price)")]),
    R("Unknown supplier -> 400/404", "POST", "/api/purchase-orders", role="procurement", status=[400, 404],
      body='{ "supplierId": "NOPE-{{runId}}", "items": [ { "productId": {{productId}}, "quantity": 1 } ] }'),
    R("Approve a DRAFT -> 409", "PUT", "/api/purchase-orders/{{poId}}/approve", role="manager", status=409),
    R("Submit for approval", "PUT", "/api/purchase-orders/{{poId}}/submit", role="procurement",
      tests=[expect("one('purchaseOrder').status === 'PENDING_APPROVAL'", "PENDING_APPROVAL")]),
    R("Procurement cannot approve -> 403", "PUT", "/api/purchase-orders/{{poId}}/approve", role="procurement", status=403),
    R("Manager approves", "PUT", "/api/purchase-orders/{{poId}}/approve", role="manager",
      tests=[expect("one('purchaseOrder').status === 'APPROVED'", "APPROVED")]),
    R("Send to supplier", "PUT", "/api/purchase-orders/{{poId}}/send", role="procurement",
      tests=[expect("one('purchaseOrder').status === 'SENT'", "SENT")]),
    R("Open POs for product (internal, admin)", "GET", "/api/purchase-orders/open-count?productId={{productId}}",
      role="admin", tests=[expect("body.openPurchaseOrders >= 1", "PO is open")]),
    R("Manager cannot call internal open-count -> 403", "GET",
      "/api/purchase-orders/open-count?productId={{productId}}", role="manager", status=403),
    R("Product on an open PO cannot be deleted -> 409", "DELETE", "/api/products/{{productId}}", role="manager",
      status=409),
    R("Stock before receiving", "GET", "/api/inventory/{{productId}}", role="warehouse",
      tests=[setenv("stockBeforeReceive", "body.currentStock")]),
    R("Receive partially", "PUT", "/api/purchase-orders/{{poId}}/receive", role="warehouse",
      body='{ "items": [ { "productId": {{productId}}, "quantity": 25 } ] }',
      tests=[expect("one('purchaseOrder').status === 'PARTIALLY_RECEIVED'", "PARTIALLY_RECEIVED")]),
    R("Receiving restocked inventory", "GET", "/api/inventory/{{productId}}", role="warehouse",
      tests=[expect("body.currentStock === Number(pm.environment.get('stockBeforeReceive')) + 25", "+25")]),
    R("Receive more than ordered -> 400", "PUT", "/api/purchase-orders/{{poId}}/receive", role="warehouse", status=[400, 409],
      body='{ "items": [ { "productId": {{productId}}, "quantity": 1000 } ] }'),
    R("Receive the rest", "PUT", "/api/purchase-orders/{{poId}}/receive", role="warehouse",
      body='{ "items": [ { "productId": {{productId}}, "quantity": 15 }, { "productId": {{product2Id}}, "quantity": 20 } ] }',
      tests=[expect("one('purchaseOrder').status === 'RECEIVED'", "RECEIVED")]),
    R("Purchase invoice auto-created", "GET", "/api/invoices?type=PURCHASE&page=0&size=100", role="finance",
      retry="list().some(i => i.purchaseOrderId == pm.environment.get('poId'))"),
    R("Admin links demo supplier login to this supplier", "PUT", "/api/users/{{supplier_username}}", role="admin",
      body={"supplierId": "{{supplierId}}"},
      tests=[expect("one('user').supplierId === pm.environment.get('supplierId')", "supplierId linked"),
             "pm.environment.unset('token_supplier'); // next supplier login carries the supplierId claim"]),
    R("Supplier sees only its own purchase orders", "GET", "/api/purchase-orders?page=0&size=100", role="supplier",
      tests=[expect("list().some(p => p.id == pm.environment.get('poId'))", "sees its PO"),
             expect("list().every(p => p.supplierId === pm.environment.get('supplierId'))", "only own POs")]),
    R("Supplier sees only its own invoices", "GET", "/api/invoices?page=0&size=100", role="supplier",
      tests=[expect("list().some(i => i.purchaseOrderId == pm.environment.get('poId'))", "sees its purchase invoice"),
             expect("list().every(i => i.partyId === pm.environment.get('supplierId'))", "only own invoices")]),
    R("Unlinked supplier account sees no purchase orders", "GET", "/api/purchase-orders?page=0&size=100",
      role="{{unlinkedSupplierToken}}", tests=[expect("list().length === 0", "nothing visible until linked")]),
    R("Unlinked supplier account sees no invoices", "GET", "/api/invoices?page=0&size=100",
      role="{{unlinkedSupplierToken}}", tests=[expect("list().length === 0", "nothing visible until linked")]),
    R("Supplier cannot create purchase orders -> 403", "POST", "/api/purchase-orders", role="supplier", status=403,
      body='{ "supplierId": "{{supplierId}}", "items": [ { "productId": {{productId}}, "quantity": 1 } ] }'),
    R("Cancel received PO -> 409", "PUT", "/api/purchase-orders/{{poId}}/cancel", role="procurement", status=409),
    R("Received purchase orders", "GET", "/api/purchase-orders?status=RECEIVED&page=0&size=50", role="procurement",
      tests=[expect("list().some(p => p.id == pm.environment.get('poId'))", "contains PO")]),
    R("Procurement summary", "GET", "/api/purchase-orders/summary", role="manager",
      tests=[expect("typeof body.openValue === 'number' || typeof body.openValue === 'string'", "openValue reported")]),
    R("Manager drafts a PO", "POST", "/api/purchase-orders", role="manager", status=201,
      body='{ "supplierId": "{{supplierId}}", "items": [ { "productId": {{productId}}, "quantity": 5 } ] }',
      tests=[setenv("sodPoId", "one('purchaseOrder').id")]),
    R("Manager submits own PO", "PUT", "/api/purchase-orders/{{sodPoId}}/submit", role="manager"),
    R("Manager cannot approve own PO (segregation of duties) -> 403", "PUT",
      "/api/purchase-orders/{{sodPoId}}/approve", role="manager", status=403),
    R("Cancel the SoD test PO", "PUT", "/api/purchase-orders/{{sodPoId}}/cancel", role="procurement"),
    R("Drop bread below reorder level", "PUT", "/api/inventory/adjust/{{product2Id}}", role="warehouse",
      body={"newStock": 5, "reason": "Spoilage"}),
    R("Auto-generated replenishment PO (event)", "GET", "/api/purchase-orders?status=DRAFT&page=0&size=100", role="procurement",
      retry="list().some(p => p.autoGenerated && p.items.some(i => i.productId == pm.environment.get('product2Id')))"),
    R("Customer cannot read POs -> 403", "GET", "/api/purchase-orders", role="customer", status=403),
]))

F.append(("09 Recommendations", "Recommendations", [
    R("Recommendations include low-stock bread", "GET", "/api/recommendations", role="manager",
      tests=[expect("list().some(r => r.productId == pm.environment.get('product2Id'))", "bread recommended")]),
    R("Recommendation for bread", "GET", "/api/recommendations/{{product2Id}}", role="manager",
      tests=[expect("body.recommendedQuantity === 95", "fill to capacity (100 - 5)"), expect("body.urgencyLevel", "urgency set")]),
    R("Critical/high alerts", "GET", "/api/recommendations/alerts", role="manager"),
    R("Summary", "GET", "/api/recommendations/summary", role="manager", tests=[expect("body.total >= 1", "at least one")]),
    R("Top products", "GET", "/api/recommendations/top-products?limit=5", role="manager"),
    R("Recent low-stock events", "GET", "/api/recommendations/events", role="manager",
      retry="list().some(e => e.productId == pm.environment.get('product2Id'))"),
    R("Customer cannot read recommendations -> 403", "GET", "/api/recommendations", role="customer", status=403),
]))

F.append(("10 Notifications", "Notifications", [
    R("Manager notifications (low stock)", "GET", "/api/notifications/me?page=0&size=50", role="manager",
      retry="list().some(n => n.type === 'LOW_STOCK')",
      tests=["const n = list().find(n => n.type === 'LOW_STOCK');", setenv("notificationId", "n && n.id")]),
    R("Unread count", "GET", "/api/notifications/me/unread-count", role="manager", tests=[expect("body.count >= 1", ">= 1")]),
    R("Mark one read", "PUT", "/api/notifications/{{notificationId}}/read", role="manager"),
    R("Customer cannot read manager's notification -> 404", "PUT", "/api/notifications/{{notificationId}}/read",
      role="customer", status=[403, 404]),
    R("Mark all read", "PUT", "/api/notifications/me/read-all", role="manager"),
    R("Customer order notifications", "GET", "/api/notifications/me?page=0&size=50", role="customer",
      retry="list().some(n => n.type === 'ORDER' || n.type === 'SHIPMENT')"),
    R("Send manual notification", "POST", "/api/notifications", role="manager", status=201,
      body={"recipient": "{{customer_username}}", "channel": "IN_APP", "type": "SYSTEM", "severity": "INFO",
            "title": "Welcome", "message": "Thanks for shopping with us"}),
    R("All low-stock notifications", "GET", "/api/notifications?type=LOW_STOCK&page=0&size=20", role="manager"),
]))

F.append(("11 Hardening", "Catalog", [
    R("'//' in the URL -> 400", "GET", "/api//products", role="customer", status=400,
      tests=[expect("body.message", "JSON error body")]),
    R("Encoded slash in the URL -> 400", "GET", "/api/products%2F1", role="customer", status=400),
    R("Unsupported Content-Type -> 415", "POST", "/api/products", role="manager", status=415,
      headers={"Content-Type": "text/plain"}, body="name=x"),
    R("Huge page number -> 400", "GET", "/api/purchase-orders?page=2147483647&size=500", role="manager", status=400),
    R("Out-of-range date -> 400", "POST", "/api/invoices", role="finance", status=400,
      body={"type": "SALES", "partyId": "{{customer_username}}", "subtotal": 1, "dueDate": "+10000-01-01"},
      tests=[expect("body.fieldErrors && body.fieldErrors.dueDate", "fieldErrors.dueDate")]),
    R("Lower-case 'bearer' scheme is accepted", "GET", "/api/products/{{product2Id}}", role="customer",
      scheme="bearer"),
]))

F.append(("12 Cleanup & Logout", "Catalog", [
    R("Create throwaway product", "POST", "/api/products", role="manager", status=201,
      body={"name": "Temp {{runId}}", "price": 1.0, "barcode": "TMP{{runId}}", "quantity": 1},
      tests=[setenv("tempProductId", "one('product').id")]),
    R("Delete throwaway product", "DELETE", "/api/products/{{tempProductId}}", role="manager", status=[200, 204]),
    R("Its inventory is removed (event)", "GET", "/api/inventory/{{tempProductId}}", role="warehouse", status=404,
      retry="pm.response.code === 404"),
    R("Logout", "POST", "/api/auth/logout", role="customer"),
]))


# --------------------------------------------------------------------------- writers
START_RUN = R("Start run (fresh runId)", "GET", "/actuator/health",
              pre=["// New unique suffix for names/codes created during this run, so collections can be re-run",
                   "pm.environment.set('runId', String(Date.now()).slice(-8));"],
              tests=[expect("body.status === 'UP'", "gateway is UP")],
              desc="Public. Generates a fresh {{runId}} so every run creates uniquely named data.")


def collection(name, desc, folders):
    items = [{"name": "Setup", "item": [START_RUN.to_item()]}]
    items += [{"name": f, "item": [r.to_item() for r in reqs]} for f, reqs in folders]
    return {
        "info": {"_postman_id": str(uuid.uuid5(uuid.NAMESPACE_URL, "scm/" + name)), "name": name, "description": desc,
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "event": [{"listen": "prerequest", "script": {"type": "text/javascript", "exec": AUTO_LOGIN.split("\n")}}],
        "item": items,
    }


def environment(name, base):
    values = [{"key": "baseUrl", "value": base, "enabled": True}]
    for role, pw in ROLES.items():
        values.append({"key": f"{role}_username", "value": role, "enabled": True})
        values.append({"key": f"{role}_password", "value": pw, "type": "secret", "enabled": True})
    return {"id": str(uuid.uuid5(uuid.NAMESPACE_URL, "scm-env/" + name)), "name": name, "values": values,
            "_postman_variable_scope": "environment"}


def main():
    os.makedirs(os.path.join(OUT, "collections"), exist_ok=True)
    os.makedirs(os.path.join(OUT, "environments"), exist_ok=True)

    def write(path, data):
        with open(os.path.join(OUT, path), "w") as fh:
            json.dump(data, fh, indent=2)
            fh.write("\n")

    write("collections/00-SCM-E2E-Flow.postman_collection.json", collection(
        "SCM Platform - End-to-End Flow",
        "Complete business flow through the API gateway with assertions: auth & RBAC, catalogue, inventory, "
        "warehouses, orders, event-driven shipments/invoices/replenishment, recommendations, notifications. "
        "Run in order (Collection Runner or newman).", [(f, reqs) for f, _, reqs in F]))

    services = []
    for _, svc, _ in F:
        if svc not in services:
            services.append(svc)
    for i, svc in enumerate(services, start=1):
        folders = [(f, reqs) for f, s, reqs in F if s == svc]
        slug = svc.replace(" & ", "-").replace(" ", "-")
        write(f"collections/{i:02d}-{slug}.postman_collection.json", collection(
            f"SCM - {svc}", f"{svc} endpoints (through the API gateway). Ids created by other collections are shared "
                            f"through the environment; run 00-SCM-E2E-Flow first for a fully populated environment.", folders))

    write("environments/SCM-Local.postman_environment.json", environment("SCM Local (gateway :8080)", "http://localhost:8080"))
    write("environments/SCM-Docker.postman_environment.json", environment("SCM Docker Compose", "http://localhost:8080"))
    total = sum(len(r) for _, _, r in F)
    print(f"wrote {1 + len(services)} collections ({total} requests) and 2 environments to {OUT}")


if __name__ == "__main__":
    main()
