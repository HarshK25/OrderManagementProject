package com.ordermanagement.payment.service;

import com.razorpay.RazorpayException;

/**
 * Thin abstraction over external Razorpay HTTP calls so integration tests can
 * stub gateway round-trips while still exercising real HMAC-SHA256 verification
 * and database transactions.
 */
public interface RazorpayGateway {

    String createOrder(long amountPaise, String receipt) throws RazorpayException;

    String refundPayment(String razorpayPaymentId, long amountPaise) throws RazorpayException;
}
