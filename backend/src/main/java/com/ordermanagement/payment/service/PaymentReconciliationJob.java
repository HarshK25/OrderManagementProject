package com.ordermanagement.payment.service;

import com.ordermanagement.config.AppProperties;
import com.ordermanagement.order.entity.OrderStatus;
import com.ordermanagement.payment.entity.Payment;
import com.ordermanagement.payment.entity.PaymentStatus;
import com.ordermanagement.payment.repository.PaymentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Periodically reconciles stale INITIATED payments whose orders are still
 * PENDING_PAYMENT against Razorpay's API, recovering orders where both the
 * client callback and webhook were missed.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PaymentReconciliationJob {

    private final PaymentRepository paymentRepository;
    private final RazorpayGateway razorpayGateway;
    private final PaymentService paymentService;
    private final AppProperties appProperties;

    @Scheduled(fixedDelayString = "${app.payment.reconcile-interval-ms:120000}")
    public void reconcilePendingPayments() {
        long minAgeSeconds = Math.max(0, appProperties.getPayment().getReconcileMinAgeSeconds());
        LocalDateTime cutoff = LocalDateTime.now().minusSeconds(minAgeSeconds);

        List<Payment> stale = paymentRepository.findStaleInitiatedPayments(
                PaymentStatus.INITIATED, OrderStatus.PENDING_PAYMENT, cutoff);

        if (stale.isEmpty()) {
            return;
        }

        log.info("Reconciling {} stale INITIATED payment(s) against Razorpay", stale.size());
        for (Payment p : stale) {
            try {
                Optional<String> capturedId = razorpayGateway.findCapturedPaymentId(p.getRazorpayOrderId());
                if (capturedId.isPresent()) {
                    log.info("Reconciliation found captured payment {} for order {}",
                            capturedId.get(), p.getOrder().getOrderNumber());
                    paymentService.markOrderPaid(
                            p.getRazorpayOrderId(),
                            capturedId.get(),
                            "reconciliation",
                            false
                    );
                }
            } catch (Exception ex) {
                log.warn("Reconciliation failed for razorpayOrderId={}: {}",
                        p.getRazorpayOrderId(), ex.getMessage());
            }
        }
    }
}
