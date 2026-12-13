package com.ordermanagement.payment.service;

import com.ordermanagement.common.exception.BadRequestException;
import com.ordermanagement.common.exception.ConflictException;
import com.ordermanagement.common.exception.ResourceNotFoundException;
import com.ordermanagement.config.AppProperties;
import com.ordermanagement.order.entity.Order;
import com.ordermanagement.order.entity.OrderStatus;
import com.ordermanagement.order.repository.OrderRepository;
import com.ordermanagement.payment.dto.CreatePaymentResponse;
import com.ordermanagement.payment.dto.PaymentVerifyResponse;
import com.ordermanagement.payment.dto.VerifyPaymentRequest;
import com.ordermanagement.payment.entity.Payment;
import com.ordermanagement.payment.entity.PaymentStatus;
import com.ordermanagement.payment.repository.PaymentRepository;
import com.ordermanagement.returns.entity.ReturnRequest;
import com.ordermanagement.returns.repository.ReturnRepository;
import com.ordermanagement.user.entity.User;
import com.razorpay.RazorpayException;
import com.razorpay.Utils;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONObject;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * Razorpay payment integration.
 *
 * Flow:
 *  1. POST /api/payments/create/{orderId}
 *     - Validates the order belongs to the caller and is PENDING_PAYMENT and not expired.
 *     - Calls Razorpay API to create an order (in paise).
 *     - Stores a Payment row with status INITIATED and razorpayOrderId.
 *     - Returns key_id, razorpay_order_id, amount — the frontend opens the popup with these.
 *
 *  2. POST /api/payments/verify
 *     - Frontend sends razorpay_order_id, razorpay_payment_id, razorpay_signature.
 *     - We verify the HMAC-SHA256 signature: HMAC(razorpayOrderId + "|" + razorpayPaymentId, keySecret).
 *     - If valid, lock the order row and move PENDING_PAYMENT → PAID (idempotent — unique constraint
 *       on razorpay_payment_id, and status check under lock).
 *     - Edge case: if the order is already EXPIRED, log it clearly (a refund flow would go here).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentService {

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final ReturnRepository returnRepository;
    private final AppProperties appProperties;
    private final RazorpayGateway razorpayGateway;
    private final EntityManager entityManager;
    private final ApplicationEventPublisher eventPublisher;

    // ── Create Razorpay order ─────────────────────────────────────────

    @Transactional
    public CreatePaymentResponse createPayment(User user, Long orderId) {
        Order order = orderRepository.findByIdAndUserWithDetails(orderId, user)
                .orElseThrow(() -> new ResourceNotFoundException("Order", orderId));

        if (order.getStatus() != OrderStatus.PENDING_PAYMENT) {
            throw new BadRequestException("Order " + order.getOrderNumber()
                    + " is not in PENDING_PAYMENT state (current: " + order.getStatus() + ")");
        }

        if (order.getExpiresAt() != null && LocalDateTime.now().isAfter(order.getExpiresAt())) {
            throw new BadRequestException("Payment window for order " + order.getOrderNumber()
                    + " has expired. Please place a new order.");
        }

        // Amount in paise (Razorpay uses the smallest currency unit)
        long amountPaise = order.getTotal()
                .multiply(BigDecimal.valueOf(100))
                .longValue();

        try {
            AppProperties.Razorpay rzConfig = appProperties.getRazorpay();
            String razorpayOrderId = razorpayGateway.createOrder(amountPaise, order.getOrderNumber());

            // Persist a payment record
            Payment payment = Payment.builder()
                    .order(order)
                    .razorpayOrderId(razorpayOrderId)
                    .amount(order.getTotal())
                    .status(PaymentStatus.INITIATED)
                    .build();
            paymentRepository.save(payment);

            log.info("Razorpay order created: {} for order {}", razorpayOrderId, order.getOrderNumber());

            return new CreatePaymentResponse(
                    rzConfig.getKeyId(),
                    razorpayOrderId,
                    order.getTotal(),
                    "INR",
                    order.getOrderNumber()
            );

        } catch (RazorpayException e) {
            log.error("Razorpay order creation failed for orderId={}: {}", orderId, e.getMessage());
            throw new BadRequestException("Payment gateway error: " + e.getMessage());
        }
    }

    // ── Verify payment signature ──────────────────────────────────────

    @Transactional
    public PaymentVerifyResponse verifyPayment(VerifyPaymentRequest request) {
        // 1. Verify HMAC-SHA256 signature
        AppProperties.Razorpay rzConfig = appProperties.getRazorpay();
        String payload = request.razorpayOrderId() + "|" + request.razorpayPaymentId();

        boolean signatureValid;
        try {
            signatureValid = Utils.verifySignature(payload, request.razorpaySignature(), rzConfig.getKeySecret());
        } catch (RazorpayException e) {
            log.warn("Signature verification threw exception: {}", e.getMessage());
            signatureValid = false;
        }

        if (!signatureValid) {
            log.warn("Invalid Razorpay signature for paymentId={}", request.razorpayPaymentId());
            throw new BadRequestException("Payment signature verification failed");
        }

        return markOrderPaid(
                request.razorpayOrderId(),
                request.razorpayPaymentId(),
                "razorpay",
                true
        );
    }

    /**
     * Handles server-to-server Razorpay webhooks (payment.captured, refund.processed)
     * authenticated by X-Razorpay-Signature HMAC-SHA256 verification.
     */
    @Transactional
    public Map<String, Object> handleWebhook(String rawPayload, String signature) {
        String webhookSecret = appProperties.getRazorpay().getWebhookSecret();
        if (webhookSecret == null || webhookSecret.isBlank()) {
            throw new BadRequestException("Razorpay webhook secret is not configured");
        }
        if (signature == null || signature.isBlank()) {
            throw new BadRequestException("Missing X-Razorpay-Signature header");
        }

        boolean signatureValid;
        try {
            signatureValid = Utils.verifyWebhookSignature(rawPayload, signature, webhookSecret);
        } catch (RazorpayException e) {
            log.warn("Razorpay webhook signature verification threw exception: {}", e.getMessage());
            signatureValid = false;
        }
        if (!signatureValid) {
            log.warn("Invalid Razorpay webhook signature rejected");
            throw new BadRequestException("Invalid Razorpay webhook signature");
        }

        JSONObject root = new JSONObject(rawPayload);
        String event = root.optString("event", "");
        JSONObject payload = root.optJSONObject("payload");

        if ("payment.captured".equals(event) && payload != null) {
            JSONObject paymentWrapper = payload.optJSONObject("payment");
            JSONObject entity = paymentWrapper != null ? paymentWrapper.optJSONObject("entity") : null;
            if (entity == null) {
                throw new BadRequestException("Malformed payment.captured webhook payload");
            }
            String rzOrderId = entity.optString("order_id", "");
            String rzPaymentId = entity.optString("id", "");
            if (rzOrderId.isBlank() || rzPaymentId.isBlank()) {
                throw new BadRequestException("Webhook payment entity missing order_id or id");
            }
            PaymentVerifyResponse res = markOrderPaid(rzOrderId, rzPaymentId, "razorpay-webhook", false);
            return Map.of("status", "processed", "event", event, "message", res.message());
        }

        if ("refund.processed".equals(event) && payload != null) {
            JSONObject refundWrapper = payload.optJSONObject("refund");
            JSONObject entity = refundWrapper != null ? refundWrapper.optJSONObject("entity") : null;
            if (entity == null) {
                throw new BadRequestException("Malformed refund.processed webhook payload");
            }
            String rzRefundId = entity.optString("id", "");
            String rzPaymentId = entity.optString("payment_id", "");
            long amountPaise = entity.optLong("amount", 0L);
            if (rzRefundId.isBlank() || rzPaymentId.isBlank()) {
                throw new BadRequestException("Webhook refund entity missing id or payment_id");
            }
            reconcileRefundWebhook(rzPaymentId, rzRefundId, amountPaise);
            return Map.of("status", "processed", "event", event, "refundId", rzRefundId);
        }

        log.debug("Ignoring unhandled Razorpay webhook event={}", event);
        return Map.of("status", "ignored", "event", event);
    }

    /**
     * Shared idempotent payment capture handler used by client /verify,
     * server-to-server webhook payment.captured, and the scheduled reconciliation job.
     */
    @Transactional
    public PaymentVerifyResponse markOrderPaid(
            String razorpayOrderId,
            String razorpayPaymentId,
            String source,
            boolean throwOnExpired) {

        // 1. Idempotency — reject/short-circuit duplicate payment IDs early
        if (paymentRepository.findByRazorpayPaymentId(razorpayPaymentId).isPresent()) {
            log.info("Duplicate payment capture ({}) for paymentId={} — already processed",
                    source, razorpayPaymentId);
            return new PaymentVerifyResponse(true, "Payment already recorded");
        }

        // 2. Find the payment record by Razorpay order ID
        Payment payment = paymentRepository.findByRazorpayOrderId(razorpayOrderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment with razorpayOrderId "
                        + razorpayOrderId + " not found"));

        // 3. Lock the order row to serialize client callback, webhook, expiry, and reconciliation
        Order order = entityManager.find(Order.class, payment.getOrder().getId(),
                LockModeType.PESSIMISTIC_WRITE);

        // 4. Handle edge case: payment arrived after order expired
        if (order.getStatus() == OrderStatus.EXPIRED) {
            log.warn("Payment {} ({}) arrived for EXPIRED order {} — flagging for refund review",
                    razorpayPaymentId, source, order.getOrderNumber());
            payment.setRazorpayPaymentId(razorpayPaymentId);
            payment.setStatus(PaymentStatus.FAILED);
            paymentRepository.save(payment);
            if (throwOnExpired) {
                throw new ConflictException("Order " + order.getOrderNumber()
                        + " has expired. Please contact support for refund.");
            }
            return new PaymentVerifyResponse(false, "Order expired before payment capture; flagged for refund");
        }

        // 5. Only accept if PENDING_PAYMENT (idempotency guard under lock)
        if (order.getStatus() != OrderStatus.PENDING_PAYMENT) {
            log.info("Order {} already in status {} — ignoring capture from {}",
                    order.getOrderNumber(), order.getStatus(), source);
            return new PaymentVerifyResponse(true, "Payment already processed");
        }

        // 6. Mark payment as SUCCESS
        payment.setRazorpayPaymentId(razorpayPaymentId);
        payment.setStatus(PaymentStatus.SUCCESS);
        paymentRepository.save(payment);

        // 7. Transition order to PAID
        order.transitionTo(OrderStatus.PAID, "Payment verified via " + source, source);
        orderRepository.save(order);

        log.info("Order {} marked PAID via {} (payment {})", order.getOrderNumber(), source, razorpayPaymentId);

        // 8. Publish notification event AFTER COMMIT
        eventPublisher.publishEvent(new com.ordermanagement.notification.service.OrderEventMessage(
                "order.placed", order.getId(), order.getOrderNumber(),
                order.getUser().getEmail(), order.getUser().getName(), order.getTotal()
        ));

        return new PaymentVerifyResponse(true, "Payment successful. Order " + order.getOrderNumber() + " is now PAID.");
    }

    private void reconcileRefundWebhook(String razorpayPaymentId, String razorpayRefundId, long amountPaise) {
        Payment payment = paymentRepository.findByRazorpayPaymentId(razorpayPaymentId).orElse(null);
        if (payment == null) {
            log.warn("refund.processed webhook for unknown paymentId={}", razorpayPaymentId);
            return;
        }
        Order order = entityManager.find(Order.class, payment.getOrder().getId(), LockModeType.PESSIMISTIC_WRITE);
        if (order == null) {
            return;
        }
        ReturnRequest rr = returnRepository.findByOrderId(order.getId()).orElse(null);
        if (rr == null) {
            log.info("refund.processed webhook for order {} (no ReturnRequest row) — skipping", order.getOrderNumber());
            return;
        }
        if (rr.getRazorpayRefundId() == null) {
            rr.setRazorpayRefundId(razorpayRefundId);
        }
        if (rr.getRefundAmount() == null && amountPaise > 0) {
            rr.setRefundAmount(BigDecimal.valueOf(amountPaise).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
        }
        if (order.getStatus() == OrderStatus.PICKUP_COMPLETED) {
            order.transitionTo(OrderStatus.REFUNDED,
                    "Razorpay refund processed via webhook. Refund ID: " + razorpayRefundId,
                    "razorpay-webhook");
            orderRepository.save(order);
        }
        returnRepository.save(rr);
        log.info("Processed refund.processed webhook refundId={} for order {}", razorpayRefundId, order.getOrderNumber());
    }
}
