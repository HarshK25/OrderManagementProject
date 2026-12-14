package com.ordermanagement.coupon.repository;

import com.ordermanagement.coupon.entity.Coupon;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface CouponRepository extends JpaRepository<Coupon, Long> {
    Optional<Coupon> findByCodeIgnoreCase(String code);

    /**
     * Atomically increments {@code used_count} only if the coupon is active and has not
     * exhausted its {@code usage_limit}. Prevents race conditions under concurrent checkouts.
     *
     * @return number of rows updated (1 if reserved, 0 if limit reached or inactive)
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Coupon c SET c.usedCount = c.usedCount + 1 " +
           "WHERE UPPER(c.code) = UPPER(:code) " +
           "AND c.active = true " +
           "AND (c.usageLimit IS NULL OR c.usedCount < c.usageLimit)")
    int incrementUsageIfAvailable(@Param("code") String code);
}
