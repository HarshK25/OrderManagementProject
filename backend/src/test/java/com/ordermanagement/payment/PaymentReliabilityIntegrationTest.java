package com.ordermanagement.payment;

import com.ordermanagement.auth.service.JwtService;
import com.ordermanagement.cart.entity.Cart;
import com.ordermanagement.cart.entity.CartItem;
import com.ordermanagement.cart.repository.CartRepository;
import com.ordermanagement.config.AppProperties;
import com.ordermanagement.order.dto.OrderResponse;
import com.ordermanagement.order.dto.PlaceOrderRequest;
import com.ordermanagement.order.dto.UpdateOrderStatusRequest;
import com.ordermanagement.order.entity.Order;
import com.ordermanagement.order.entity.OrderStatus;
import com.ordermanagement.order.repository.OrderRepository;
import com.ordermanagement.order.service.OrderService;
import com.ordermanagement.payment.dto.VerifyPaymentRequest;
import com.ordermanagement.payment.entity.PaymentStatus;
import com.ordermanagement.payment.repository.PaymentRepository;
import com.ordermanagement.payment.service.PaymentReconciliationJob;
import com.ordermanagement.payment.service.PaymentService;
import com.ordermanagement.product.entity.Product;
import com.ordermanagement.product.repository.ProductRepository;
import com.ordermanagement.returns.dto.AdminReturnActionDto;
import com.ordermanagement.returns.dto.ReturnRequestDto;
import com.ordermanagement.returns.dto.ReturnResponse;
import com.ordermanagement.returns.entity.ItemCondition;
import com.ordermanagement.returns.entity.ReturnRequest;
import com.ordermanagement.returns.repository.ReturnRepository;
import com.ordermanagement.returns.service.ReturnService;
import com.ordermanagement.support.AbstractIntegrationTest;
import com.ordermanagement.user.entity.Role;
import com.ordermanagement.user.entity.User;
import com.ordermanagement.user.entity.UserStatus;
import com.ordermanagement.user.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Integration tests covering Razorpay payment reliability:
 *  - payment.captured & refund.processed webhooks + HMAC signature validation
 *  - Idempotency-Key on POST /api/orders
 *  - Refund idempotency on ReturnService.markPickupCompleted
 *  - Scheduled PaymentReconciliationJob recovering stale PENDING_PAYMENT orders
 */
class PaymentReliabilityIntegrationTest extends AbstractIntegrationTest {

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private JwtService jwtService;
    @Autowired private OrderService orderService;
    @Autowired private PaymentService paymentService;
    @Autowired private ReturnService returnService;
    @Autowired private PaymentReconciliationJob reconciliationJob;
    @Autowired private AppProperties appProperties;
    @Autowired private UserRepository userRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private CartRepository cartRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private ReturnRepository returnRepository;

