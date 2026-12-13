package com.ordermanagement.order;

import com.ordermanagement.cart.entity.Cart;
import com.ordermanagement.cart.entity.CartItem;
import com.ordermanagement.cart.repository.CartRepository;
import com.ordermanagement.common.exception.InsufficientStockException;
import com.ordermanagement.order.dto.PlaceOrderRequest;
import com.ordermanagement.order.repository.OrderRepository;
import com.ordermanagement.order.service.OrderService;
import com.ordermanagement.product.entity.Product;
import com.ordermanagement.product.repository.ProductRepository;
import com.ordermanagement.support.AbstractIntegrationTest;
import com.ordermanagement.user.entity.Role;
import com.ordermanagement.user.entity.User;
import com.ordermanagement.user.entity.UserStatus;
import com.ordermanagement.user.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Fires 100 concurrent checkout threads at a product with only 10 units of stock
 * against a real PostgreSQL container and asserts zero overselling.
 */
class StockConcurrencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired private OrderService orderService;
    @Autowired private ProductRepository productRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private CartRepository cartRepository;
    @Autowired private OrderRepository orderRepository;

    @Test
    @DisplayName("100 concurrent threads buying 1 unit from 10 stock: exactly 10 succeed, 90 fail")
    void concurrentCheckout_100ThreadsAgainst10Stock_neverOversells() throws Exception {
        final int initialStock = 10;
        final int threadCount = 100;

        Product hotProduct = productRepository.save(Product.builder()
                .name("Concurrency Test Sneaker " + UUID.randomUUID())
                .description("Hot drop item")
                .price(new BigDecimal("999.00"))
                .discountPercent(BigDecimal.ZERO)
                .stock(initialStock)
                .active(true)
                .build());

        List<User> buyers = new ArrayList<>(threadCount);
        String batchTag = UUID.randomUUID().toString().substring(0, 8);
        for (int i = 0; i < threadCount; i++) {
            User buyer = userRepository.save(User.builder()
                    .name("Buyer " + i)
                    .email("buyer-" + batchTag + "-" + i + "@test.com")
                    .passwordHash("hashed-pw")
                    .role(Role.CUSTOMER)
                    .status(UserStatus.ACTIVE)
                    .build());

            Cart cart = Cart.builder().user(buyer).build();
            CartItem item = CartItem.builder().cart(cart).product(hotProduct).quantity(1).build();
            cart.getItems().add(item);
            cartRepository.save(cart);
            buyers.add(buyer);
        }

        long ordersBefore = orderRepository.count();

        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);

        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger outOfStock = new AtomicInteger();
        AtomicInteger unexpectedErrors = new AtomicInteger();

        List<Future<?>> futures = new ArrayList<>(threadCount);
        for (int i = 0; i < threadCount; i++) {
            final User buyer = buyers.get(i);
            futures.add(pool.submit(() -> {
                readyLatch.countDown();
                try {
                    startLatch.await();
                    orderService.placeOrder(buyer, buildRequest());
                    succeeded.incrementAndGet();
                } catch (InsufficientStockException ex) {
                    outOfStock.incrementAndGet();
                } catch (Throwable ex) {
                    unexpectedErrors.incrementAndGet();
                }
            }));
        }

        assertThat(readyLatch.await(15, TimeUnit.SECONDS)).isTrue();
        startLatch.countDown();

        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        Product reloaded = productRepository.findById(hotProduct.getId()).orElseThrow();
        long ordersCreated = orderRepository.count() - ordersBefore;

        assertThat(unexpectedErrors.get()).isZero();
        assertThat(succeeded.get()).isEqualTo(initialStock);
        assertThat(outOfStock.get()).isEqualTo(threadCount - initialStock);
        assertThat(reloaded.getStock()).isZero();
        assertThat(ordersCreated).isEqualTo(initialStock);
    }

    private PlaceOrderRequest buildRequest() {
        PlaceOrderRequest req = new PlaceOrderRequest();
        req.setShippingName("Load Test Buyer");
        req.setShippingPhone("9876543210");
        req.setShippingAddress("42 MG Road");
        req.setShippingCity("Pune");
        req.setShippingState("Maharashtra");
        req.setShippingPincode("411001");
        req.setPaymentMethod("ONLINE");
        return req;
    }
}
