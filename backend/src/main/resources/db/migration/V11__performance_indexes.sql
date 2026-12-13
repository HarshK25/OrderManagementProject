-- ══════════════════════════════════════════════════════════════════
-- V11__performance_indexes.sql
-- 1. pg_trgm GIN trigram indexes so ProductSpec LIKE '%term%' queries use indexes
-- 2. Index on payments(razorpay_order_id) for /verify, webhooks, reconciliation
-- 3. Composite & partial indexes for paginated customer/admin orders and catalog
-- 4. Index on order_items(product_id) for reviews, analytics, and co-occurrence
-- ══════════════════════════════════════════════════════════════════

CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- ── Trigram indexes for substring search (LOWER(...) LIKE '%...%') ─
CREATE INDEX IF NOT EXISTS idx_products_name_trgm
    ON products USING gin (LOWER(name) gin_trgm_ops);

CREATE INDEX IF NOT EXISTS idx_products_desc_trgm
    ON products USING gin (LOWER(COALESCE(description, '')) gin_trgm_ops);

CREATE INDEX IF NOT EXISTS idx_categories_name_trgm
    ON categories USING gin (LOWER(name) gin_trgm_ops);

-- ── Payments lookup by Razorpay order ID ───────────────────────────
CREATE INDEX IF NOT EXISTS idx_payments_razorpay_order_id
    ON payments (razorpay_order_id);

-- ── Composite & partial indexes for hot sorted/filtered pages ──────
CREATE INDEX IF NOT EXISTS idx_orders_user_created
    ON orders (user_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_orders_status_created
    ON orders (status, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_products_active_cat_price
    ON products (category_id, price)
    WHERE active = true;

-- ── Order items join/filter by product ─────────────────────────────
CREATE INDEX IF NOT EXISTS idx_order_items_product_id
    ON order_items (product_id);
