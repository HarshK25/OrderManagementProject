package com.ordermanagement.order;

import com.ordermanagement.common.exception.InvalidStateTransitionException;
import com.ordermanagement.order.entity.Order;
import com.ordermanagement.order.entity.OrderStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Exhaustive unit tests covering every (from, to) pair in the Order state machine
 * across all 14 OrderStatus values (196 total combinations).
 */
class OrderStateMachineTest {

    private static final Map<OrderStatus, Set<OrderStatus>> EXPECTED_TRANSITIONS =
            new EnumMap<>(OrderStatus.class);

    static {
        EXPECTED_TRANSITIONS.put(OrderStatus.PENDING_PAYMENT, Set.of(
                OrderStatus.PAID, OrderStatus.CONFIRMED, OrderStatus.CANCELLED, OrderStatus.EXPIRED));
        EXPECTED_TRANSITIONS.put(OrderStatus.PAID, Set.of(
                OrderStatus.CONFIRMED, OrderStatus.PACKED, OrderStatus.SHIPPED, OrderStatus.CANCELLED));
        EXPECTED_TRANSITIONS.put(OrderStatus.CONFIRMED, Set.of(
                OrderStatus.PACKED, OrderStatus.SHIPPED, OrderStatus.CANCELLED));
        EXPECTED_TRANSITIONS.put(OrderStatus.PACKED, Set.of(
                OrderStatus.SHIPPED, OrderStatus.CANCELLED));
        EXPECTED_TRANSITIONS.put(OrderStatus.SHIPPED, Set.of(
                OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED));
        EXPECTED_TRANSITIONS.put(OrderStatus.OUT_FOR_DELIVERY, Set.of(
                OrderStatus.DELIVERED));
        EXPECTED_TRANSITIONS.put(OrderStatus.DELIVERED, Set.of(
                OrderStatus.RETURN_REQUESTED));
        EXPECTED_TRANSITIONS.put(OrderStatus.CANCELLED, Set.of());
        EXPECTED_TRANSITIONS.put(OrderStatus.EXPIRED, Set.of());
        EXPECTED_TRANSITIONS.put(OrderStatus.RETURN_REQUESTED, Set.of(
                OrderStatus.RETURN_APPROVED, OrderStatus.RETURN_REJECTED));
        EXPECTED_TRANSITIONS.put(OrderStatus.RETURN_APPROVED, Set.of(
                OrderStatus.PICKUP_COMPLETED));
        EXPECTED_TRANSITIONS.put(OrderStatus.PICKUP_COMPLETED, Set.of(
                OrderStatus.REFUNDED));
        EXPECTED_TRANSITIONS.put(OrderStatus.RETURN_REJECTED, Set.of());
        EXPECTED_TRANSITIONS.put(OrderStatus.REFUNDED, Set.of());
    }

    static Stream<Arguments> allTransitions() {
        return Stream.of(OrderStatus.values())
                .flatMap(from -> Stream.of(OrderStatus.values())
                        .map(to -> Arguments.of(
                                from,
                                to,
                                EXPECTED_TRANSITIONS.getOrDefault(from, Set.of()).contains(to)
                        )));
    }

    @ParameterizedTest(name = "{0} -> {1} (allowed={2})")
    @MethodSource("allTransitions")
    @DisplayName("Validates every legal and illegal OrderStatus transition")
    void transitionTo_enforcesFullTransitionMatrix(OrderStatus from, OrderStatus to, boolean allowed) {
        Order order = Order.builder()
                .orderNumber("ORD-TEST-0001")
                .status(from)
                .subtotal(new BigDecimal("1000.00"))
                .total(new BigDecimal("1000.00"))
                .shippingName("Test User")
                .shippingPhone("9876543210")
                .shippingAddress("42 MG Road")
                .shippingCity("Pune")
                .shippingState("MH")
                .shippingPincode("411001")
                .build();

        if (allowed) {
            order.transitionTo(to, "Transition note", "tester@shopverse.com");

            assertThat(order.getStatus()).isEqualTo(to);
            assertThat(order.getStatusHistory()).hasSize(1);
            assertThat(order.getStatusHistory().get(0).getFromStatus()).isEqualTo(from);
            assertThat(order.getStatusHistory().get(0).getToStatus()).isEqualTo(to);
            assertThat(order.getStatusHistory().get(0).getChangedBy()).isEqualTo("tester@shopverse.com");
            assertThat(order.getStatusHistory().get(0).getNote()).isEqualTo("Transition note");
        } else {
            assertThatThrownBy(() -> order.transitionTo(to, "Invalid", "tester@shopverse.com"))
                    .isInstanceOf(InvalidStateTransitionException.class)
                    .hasMessageContaining(from.name())
                    .hasMessageContaining(to.name());

            assertThat(order.getStatus()).isEqualTo(from);
            assertThat(order.getStatusHistory()).isEmpty();
        }
    }

    @Test
    @DisplayName("Full forward + return lifecycle appends ordered audit history")
    void fullLifecycle_appendsCompleteHistory() {
        Order order = Order.builder()
                .orderNumber("ORD-TEST-0002")
                .status(OrderStatus.PENDING_PAYMENT)
                .subtotal(new BigDecimal("500.00"))
                .total(new BigDecimal("500.00"))
                .shippingName("Test User")
                .shippingPhone("9876543210")
                .shippingAddress("42 MG Road")
                .shippingCity("Pune")
                .shippingState("MH")
                .shippingPincode("411001")
                .build();

        order.transitionTo(OrderStatus.PAID, "Paid", "razorpay");
        order.transitionTo(OrderStatus.CONFIRMED, "Confirmed", "admin");
        order.transitionTo(OrderStatus.PACKED, "Packed", "admin");
        order.transitionTo(OrderStatus.SHIPPED, "Shipped", "admin");
        order.transitionTo(OrderStatus.OUT_FOR_DELIVERY, "OFD", "courier");
        order.transitionTo(OrderStatus.DELIVERED, "Delivered", "courier");
        order.transitionTo(OrderStatus.RETURN_REQUESTED, "Damaged", "user");
        order.transitionTo(OrderStatus.RETURN_APPROVED, "Approved", "admin");
        order.transitionTo(OrderStatus.PICKUP_COMPLETED, "Picked up", "admin");
        order.transitionTo(OrderStatus.REFUNDED, "Refunded", "system");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(order.getStatusHistory()).hasSize(10);
    }
}
