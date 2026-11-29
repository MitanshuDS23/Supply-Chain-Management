# Supply Chain Management — Frontend (React + Vite)

A single-page management console for the Spring Boot supply-chain platform.
Built with **React 18**, **Vite**, **React Router**, **Axios**, **Recharts** and **lucide-react**.
All traffic goes through the **API gateway** with a **JWT**; what you see depends on your role.

## Features

| Page | Who sees it | What it does |
|---|---|---|
| **Sign in / Sign up** | everyone | Login with username *or* email; self sign-up as Customer or Supplier; demo accounts listed |
| **Dashboard** | everyone | KPIs from the endpoints your role may call (403s are tolerated), order and category charts, low-stock or notification feed |
| **Notifications** | everyone | Header bell with unread count (polled every 30 s); inbox with mark read / mark all read; managers also see all notifications, can filter, delete and send |
| **Products** | everyone (write: Manager, Procurement) | Catalog CRUD; create with initial stock, reorder level and max capacity |
| **Suppliers** | staff (write: Manager, Procurement) | CRUD, auto `SUP-xxxx` ids, click-to-rate stars |
| **Orders** / **My orders** | staff, customers | Multi-item orders with shipping address; accept → ship (assign agent) → deliver; cancel; shipment tracking per order |
| **Inventory** | staff (write: Manager, Warehouse) | Restock / reduce / release / adjust, reorder level and daily use, low-stock badges, transaction history drawer with sales rate |
| **Warehouses** | everyone (sites: Manager; stock and transfers: Manager, Warehouse) | Warehouse CRUD, utilization bars, stock per warehouse (receive / pick / adjust), transfers (request / dispatch / complete / cancel) |
| **Shipments** / **Track shipments** | logistics roles, customers | List and filter, create, assign agent, status updates with location and notes, tracking timeline, track by number |
| **Purchase orders** | Manager, Procurement, Warehouse, Finance, Supplier | Summary cards, filters, create and edit drafts, submit → approve → send → receive (per item) → cancel |
| **Recommendations** | staff | Urgency summary, restock suggestions (restock or raise a PO in one click), top products, recent stock alerts |
| **Invoices** | Finance, Manager (customers and suppliers see their own) | Summary cards, filters, create, record payments, payment history, cancel, run the overdue check |
| **Users** | Admin, Manager (write: Admin) | Search, filter by role, paging; create with role, edit, change role, activate or deactivate, reset password, delete; link a Supplier account to its supplier record |
| **My account** (header) | everyone | Edit your name and email, change your password |

Navigation entries and write buttons are hidden when your role cannot use them. The rules mirror
`Authz` in `docs/ARCHITECTURE.md` §3 (`src/auth/roles.js`); the backend enforces the same rules.

## Prerequisites

- Node.js 18+
- The backend running: Eureka, the **API gateway on :8080** and the services you want to use
  (see `docs/ARCHITECTURE.md` and the backend README). Pages whose service is down show a
  "Could not load …" message with a Retry button; the rest of the app keeps working.

## Run

```bash
npm install
npm run dev          # http://localhost:3000
```

Log in with the bootstrap admin from the root `.env` (`ADMIN_USERNAME` / `ADMIN_PASSWORD`). No accounts are built
into the UI or the backend; demo accounts for every role come from `infra/seed/demo-users.json` when user-service runs
with `SEED_USERS_FILE` pointing at it (see the root README).

## How it talks to the backend

- Every call uses a gateway path: `/api/auth`, `/api/users`, `/api/products`, `/api/suppliers`,
  `/api/inventory`, `/api/orders`, `/api/recommendations`, `/api/purchase-orders`, `/api/warehouses`,
  `/api/transfers`, `/api/shipments`, `/api/invoices`, `/api/notifications`.
- **Dev:** Axios uses a relative base URL and `vite.config.js` proxies `/api/**` to the gateway
  (default `http://localhost:8080`, override with `GATEWAY_URL=http://host:port npm run dev`).
  The browser only talks to the Vite origin, so no CORS setup is needed.
- **Docker (nginx):** the bundled `nginx.conf` proxies `/api/` to the gateway on the same origin and keeps the
  browser's `Host` (with port), so the UI works on any host or port without CORS settings. It overwrites
  `X-Forwarded-For`/`X-Real-IP` with the real client address, which the gateway uses for per-client login rate
  limits.
- **Other deployments:** set `VITE_API_BASE_URL` at build time (see `.env.example`), e.g.
  `VITE_API_BASE_URL=https://api.example.com npm run build`. The gateway must then allow the UI's
  origin: set `CORS_ALLOWED_ORIGINS` (comma separated) for the gateway. Services never see the browser's
  `Origin` header (the gateway removes it), so they need no CORS change.

### Authentication

- `POST /api/auth/login` returns `{token, user, …}`. The token and the user are kept in
  `localStorage` (`scm_token`, `scm_user`); all storage access is wrapped in try/catch, so the app
  still works when storage is blocked (the session then lasts until the page is reloaded).
- An Axios request interceptor adds `Authorization: Bearer <token>`.
- A response interceptor reacts to **401** (except on the login and signup calls): it clears the
  session and the router sends you to `/login`, remembering the page you were on.
- The session also ends when the JWT's `exp` passes. Roles come from the token's `roles` claim.
- Backend errors are `{status, message, fieldErrors?}`; toasts show the message and each field error.

## Build

```bash
npm run build      # outputs to dist/
npm run preview    # serves dist/ on :3000 with the same /api proxy
```

## Project structure

```
src/
  api/client.js            Axios instance, auth interceptors, error helpers, one wrapper per endpoint
  auth/roles.js            Roles, Authz groups, page access rules, demo accounts
  context/AuthContext.jsx  Session state (token + user), login / logout, JWT expiry, 401 handling
  hooks.js                 useLoader (race-free data loading), useDebounced
  components/              Layout (role-aware nav, header), NotificationBell, AccountModal,
                           AuthShell, Toast, UI kit (ui.jsx: tables, modals, drawer, pager, badges…)
  pages/                   Login, Signup, Dashboard, Products, Suppliers, Inventory, Orders,
                           Recommendations, PurchaseOrders, Warehouses, Shipments, Invoices,
                           Notifications, Users
```
