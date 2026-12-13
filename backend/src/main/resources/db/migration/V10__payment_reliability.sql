-- ══════════════════════════════════════════════════════════════════
-- V10__payment_reliability.sql
-- 1. Per-user idempotency key on orders (prevents duplicate checkouts)
-- 2. Refund idempotency key on return_requests (prevents double refunds)
-- 3. Index on payments(status, created_at) for reconciliation job
-- ══════════════════════════════════════════════════════════════════

ALTER TABLE orders
    ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(100);

CREATE UNIQUE INDEX IF NOT EXISTS uq_orders_user_idempotency
    ON orders (user_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

ALTER TABLE return_requests
    ADD COLUMN IF NOT EXISTS refund_idempotency_key VARCHAR(100);

CREATE UNIQUE INDEX IF NOT EXISTS uq_return_requests_refund_idemp
    ON return_requests (refund_idempotency_key)
    WHERE refund_idempotency_key IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_payments_status_created_at
    ON payments (status, created_at);
