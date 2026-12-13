package com.ordermanagement.payment.repository;

import com.ordermanagement.order.entity.Order;
import com.ordermanagement.order.entity.OrderStatus;
import com.ordermanagement.payment.entity.Payment;
import com.ordermanagement.payment.entity.PaymentStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, Long> {

    /** Used by the idempotency guard to detect duplicate payment verifications. */
    Optional<Payment> findByRazorpayPaymentId(String razorpayPaymentId);

    /** Find the pending payment created by POST /api/payments/create/{orderId}. */
    Optional<Payment> findByRazorpayOrderId(String razorpayOrderId);

    /** Delete all payment records for an order (called before order deletion to satisfy FK). */
    void deleteByOrder(Order order);

    /** Find the verified (SUCCESS) payment for a given order — used for Razorpay refunds. */
    Optional<Payment> findByOrderIdAndStatus(Long orderId, PaymentStatus status);

    /** Find stale INITIATED payments whose orders are still PENDING_PAYMENT for reconciliation. */
    @Query("""
            SELECT p FROM Payment p
            JOIN FETCH p.order o
            WHERE p.status = :paymentStatus
              AND o.status = :orderStatus
              AND p.createdAt < :cutoff
            ORDER BY p.createdAt ASC
            """)
    List<Payment> findStaleInitiatedPayments(@Param("paymentStatus") PaymentStatus paymentStatus,
                                             @Param("orderStatus") OrderStatus orderStatus,
                                             @Param("cutoff") LocalDateTime cutoff);
}