    @Test
    @DisplayName("POST /api/payments/webhook (payment.captured) marks order PAID even without client /verify")
    void webhook_paymentCaptured_marksOrderPaidAndIsIdempotent() throws Exception {
        User buyer = createBuyer();
        Product product = createProduct(5);
        seedCart(buyer, product, 1);

        OrderResponse placed = orderService.placeOrder(buyer, buildOrderRequest());
        String rzOrderId = "order_wh_" + UUID.randomUUID().toString().substring(0, 8);
        String rzPayId = "pay_wh_" + UUID.randomUUID().toString().substring(0, 8);
        when(razorpayGateway.createOrder(anyLong(), anyString())).thenReturn(rzOrderId);
        paymentService.createPayment(buyer, placed.getId());

        String payload = """
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "%s",
                        "order_id": "%s",
                        "status": "captured"
                      }
                    }
                  }
                }
                """.formatted(rzPayId, rzOrderId);
        String sig = hmacSha256(payload, TEST_WEBHOOK_SECRET);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Razorpay-Signature", sig);

        ResponseEntity<String> res1 = restTemplate.postForEntity(
                "/api/payments/webhook", new HttpEntity<>(payload, headers), String.class);
        assertThat(res1.getStatusCode()).isEqualTo(HttpStatus.OK);

        Order paidOrder = orderRepository.findById(placed.getId()).orElseThrow();
        assertThat(paidOrder.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(paymentRepository.findByRazorpayPaymentId(rzPayId))
                .isPresent()
                .get()
                .satisfies(p -> assertThat(p.getStatus()).isEqualTo(PaymentStatus.SUCCESS));

        // Duplicate webhook delivery must remain 200 OK & idempotent
        ResponseEntity<String> res2 = restTemplate.postForEntity(
                "/api/payments/webhook", new HttpEntity<>(payload, headers), String.class);
        assertThat(res2.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("POST /api/payments/webhook rejects forged signature with 400 Bad Request")
    void webhook_invalidSignature_returns400() {
        User buyer = createBuyer();
        Product product = createProduct(4);
        seedCart(buyer, product, 1);

        OrderResponse placed = orderService.placeOrder(buyer, buildOrderRequest());
        String payload = """
                {"event":"payment.captured","payload":{"payment":{"entity":{"id":"pay_fake","order_id":"order_fake"}}}}
                """;

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Razorpay-Signature", "forged_signature_hex");

        ResponseEntity<String> res = restTemplate.postForEntity(
                "/api/payments/webhook", new HttpEntity<>(payload, headers), String.class);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(orderRepository.findById(placed.getId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.PENDING_PAYMENT);
    }

    @Test
    @DisplayName("POST /api/payments/webhook (refund.processed) transitions PICKUP_COMPLETED order to REFUNDED")
    void webhook_refundProcessed_transitionsOrderToRefunded() throws Exception {
        User buyer = createBuyer();
        Product product = createProduct(4);
        seedCart(buyer, product, 1);

        OrderResponse placed = orderService.placeOrder(buyer, buildOrderRequest());
        String rzOrderId = "order_refwh_" + UUID.randomUUID().toString().substring(0, 8);
        String rzPayId = "pay_refwh_" + UUID.randomUUID().toString().substring(0, 8);
        String rzRefundId = "rfnd_refwh_" + UUID.randomUUID().toString().substring(0, 8);

        when(razorpayGateway.createOrder(anyLong(), anyString())).thenReturn(rzOrderId);
        paymentService.createPayment(buyer, placed.getId());
        paymentService.verifyPayment(new VerifyPaymentRequest(
                rzOrderId, rzPayId, hmacSha256(rzOrderId + "|" + rzPayId, TEST_RZP_SECRET)));

        UpdateOrderStatusRequest ship = new UpdateOrderStatusRequest();
        ship.setStatus(OrderStatus.SHIPPED);
        orderService.updateOrderStatus(placed.getId(), ship, "admin@test.com");

        UpdateOrderStatusRequest deliv = new UpdateOrderStatusRequest();
        deliv.setStatus(OrderStatus.DELIVERED);
        orderService.updateOrderStatus(placed.getId(), deliv, "admin@test.com");

        ReturnResponse req = returnService.requestReturn(
                placed.getId(), buyer.getId(),
                new ReturnRequestDto("Item arrived with cracked casing", ItemCondition.DAMAGED));
        returnService.approveReturn(req.id(), new AdminReturnActionDto("Approved"));

        UpdateOrderStatusRequest pickup = new UpdateOrderStatusRequest();
        pickup.setStatus(OrderStatus.PICKUP_COMPLETED);
        orderService.updateOrderStatus(placed.getId(), pickup, "admin@test.com");

        String payload = """
                {
                  "event": "refund.processed",
                  "payload": {
                    "refund": {
                      "entity": {
                        "id": "%s",
                        "payment_id": "%s",
                        "amount": 120000
                      }
                    }
                  }
                }
                """.formatted(rzRefundId, rzPayId);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Razorpay-Signature", hmacSha256(payload, TEST_WEBHOOK_SECRET));

        ResponseEntity<String> res = restTemplate.postForEntity(
                "/api/payments/webhook", new HttpEntity<>(payload, headers), String.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);

        Order refundedOrder = orderRepository.findById(placed.getId()).orElseThrow();
        ReturnRequest updatedReturn = returnRepository.findById(req.id()).orElseThrow();
        assertThat(refundedOrder.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(updatedReturn.getRazorpayRefundId()).isEqualTo(rzRefundId);
        assertThat(updatedReturn.getRefundAmount()).isEqualByComparingTo("1200.00");
    }

    @Test
    @DisplayName("POST /api/orders with Idempotency-Key returns same order and decrements stock once")
    void placeOrder_withIdempotencyKey_neverDuplicatesOrderOrStockDecrement() {
        User buyer = createBuyer();
        Product product = createProduct(5);
        seedCart(buyer, product, 2);

        String jwt = jwtService.generateAccessToken(buyer);
        String idempKey = "checkout-" + UUID.randomUUID();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(jwt);
        headers.set("Idempotency-Key", idempKey);

        PlaceOrderRequest req = buildOrderRequest();
        ResponseEntity<OrderResponse> r1 = restTemplate.postForEntity(
                "/api/orders", new HttpEntity<>(req, headers), OrderResponse.class);
        assertThat(r1.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(r1.getBody()).isNotNull();

        // Retry with same Idempotency-Key even after cart was cleared
        ResponseEntity<OrderResponse> r2 = restTemplate.postForEntity(
                "/api/orders", new HttpEntity<>(req, headers), OrderResponse.class);
        assertThat(r2.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(r2.getBody()).isNotNull();
        assertThat(r2.getBody().getId()).isEqualTo(r1.getBody().getId());
        assertThat(r2.getBody().getOrderNumber()).isEqualTo(r1.getBody().getOrderNumber());
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStock()).isEqualTo(3);
    }

    @Test
    @DisplayName("ReturnService.markPickupCompleted is idempotent and never calls Razorpay refund twice")
    void returnRefund_duplicateCall_onlyRefundsOnce() throws Exception {
        User buyer = createBuyer();
        Product product = createProduct(4);
        seedCart(buyer, product, 1);

        OrderResponse placed = orderService.placeOrder(buyer, buildOrderRequest());
        String rzOrderId = "order_refidemp_" + UUID.randomUUID().toString().substring(0, 8);
        String rzPayId = "pay_refidemp_" + UUID.randomUUID().toString().substring(0, 8);
        String rzRefundId = "rfnd_idemp_" + UUID.randomUUID().toString().substring(0, 8);

        when(razorpayGateway.createOrder(anyLong(), anyString())).thenReturn(rzOrderId);
        when(razorpayGateway.refundPayment(eq(rzPayId), anyLong(), anyString())).thenReturn(rzRefundId);

        paymentService.createPayment(buyer, placed.getId());
        paymentService.verifyPayment(new VerifyPaymentRequest(
                rzOrderId, rzPayId, hmacSha256(rzOrderId + "|" + rzPayId, TEST_RZP_SECRET)));

        UpdateOrderStatusRequest ship = new UpdateOrderStatusRequest();
        ship.setStatus(OrderStatus.SHIPPED);
        orderService.updateOrderStatus(placed.getId(), ship, "admin@test.com");

        UpdateOrderStatusRequest deliv = new UpdateOrderStatusRequest();
        deliv.setStatus(OrderStatus.DELIVERED);
        orderService.updateOrderStatus(placed.getId(), deliv, "admin@test.com");

        ReturnResponse rr = returnService.requestReturn(
                placed.getId(), buyer.getId(),
                new ReturnRequestDto("Defective latch on arrival", ItemCondition.DAMAGED));
        returnService.approveReturn(rr.id(), new AdminReturnActionDto("Approved"));

        ReturnResponse first = returnService.markPickupCompleted(rr.id());
        ReturnResponse second = returnService.markPickupCompleted(rr.id());

        assertThat(first.razorpayRefundId()).isEqualTo(rzRefundId);
        assertThat(second.razorpayRefundId()).isEqualTo(rzRefundId);
        verify(razorpayGateway, times(1)).refundPayment(eq(rzPayId), anyLong(), eq("refund-return-" + rr.id()));
    }

    @Test
    @DisplayName("PaymentReconciliationJob recovers stale PENDING_PAYMENT order when Razorpay shows captured")
    void reconciliationJob_marksCapturedOrderPaid() throws Exception {
        User buyer = createBuyer();
        Product product = createProduct(4);
        seedCart(buyer, product, 1);

        OrderResponse placed = orderService.placeOrder(buyer, buildOrderRequest());
        String rzOrderId = "order_rec_" + UUID.randomUUID().toString().substring(0, 8);
        String rzPayId = "pay_rec_" + UUID.randomUUID().toString().substring(0, 8);

        when(razorpayGateway.createOrder(anyLong(), anyString())).thenReturn(rzOrderId);
        when(razorpayGateway.findCapturedPaymentId(rzOrderId)).thenReturn(Optional.of(rzPayId));
        paymentService.createPayment(buyer, placed.getId());

        long prevMinAge = appProperties.getPayment().getReconcileMinAgeSeconds();
        try {
            appProperties.getPayment().setReconcileMinAgeSeconds(0);
            reconciliationJob.reconcilePendingPayments();
        } finally {
            appProperties.getPayment().setReconcileMinAgeSeconds(prevMinAge);
        }

        Order reconciled = orderRepository.findById(placed.getId()).orElseThrow();
        assertThat(reconciled.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(paymentRepository.findByRazorpayPaymentId(rzPayId))
                .isPresent()
                .get()
                .satisfies(p -> assertThat(p.getStatus()).isEqualTo(PaymentStatus.SUCCESS));
    }

    // ── Helpers ────────────────────────────────────────────────────────

    private User createBuyer() {
        return userRepository.save(User.builder()
                .name("Reliability Buyer")
                .email("rel-buyer-" + UUID.randomUUID() + "@test.com")
                .passwordHash("hashed")
                .role(Role.CUSTOMER)
                .status(UserStatus.ACTIVE)
                .build());
    }

    private Product createProduct(int stock) {
        return productRepository.save(Product.builder()
                .name("Reliability Product " + UUID.randomUUID())
                .description("Payment reliability test item")
                .price(new BigDecimal("1200.00"))
                .discountPercent(BigDecimal.ZERO)
                .stock(stock)
                .active(true)
                .build());
    }

    private void seedCart(User buyer, Product product, int qty) {
        Cart cart = Cart.builder().user(buyer).build();
        cart.getItems().add(CartItem.builder().cart(cart).product(product).quantity(qty).build());
        cartRepository.save(cart);
    }

    private PlaceOrderRequest buildOrderRequest() {
        PlaceOrderRequest req = new PlaceOrderRequest();
        req.setShippingName("Reliability Buyer");
        req.setShippingPhone("9876543210");
        req.setShippingAddress("42 MG Road");
        req.setShippingCity("Pune");
        req.setShippingState("Maharashtra");
        req.setShippingPincode("411001");
        req.setPaymentMethod("ONLINE");
        return req;
    }

    private static String hmacSha256(String data, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(raw);
    }
}
