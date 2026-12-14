# 🛒 ShopVerse — E-Commerce & Order Management Platform

[![CI](https://github.com/HarshK25/OrderManagementProject/actions/workflows/ci.yml/badge.svg)](https://github.com/HarshK25/OrderManagementProject/actions/workflows/ci.yml)
![Coverage](https://img.shields.io/badge/JaCoCo%20Line%20Coverage-37.3%25-blue)
![Tests](https://img.shields.io/badge/Tests-228%20Passing%20(208%20Unit%20%2B%2020%20Testcontainers)-brightgreen)

A production-oriented full-stack e-commerce, multi-vendor, and order management platform built with **Java 21 / Spring Boot 3.3.5**, **PostgreSQL 16**, **Redis 7**, **RabbitMQ 3.13**, **Razorpay**, **Groq AI**, and **React 18**.

🔗 **Repository:** https://github.com/HarshK25/OrderManagementProject

---

## Architecture

```text
React 18 (Vite + Tailwind CSS + Nginx)
   │ HTTP/JSON + JWT
Spring Boot 3.3 API (port 8080)
   ├── PostgreSQL 16 – business data, Flyway migrations (V1–V11), sequences, composite & pg_trgm GIN indexes
   ├── Redis 7       – JWT logout blacklist, OTPs, Bucket4j rate limits, chat memory (TTL), login lockouts, cache & trends
   ├── RabbitMQ 3.13 – 15-min order expiry delay queue, async email retries (10s/60s/DLQ), domain event queues
   ├── Razorpay      – payment gateway (orders, HMAC-SHA256 verification, automated refunds)
   ├── Gmail SMTP    – Thymeleaf HTML transactional emails (OTP, order lifecycle, returns, AI-drafted updates)
   └── Groq AI       – actionable support chatbot, NL search, comparisons, insights, risk analysis, copywriting
```

---

## Tech Stack

| Layer | Technology |
|---|---|
| **Backend** | Java 21, Spring Boot 3.3.5, Maven, Spring Security (Stateless JWT + Refresh Rotation) |
| **Database** | PostgreSQL 16, Flyway Migrations (`V1`–`V11`), Spring Data JPA / Hibernate |
| **Cache & State** | Redis 7 (JWT logout blacklist, OTPs, Bucket4j rate limits, chat sessions, login lockouts, `RedisCacheManager`) |
| **Messaging** | RabbitMQ 3.13 (topic exchanges, queue-level TTL delay queue, 10s/60s retry queues, DLQ) |
| **Payments & Docs** | Razorpay Java SDK (HMAC-SHA256 verification & refunds), OpenPDF (tax invoice PDFs) |
| **Email** | Gmail SMTP + Thymeleaf HTML email templates |
| **AI** | Groq API via Spring WebFlux `WebClient` with deterministic fallbacks |
| **API Docs & Health** | SpringDoc OpenAPI 3 / Swagger UI, Spring Boot Actuator (`health`, `info`, `metrics`) |
| **Frontend** | React 18, Vite, React Router v6, Axios, Tailwind CSS, Recharts, Framer Motion, Lucide Icons |
| **Containers** | Docker Compose (5 services with healthchecks: `postgres`, `redis`, `rabbitmq`, `backend`, `frontend`) |

---

## Features

### Core E-Commerce & Customer Experience
- **JWT Auth & Email OTP:** Access tokens (15 min) + opaque refresh tokens with SHA-256 hashing & atomic rotation, Redis JWT blacklist on logout, 6-digit email OTP registration verification, and password reset.
- **Smart Product Catalog:** Paginated browsing, category/price filtering, Damerau-Levenshtein typo auto-correction, Hinglish-to-English synonym mapping (e.g., *joota → shoes*, *ghadi → watch*), natural-language price phrases (*"shoes under 6000"*), Redis trending search tracking, and personalized recommendations.
- **Shopping & Personalization:** Live cart with stock validation, Wishlist (`/api/wishlist`), Saved Address Book (`/api/addresses`), Verified-Purchase Reviews & Star Distribution (`/api/products/{id}/reviews`), and Frequently Bought Together recommendations.
- **Coupons & Discounts:** Percentage/fixed discount coupons with min-order and max-discount caps (`WELCOME10`, `FLAT200`), validated at checkout and managed by admins.
- **Order Lifecycle & Tracking:** Complete status timeline with courier & `tracking_number` fields, real-time countdown for unpaid orders, In-App Notifications, and on-the-fly **PDF Tax Invoice** downloads (`/api/orders/{id}/invoice`).
- **Razorpay Payments & 7-Day Returns:** Razorpay order creation, HMAC-SHA256 signature verification, server-to-server webhooks (`POST /api/payments/webhook` for `payment.captured` and `refund.processed`), `Idempotency-Key` checkout & refund protection, scheduled payment reconciliation (`PaymentReconciliationJob`), Cash on Delivery (COD) support, and a 7-day post-delivery Return & Automated Razorpay Refund workflow (`RETURN_REQUESTED → RETURN_APPROVED → PICKUP_COMPLETED → REFUNDED`).

### Multi-Vendor Seller Hub
- **Seller Onboarding:** Any authenticated customer can register a store (`/sell`, `POST /api/seller/register`) with business type, optional GSTIN, pickup address, and bank details.
- **Seller Operations:** Dedicated dashboard KPIs, product creation, stock updates, listing pause/resume toggles, AI description generation, and admin seller approval/suspension (`/api/admin/sellers`).

### AI Commerce Suite (Groq API + Deterministic Fallbacks)
- **Actionable Customer Support Chatbot (`POST /api/chat/message`):** Floating widget available across the app; grounded in live PostgreSQL data for signed-in users (tracks real orders, ETAs, tracking numbers, active coupons, and cart items) and can directly execute `"add <product> to cart"` actions.
- **Intent Shopping Search & Product Comparison:** Natural-language search parsing (`/api/products/smart-search`) and side-by-side 2–3 product AI comparison verdicts (`/api/products/compare`).
- **AI Product Description & Review Helpers:** 1-click SEO product description generator for admins and sellers, plus AI review drafting suggestions for buyers (`/api/products/{id}/reviews/ai-suggestions`).
- **Admin AI Insights Assistant (`POST /api/admin/ai/assistant`):** Natural-language store Q&A grounded in live revenue, today's orders, top products, and low-stock SKUs.
- **AI Return-Reason & Risk Analysis (`GET /api/admin/ai/returns-analysis`):** Clusters return reasons and flags repeat cancellation/return-risk accounts.
- **AI Customer Notification Drafter (`POST /api/admin/ai/draft-notification` & `/send-notification`):** Drafts and dispatches personalized in-app notifications and HTML emails for specific orders.

### Admin Command Center
- **Analytics & CSV Export:** Revenue, orders, AOV, return/refund KPIs, interactive charts (`Recharts`), and CSV order export (`/api/admin/analytics/export/orders`).
- **Operations & Governance:** Product/category CRUD, soft delete (`active` toggle), stock adjustments, order status transitions, return approval/pickup triggers, coupon management, user block/unblock, seller verification, and **Audit Logs** (`/api/admin/audit-logs`).

---

## Order State Machine

```text
PENDING_PAYMENT ──► PAID ──► CONFIRMED ──► PACKED ──► SHIPPED ──► OUT_FOR_DELIVERY ──► DELIVERED
       │             │          │           │                                               │
       ├──► CANCELLED◄──────────┴───────────┘  (atomic stock restore)                       ▼
       └──► EXPIRED   (15-min RabbitMQ delay queue + stock restore)               RETURN_REQUESTED
                                                                                   /             \
                                                                       RETURN_APPROVED       RETURN_REJECTED
                                                                              │
                                                                      PICKUP_COMPLETED
                                                                              │
                                                                          REFUNDED  (Razorpay refund API)
```

---

## Engineering Highlights

- **Deadlock-Free Atomic Stock Decrement:** `OrderService.placeOrder` sorts cart items by `productId ASC`, acquires `PESSIMISTIC_WRITE` row locks (`SELECT ... FOR UPDATE`), and executes an atomic `UPDATE products SET stock = stock - qty WHERE id = :id AND stock >= :qty`, rolling back cleanly on insufficient stock.
- **Optimistic Concurrency & Lock-Free Order Numbers:** `Product` carries a `@Version` column (`V7`) against lost admin updates, and order numbers use PostgreSQL's lock-free `order_number_seq` sequence (`V7`).
- **Queue-Level TTL Order Expiry:** Unpaid orders route through a RabbitMQ dead-letter delay queue (`O(1)` head eviction instead of per-message scanning). `OrderExpiryConsumer` locks the order row with `PESSIMISTIC_WRITE` so duplicate deliveries cannot double-expire or double-restore stock.
- **Post-Commit Domain Events & Idempotent Consumers:** Domain events publish via `@TransactionalEventListener(AFTER_COMMIT)` so consumers never read uncommitted data. `EmailConsumer` deduplicates deliveries via a unique `processed_events` insert and retries failed SMTP sends across `10s` and `60s` delay queues before routing to a DLQ.

---

## Running Locally

### Prerequisites
- Docker Desktop, Java 21, Node 20

### Quick Start (Docker — recommended)
```bash
# 1. Copy and configure environment variables
cp .env.example .env
# Edit .env with strong JWT_SECRET, ADMIN_EMAIL/ADMIN_PASSWORD, RAZORPAY keys, Gmail credentials, and GROQ_API_KEY

# 2. Build and start all 5 services
docker compose up --build

# App         → http://localhost
# API Docs    → http://localhost:8080/swagger-ui.html
# Actuator    → http://localhost:8080/actuator/health
# RabbitMQ UI → http://localhost:15672
```

### Local Dev (without Docker for app processes)
```bash
# 1. Start PostgreSQL, Redis, and RabbitMQ
docker compose up postgres redis rabbitmq -d

# 2. Run Backend (Windows PowerShell)
cd backend
./mvnw.cmd spring-boot:run -Dspring-boot.run.profiles=dev

# 3. Run Frontend
cd frontend
npm install
npm run dev    # → http://localhost:5173
```

---

## Testing, Concurrency Proof & CI/CD

- **Unit Tests (`./mvnw test`):** `208` tests passing — covers `OrderServiceTest` (6 Mockito service tests), `OrderStateMachineTest` (197 parameterized tests exhausting all `14 × 14` `OrderStatus` transitions and audit history), `ChatbotServiceTest` (3 tests for Redis chat session TTL & prompt-injection/length guards), and `CouponServiceTest` (2 atomic coupon reservation tests).
- **Testcontainers Integration & Concurrency (`./mvnw verify`):** `20` integration tests running against real **PostgreSQL 16**, **Redis 7**, and **RabbitMQ 3.13** containers:
  - **100-Thread Concurrency Test (`StockConcurrencyIntegrationTest`):** Fires 100 simultaneous checkout threads against 10 units of stock and verifies **exactly 10 orders succeed**, **90 fail with `InsufficientStockException`**, and final stock is `0`.
  - **End-to-End Lifecycle (`OrderLifecycleIntegrationTest`):** Verifies order placement, real HMAC-SHA256 Razorpay signature verification & idempotency, RabbitMQ delay-queue TTL expiry + atomic stock restore, order cancellation, 7-day return/refund workflow, and Redis JWT blacklisting.
  - **Payment Reliability (`PaymentReliabilityIntegrationTest`):** Verifies `payment.captured` & `refund.processed` webhooks with `X-Razorpay-Signature` HMAC validation, `Idempotency-Key` duplicate-order prevention on `POST /api/orders`, refund idempotency, and `PaymentReconciliationJob`.
  - **Index & Query Plan Verification (`DatabaseIndexIntegrationTest`):** Verifies `pg_trgm` GIN trigram search indexes, composite `orders`/`products`/`payments`/`order_items` indexes (`V11`), `EXPLAIN` planner usage, and N+1-free bulk review aggregation.
  - **Security & Coupon Concurrency (`SecurityHardeningIntegrationTest`):** Verifies Bucket4j + Redis `429` rate limiting on `/api/chat/message` & `/api/auth/login`, Redis-backed chat session TTL & prompt-injection rejection, 5-attempt `423 ACCOUNT_LOCKED` lockout, 20-thread atomic coupon limit (`usageLimit=3` -> exactly 3 redemptions & rollback of rejected checkouts), and HTTP security headers + `dev`-only `/api/test/**` access.
- **Coverage & CI (`.github/workflows/ci.yml`):** Merged JaCoCo report generated at `backend/target/site/jacoco/index.html` (`37.3%` line / `35.7%` instruction across the core backend), plus automated Maven `verify`, Vite frontend build, and backend/frontend Docker image builds on every push.

---

## Key Environment Variables

| Variable | Description |
|---|---|
| `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD` | PostgreSQL 16 database configuration |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | Redis 7 connection settings |
| `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD` | RabbitMQ 3.13 broker settings |
| `JWT_SECRET` | HS512 signing key (≥ 512-bit — generate with `openssl rand -base64 64`) |
| `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET` | Razorpay test/live API credentials and webhook HMAC secret |
| `MAIL_USERNAME`, `MAIL_PASSWORD` | Gmail address and 16-character App Password |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_NAME` | Seeded admin account configured via `.env` |
| `PAYMENT_WINDOW_MINUTES` | Unpaid order expiry window in minutes (default: `15`) |
| `GROQ_API_KEY` | Groq API key for AI commerce & assistant features |
| `CORS_ALLOWED_ORIGINS` | Comma-separated allowed frontend origins |

---

## API Overview

| Domain | Key Endpoints |
|---|---|
| **Auth** | `POST /api/auth/register`, `/register/send-otp`, `/register/verify-otp`, `/login`, `/refresh`, `/logout`, `/forgot-password`, `/reset-password` |
| **Catalog & Search** | `GET /api/products`, `/trending-searches`, `/recommendations`, `/smart-search`, `/compare`, `/{id}/frequently-bought-together`, `GET /api/categories` |
| **Cart, Wishlist & Addresses** | `GET/POST/PUT/DELETE /api/cart/**`, `GET/POST/DELETE /api/wishlist/**`, `GET/POST/PUT/DELETE /api/addresses/**` |
| **Coupons & Notifications** | `GET /api/coupons/validate`, `GET /api/notifications`, `PATCH /api/notifications/read-all` |
| **Orders & Invoices** | `POST /api/orders`, `GET /api/orders/me`, `GET /api/orders/{id}`, `PATCH /api/orders/{id}/cancel`, `GET /api/orders/{id}/invoice` |
| **Payments & Returns** | `POST /api/payments/create/{orderId}`, `/verify`, `/webhook`, `POST/GET /api/orders/{orderId}/return` |
| **Reviews** | `GET/POST /api/products/{productId}/reviews`, `/summary`, `/can-review`, `/ai-suggestions` |
| **Seller Hub** | `GET /api/seller/me`, `POST /api/seller/register`, `/products`, `/ai/generate-description`, `PATCH /api/seller/products/{id}/stock`, `/toggle-active` |
| **AI — Public Chat** | `POST /api/chat/message` |
| **Admin — Ops & AI** | `/api/admin/products/**`, `/orders/**`, `/returns/**`, `/coupons/**`, `/users/**`, `/sellers/**`, `/analytics/**`, `/audit-logs`, `/ai/**` |

Interactive OpenAPI documentation: **`http://localhost:8080/swagger-ui.html`**

---

## Roadmap

### Completed
- [x] Stateless JWT Authentication, Refresh Token Rotation, Email OTP & Redis Logout Blacklist
- [x] Smart Catalog (Hinglish Synonyms, Typo Correction, NL Price Search, Redis Trending Searches)
- [x] Deadlock-Free Atomic Stock Management, Cart, Wishlist, Coupons & Saved Address Book
- [x] Razorpay Payments (HMAC-SHA256), RabbitMQ 15-Min Order Expiry & Async Email Retry/DLQ
- [x] Courier & Tracking Number Integration + On-the-Fly PDF Tax Invoices (OpenPDF)
- [x] 7-Day Return & Automated Razorpay Refund Workflow
- [x] Verified-Purchase Product Reviews & Rating Summaries
- [x] Multi-Vendor Seller Hub (Onboarding, Store KPIs, Stock & AI Copywriting)
- [x] AI Commerce Suite (Actionable Chatbot, Product Comparison, Admin AI Insights, Return-Risk Clustering, AI Notification Drafter)
- [x] Admin Command Center (Analytics Dashboard, CSV Export, Audit Logs, User/Seller/Coupon Management)
- [x] Testcontainers Integration Suite (Postgres, Redis, RabbitMQ) + 100-Thread Stock Concurrency Test + GitHub Actions CI & JaCoCo Coverage
- [x] Razorpay Webhooks (`payment.captured`, `refund.processed`), Payment/Order Idempotency Keys & Reconciliation Job
- [x] Bucket4j + Redis Rate Limiting, Redis-Backed Chat Session Memory (with TTL), Security Headers & Account Lockout

### Planned (Production Hardening)
- [ ] Transactional Outbox Pattern & DLQ Depth Monitoring
- [ ] Prometheus + Grafana Observability Stack, Correlation-ID JSON Logging & `k6` Load-Test Benchmarks
