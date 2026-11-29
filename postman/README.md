# Postman collections

Everything goes through the **API gateway** (`http://localhost:8080`). Import this whole folder into
Postman (*Import → Folder*) to get every collection plus the environments.

| File | What it is |
|---|---|
| `collections/00-SCM-E2E-Flow.postman_collection.json` | The complete business flow (158 requests, with assertions): auth & RBAC → suppliers/products → inventory → warehouses & transfers → orders → event-driven shipment → delivery → invoices & payments → purchase orders & receiving → automatic replenishment PO → recommendations → notifications. Run it top-to-bottom with the Collection Runner or newman. |
| `collections/01-Auth-Users …` to `10-Notifications …` | One collection per service, built from the same requests and grouped by service, for exploring or debugging a single service. |
| `environments/SCM-Local.postman_environment.json` | `baseUrl=http://localhost:8080` + demo credentials for every role |
| `environments/SCM-Docker.postman_environment.json` | Same for `docker compose up` |

## Authentication

You never have to copy tokens by hand. Each request declares the role it runs as through its header,
`Authorization: Bearer {{token_<role>}}` (for example `{{token_manager}}`). A collection-level pre-request script
logs in as that role (`<role>_username` / `<role>_password` from the environment) through
`POST /api/auth/login` and caches the JWT until shortly before it expires.

The collections log in with the demo accounts of `infra/seed/demo-users.json`: start user-service with
`SEED_USERS_FILE` pointing at that file (see the main README), and set the admin password in the environment
to your `ADMIN_PASSWORD`.

## Shared ids

Ids created along the way (`supplierId`, `productId`, `orderId`, `shipmentId`, `invoiceId`, `poId`, …) are
stored in the **environment**, so every collection can use them. Run `00-SCM-E2E-Flow` once to fill them all.
Steps that depend on Kafka events (an auto-created shipment or invoice, a replenishment PO, a notification)
retry for up to 30 seconds.

## Run from the command line

```bash
npx newman@6 run postman/collections/00-SCM-E2E-Flow.postman_collection.json \
  -e postman/environments/SCM-Local.postman_environment.json
```

## Regenerate

The collections are generated from one request catalogue, so they stay consistent with
`docs/ARCHITECTURE.md`:

```bash
python3 scripts/generate-postman.py
```
