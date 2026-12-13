package com.ordermanagement.order;

import com.ordermanagement.auth.service.TokenBlacklistService;
import com.ordermanagement.cart.entity.Cart;
import com.ordermanagement.cart.entity.CartItem;
import com.ordermanagement.cart.repository.CartRepository;
import com.ordermanagement.common.exception.BadRequestException;
import com.ordermanagement.order.dto.OrderResponse;
import com.ordermanagement.order.dto.PlaceOrderRequest;
import com.ordermanagement.order.dto.UpdateOrderStatusRequest;
import com.ordermanagement.order.entity.Order;
import com.ordermanagement.order.entity.OrderStatus;
import com.ordermanagement.order.repository.OrderRepository;
import com.ordermanagement.order.service.OrderService;
import com.ordermanagement.payment.dto.CreatePaymentResponse;
import com.ordermanagement.payment.dto.PaymentVerifyResponse;
import com.ordermanagement.payment.dto.VerifyPaymentRequest;
import com.ordermanagement.payment.entity.PaymentStatus;
import com.ordermanagement.payment.repository.PaymentRepository;
import com.ordermanagement.payment.service.PaymentService;
import com.ordermanagement.product.entity.Product;
import com.ordermanagement.product.repository.ProductRepository;
import com.ordermanagement.returns.dto.AdminReturnActionDto;
import com.ordermanagement.returns.dto.ReturnRequestDto;
import com.ordermanagement.returns.dto.ReturnResponse;
import com.ordermanagement.returns.entity.ItemCondition;
import com.ordermanagement.returns.service.ReturnService;
import com.ordermanagement.support.AbstractIntegrationTest;
import com.ordermanagement.user.entity.Role;
import com.ordermanagement.user.entity.User;
import com.ordermanagement.user.entity.UserStatus;
import com.ordermanagement.user.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * End-to-end Testcontainers integration tests for critical order, payment,
 * RabbitMQ delay-queue expiry, cancellation, return/refund, and Redis flows.
 */
class OrderLifecycleIntegrationTest extends AbstractIntegrationTest {

    @Autowired private OrderService orderService;
    @Autowired private PaymentService paymentService;
    @Autowired private ReturnService returnService;
    @Autowired private TokenBlacklistService tokenBlacklistService;
    @Autowired private ProductRepository productRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private CartRepository cartRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PaymentRepository paymentRepository;

    @Test
    @DisplayName("Place order -> create payment -> verify HMAC signature -> idempotent retry")
    void placeOrderAndPay_verifiesHmacAndTransitionsToPaid() throws Exception {
        User buyer = createBuyer();
        Product product = createProduct(5);
        seedCart(buyer, product, 2);

        OrderResponse placed = orderService.placeOrder(buyer, buildOrderRequest());
        assertThat(placed.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT.name());
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStock()).isEqualTo(3);

        String mockRzOrderId = "order_rzp_" + UUID.randomUUID().toString().substring(0, 8);
        when(razorpayGateway.createOrder(anyLong(), anyString())).thenReturn(mockRzOrderId);

        CreatePaymentResponse created = paymentService.createPayment(buyer, placed.getId());
        assertThat(created.razorpayOrderId()).isEqualTo(mockRzOrderId);

        String mockRzPaymentId = "pay_rzp_" + UUID.randomUUID().toString().substring(0, 8);
        String signature = hmacSha256(mockRzOrderId + "|" + mockRzPaymentId, TEST_RZP_SECRET);

        PaymentVerifyResponse verify1 = paymentService.verifyPayment(
                new VerifyPaymentRequest(mockRzOrderId, mockRzPaymentId, signature));
        assertThat(verify1.success()).isTrue();

        Order paidOrder = orderRepository.findById(placed.getId()).orElseThrow();
        assertThat(paidOrder.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(paymentRepository.findByRazorpayPaymentId(mockRzPaymentId))
                .isPresent()
                .get()
                .satisfies(p -> assertThat(p.getStatus()).isEqualTo(PaymentStatus.SUCCESS));

        // Re-submitting same Razorpay payment ID must be idempotent
        PaymentVerifyResponse verify2 = paymentService.verifyPayment(
                new VerifyPaymentRequest(mockRzOrderId, mockRzPaymentId, signature));
        assertThat(verify2.success()).isTrue();
        assertThat(verify2.message()).containsIgnoringCase("already");
    }

    @Test
    @DisplayName("Unpaid order expires via RabbitMQ delay queue TTL and atomically restores stock")
    void placeOrder_whenUnpaid_expiresViaRabbitMqAndRestoresStock() {
        User buyer = createBuyer();
        Product product = createProduct(6);
        seedCart(buyer, product, 2);

        OrderResponse placed = orderService.placeOrder(buyer, buildOrderRequest());
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStock()).isEqualTo(4);

