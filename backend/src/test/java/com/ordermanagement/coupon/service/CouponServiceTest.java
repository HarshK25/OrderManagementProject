package com.ordermanagement.coupon.service;

import com.ordermanagement.common.exception.BadRequestException;
import com.ordermanagement.coupon.repository.CouponRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CouponServiceTest {

    @Mock
    private CouponRepository couponRepository;

    @InjectMocks
    private CouponService couponService;

    @Test
    @DisplayName("incrementUsage succeeds when atomic DB update reserves a slot")
    void incrementUsage_succeedsWhenSlotAvailable() {
        when(couponRepository.incrementUsageIfAvailable("SAVE20")).thenReturn(1);

        assertThatCode(() -> couponService.incrementUsage(" save20 "))
                .doesNotThrowAnyException();

        verify(couponRepository).incrementUsageIfAvailable("SAVE20");
    }

    @Test
    @DisplayName("incrementUsage throws BadRequestException when atomic DB update hits usage limit")
    void incrementUsage_throwsWhenUsageLimitExhausted() {
        when(couponRepository.incrementUsageIfAvailable("FLASH3")).thenReturn(0);

        assertThatThrownBy(() -> couponService.incrementUsage("FLASH3"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("usage limit reached");
    }
}
