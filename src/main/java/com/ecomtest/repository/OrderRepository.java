package com.ecomtest.repository;

import com.ecomtest.entity.Order;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OrderRepository extends JpaRepository<Order, Long> {
    boolean existsByOrderNumber(String orderNumber);

    List<Order> findAllByOrderByCreatedAtAscOrderNumberAsc();
}