        // Wait for 1.5s RabbitMQ delay queue TTL -> DLX -> OrderExpiryConsumer
        await().atMost(Duration.ofSeconds(15))
                .pollInterval(Duration.ofMillis(250))
                .untilAsserted(() -> {
                    Order expired = orderRepository.findById(placed.getId()).orElseThrow();
                    assertThat(expired.getStatus()).isEqualTo(OrderStatus.EXPIRED);
                    assertThat(productRepository.findById(product.getId()).orElseThrow().getStock())
                            .isEqualTo(6);
                });
    }

    @Test
    @DisplayName("Cancel order restores reserved stock atomically")
    void placeOrderAndCancel_restoresStock() {
        User buyer = createBuyer();
        Product product = createProduct(8);
        seedCart(buyer, product, 3);

        OrderResponse placed = orderService.placeOrder(buyer, buildOrderRequest());
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStock()).isEqualTo(5);

        OrderResponse cancelled = orderService.cancelOrder(buyer, placed.getId());
        assertThat(cancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED.name());
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStock()).isEqualTo(8);
    }

    @Test
    @DisplayName("Delivered order -> return request -> approve -> pickup -> Razorpay refund")
    void deliveredOrder_returnAndRefundWorkflow_transitionsToRefunded() throws Exception {
        User buyer = createBuyer();
        Product product = createProduct(4);
        seedCart(buyer, product, 1);

        OrderResponse placed = orderService.placeOrder(buyer, buildOrderRequest());

        String rzOrderId = "order_ret_" + UUID.randomUUID().toString().substring(0, 8);
        String rzPayId = "pay_ret_" + UUID.randomUUID().toString().substring(0, 8);
        String rzRefundId = "rfnd_ret_" + UUID.randomUUID().toString().substring(0, 8);
        when(razorpayGateway.createOrder(anyLong(), anyString())).thenReturn(rzOrderId);
        when(razorpayGateway.refundPayment(anyString(), anyLong(), anyString())).thenReturn(rzRefundId);

        paymentService.createPayment(buyer, placed.getId());
        paymentService.verifyPayment(new VerifyPaymentRequest(
                rzOrderId, rzPayId, hmacSha256(rzOrderId + "|" + rzPayId, TEST_RZP_SECRET)));

        UpdateOrderStatusRequest shipReq = new UpdateOrderStatusRequest();
        shipReq.setStatus(OrderStatus.SHIPPED);
        shipReq.setTrackingNumber("BD-123456");
        shipReq.setCarrier("BlueDart");
        orderService.updateOrderStatus(placed.getId(), shipReq, "admin@test.com");

        UpdateOrderStatusRequest delivReq = new UpdateOrderStatusRequest();
        delivReq.setStatus(OrderStatus.DELIVERED);
        orderService.updateOrderStatus(placed.getId(), delivReq, "admin@test.com");

        ReturnResponse requested = returnService.requestReturn(
                placed.getId(), buyer.getId(),
                new ReturnRequestDto("Received wrong size item in package", ItemCondition.WRONG_ITEM));
        assertThat(requested.returnStatus()).isEqualTo(OrderStatus.RETURN_REQUESTED);

        // Duplicate return request must be rejected since order is no longer DELIVERED
        assertThatThrownBy(() -> returnService.requestReturn(
                placed.getId(), buyer.getId(),
                new ReturnRequestDto("Duplicate return request test", ItemCondition.OTHER)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("DELIVERED");

        ReturnResponse approved = returnService.approveReturn(
                requested.id(), new AdminReturnActionDto("Pickup scheduled"));
        assertThat(approved.returnStatus()).isEqualTo(OrderStatus.RETURN_APPROVED);

        ReturnResponse refunded = returnService.markPickupCompleted(requested.id());
        assertThat(refunded.returnStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(refunded.razorpayRefundId()).isEqualTo(rzRefundId);
        assertThat(orderRepository.findById(placed.getId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.REFUNDED);
    }

    @Test
    @DisplayName("Redis token blacklist stores revoked JWT tokens")
    void redisTokenBlacklist_marksTokenBlacklisted() {
        String token = "jwt.test.token." + UUID.randomUUID();
        assertThat(tokenBlacklistService.isBlacklisted(token)).isFalse();

        tokenBlacklistService.blacklist(token, 60L);
        assertThat(tokenBlacklistService.isBlacklisted(token)).isTrue();
    }

    // ── Helpers ────────────────────────────────────────────────────────

    private User createBuyer() {
        return userRepository.save(User.builder()
                .name("Integration Buyer")
                .email("it-buyer-" + UUID.randomUUID() + "@test.com")
                .passwordHash("hashed")
                .role(Role.CUSTOMER)
                .status(UserStatus.ACTIVE)
                .build());
    }

    private Product createProduct(int stock) {
        return productRepository.save(Product.builder()
                .name("IT Product " + UUID.randomUUID())
                .description("Integration test item")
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
        req.setShippingName("Integration Buyer");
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
