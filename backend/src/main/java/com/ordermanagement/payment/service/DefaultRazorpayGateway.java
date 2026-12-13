package com.ordermanagement.payment.service;

import com.ordermanagement.config.AppProperties;
import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;
import lombok.RequiredArgsConstructor;
import org.json.JSONObject;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class DefaultRazorpayGateway implements RazorpayGateway {

    private final AppProperties appProperties;

    @Override
    public String createOrder(long amountPaise, String receipt) throws RazorpayException {
        AppProperties.Razorpay rzConfig = appProperties.getRazorpay();
        RazorpayClient client = new RazorpayClient(rzConfig.getKeyId(), rzConfig.getKeySecret());

        JSONObject orderRequest = new JSONObject();
        orderRequest.put("amount", amountPaise);
        orderRequest.put("currency", "INR");
        orderRequest.put("receipt", receipt);

        com.razorpay.Order rzOrder = client.orders.create(orderRequest);
        return rzOrder.get("id");
    }

    @Override
    public String refundPayment(String razorpayPaymentId, long amountPaise) throws RazorpayException {
        AppProperties.Razorpay rzConfig = appProperties.getRazorpay();
        RazorpayClient client = new RazorpayClient(rzConfig.getKeyId(), rzConfig.getKeySecret());

        JSONObject refundRequest = new JSONObject();
        refundRequest.put("amount", amountPaise);
        refundRequest.put("speed", "normal");

        com.razorpay.Refund refund = client.payments.refund(razorpayPaymentId, refundRequest);
        return refund.get("id");
    }
}
