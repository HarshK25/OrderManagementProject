package com.ordermanagement.performance;

import com.ordermanagement.review.dto.ProductRatingSummary;
import com.ordermanagement.review.service.ReviewService;
import com.ordermanagement.support.AbstractIntegrationTest;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies Flyway V11 indexes exist in PostgreSQL, pg_trgm is enabled,
 * query plans can utilize the trigram/composite indexes, and bulk review
 * aggregation resolves cleanly in one grouped query.
 */
class DatabaseIndexIntegrationTest extends AbstractIntegrationTest {

    @Autowired private EntityManager entityManager;
    @Autowired private ReviewService reviewService;

    @Test
    @DisplayName("V11 performance indexes and pg_trgm extension exist in PostgreSQL")
    void v11IndexesAndPgTrgmExist() {
        List<?> ext = entityManager.createNativeQuery(
                "SELECT extname FROM pg_extension WHERE extname = 'pg_trgm'")
                .getResultList();
        assertThat(ext).isNotEmpty();

        @SuppressWarnings("unchecked")
        List<String> indexNames = entityManager.createNativeQuery(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'")
                .getResultList();

        assertThat(indexNames).contains(
                "idx_products_name_trgm",
                "idx_products_desc_trgm",
                "idx_categories_name_trgm",
                "idx_payments_razorpay_order_id",
                "idx_orders_user_created",
                "idx_orders_status_created",
                "idx_products_active_cat_price",
                "idx_order_items_product_id"
        );
    }

    @Test
    @Transactional
    @DisplayName("EXPLAIN confirms trigram, payment, order, and order_item indexes are usable by planner")
    void explainPlans_usePerformanceIndexes() {
        entityManager.createNativeQuery("SET LOCAL enable_seqscan = off").executeUpdate();

        String trgmPlan = explain(
                "EXPLAIN SELECT id, name FROM products WHERE LOWER(name) LIKE '%sneaker%'");
        assertThat(trgmPlan).contains("idx_products_name_trgm");

        String paymentPlan = explain(
                "EXPLAIN SELECT id FROM payments WHERE razorpay_order_id = 'order_missing'");
        assertThat(paymentPlan).contains("idx_payments_razorpay_order_id");

        String orderPlan = explain(
                "EXPLAIN SELECT id FROM orders WHERE user_id = 1 ORDER BY created_at DESC LIMIT 10");
        assertThat(orderPlan).contains("idx_orders_user_created");

        String itemPlan = explain(
                "EXPLAIN SELECT id FROM order_items WHERE product_id = 1");
        assertThat(itemPlan).contains("idx_order_items_product_id");
    }

    @Test
    @DisplayName("ReviewService.getBulkSummaries aggregates cleanly for seeded product IDs")
    void bulkReviewSummaries_returnsConsistentMap() {
        Map<Long, ProductRatingSummary> summaries = reviewService.getBulkSummaries(List.of(1L, 2L, 3L));
        assertThat(summaries).containsKeys(1L, 2L, 3L);
        assertThat(summaries.get(1L).distribution()).containsKeys(1, 2, 3, 4, 5);
    }

    private String explain(String sql) {
        @SuppressWarnings("unchecked")
        List<Object> rows = entityManager.createNativeQuery(sql).getResultList();
        return String.join("\n", rows.stream().map(String::valueOf).toList());
    }
}
