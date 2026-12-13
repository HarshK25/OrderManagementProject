package com.ordermanagement.payment.service;

import com.ordermanagement.config.AppProperties;
import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;
import lombok.RequiredArgsConstructor;
import org.json.JSONObject;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class DefaultRazorpayGateway implements RazorpayGateway {

    private final AppProperties appProperties;

    @Override
    public String createOrder(long amountPaise, String receipt) throws RazorpayException {
        RazorpayClient client = createClient();

        JSONObject orderRequest = new JSONObject();
        orderRequest.put("amount", amountPaise);
        orderRequest.put("currency", "INR");
        orderRequest.put("receipt", receipt);

        com.razorpay.Order rzOrder = client.orders.create(orderRequest);
        return rzOrder.get("id");
    }

    @Override
    public String refundPayment(String razorpayPaymentId, long amountPaise, String idempotencyKey)
            throws RazorpayException {
        RazorpayClient client = createClient();

        JSONObject refundRequest = new JSONObject();
        refundRequest.put("amount", amountPaise);
        refundRequest.put("speed", "normal");
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            refundRequest.put("receipt", idempotencyKey);
            refundRequest.put("notes", new JSONObject().put("idempotency_key", idempotencyKey));
        }

        com.razorpay.Refund refund = client.payments.refund(razorpayPaymentId, refundRequest);
        return refund.get("id");
    }

    @Override
    public Optional<String> findCapturedPaymentId(String razorpayOrderId) throws RazorpayException {
        AppProperties.Razorpay rzConfig = appProperties.getRazorpay();
        if (rzConfig.getKeyId() == null || rzConfig.getKeyId().isBlank()
                || rzConfig.getKeySecret() == null || rzConfig.getKeySecret().isBlank()) {
            return Optional.empty();
        }
        RazorpayClient client = createClient();
        List<com.razorpay.Payment> payments = client.orders.fetchPayments(razorpayOrderId);
        for (com.razorpay.Payment p : payments) {
            if ("captured".equalsIgnoreCase(String.valueOf(p.get("status")))) {
                return Optional.ofNullable(p.get("id"));
            }
        }
        return Optional.empty();
    }

    private RazorpayClient createClient() throws RazorpayException {
        AppProperties.Razorpay rzConfig = appProperties.getRazorpay();
        return new RazorpayClient(rzConfig.getKeyId(), rzConfig.getKeySecret());
    }
}
