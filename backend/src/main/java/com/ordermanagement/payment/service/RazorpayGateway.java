package com.ordermanagement.payment.service;

import com.razorpay.RazorpayException;

import java.util.Optional;

/**
 * Thin abstraction over external Razorpay HTTP calls so integration tests can
 * stub gateway round-trips while still exercising real HMAC-SHA256 verification
 * and database transactions.
 */
public interface RazorpayGateway {

    String createOrder(long amountPaise, String receipt) throws RazorpayException;

    String refundPayment(String razorpayPaymentId, long amountPaise, String idempotencyKey) throws RazorpayException;

    default String refundPayment(String razorpayPaymentId, long amountPaise) throws RazorpayException {
        return refundPayment(razorpayPaymentId, amountPaise, null);
    }

    /**
     * Queries Razorpay for payments under {@code razorpayOrderId} and returns the
     * captured payment ID if one exists.
     */
    Optional<String> findCapturedPaymentId(String razorpayOrderId) throws RazorpayException;
}
