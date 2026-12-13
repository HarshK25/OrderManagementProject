package com.ordermanagement;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Entry point for the E-Commerce Order Management System.
 *
 * Key capabilities enabled here:
 *  - @EnableJpaAuditing  → auto-populates createdAt / updatedAt on BaseEntity
 *  - @EnableCaching      → activates Spring Cache (backed by Redis)
 *  - @EnableAsync        → allows @Async service methods (email dispatch)
 *  - @EnableScheduling   → runs background payment reconciliation jobs
 */
@SpringBootApplication
@EnableJpaAuditing
@EnableAsync
@EnableScheduling
public class OrderManagementApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderManagementApplication.class, args);
    }
}
