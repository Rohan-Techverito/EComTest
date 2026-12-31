package com.ecomtest.service;

import com.ecomtest.dto.OrderRequest;
import com.ecomtest.entity.Order;
import com.ecomtest.entity.OrderStatus;
import com.ecomtest.entity.Product;
import com.ecomtest.entity.ProductStatus;
import com.ecomtest.exception.BadRequestException;
import com.ecomtest.exception.ConflictException;
import com.ecomtest.exception.ForbiddenException;
import com.ecomtest.exception.ResourceNotFoundException;
import com.ecomtest.repository.OrderRepository;
import com.ecomtest.repository.ProductRepository;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class OrderService {

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED_TRANSITIONS =
            new EnumMap<>(OrderStatus.class);

    static {
        ALLOWED_TRANSITIONS.put(OrderStatus.PENDING, Set.of(OrderStatus.CONFIRMED, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.CONFIRMED, Set.of(OrderStatus.SHIPPED, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.SHIPPED, Set.of(OrderStatus.DELIVERED));
        ALLOWED_TRANSITIONS.put(OrderStatus.DELIVERED, Set.of());
        ALLOWED_TRANSITIONS.put(OrderStatus.CANCELLED, Set.of());
    }

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;

    public OrderService(OrderRepository orderRepository, ProductRepository productRepository) {
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
    }

    @Transactional
    public Order create(OrderRequest request, Authentication authentication) {
        validateQuantity(request.getQuantity());

        Product product = productRepository.findById(request.getProductId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + request.getProductId()));
        reserveStock(product, request.getQuantity());

        Order order = new Order();
        order.setCustomerName(request.getCustomerName());
        order.setProduct(product);
        order.setQuantity(request.getQuantity());
        order.setUnitPrice(request.getUnitPrice());
        order.setStatus(OrderStatus.PENDING);
        if (authentication != null) {
            order.setCustomerEmail(authentication.getName());
        }
        return orderRepository.save(order);
    }

    @Transactional(readOnly = true)
    public Order get(Long id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + id));
    }

    @Transactional(readOnly = true)
    public List<Order> list() {
        return orderRepository.findAll();
    }

    @Transactional
    public Order update(Long id, OrderRequest request) {
        validateQuantity(request.getQuantity());
        Order order = get(id);
        boolean pricingFieldsChanged = hasPricingFieldsChanged(order, request);

        if (order.getStatus() != OrderStatus.PENDING && pricingFieldsChanged) {
            throw new ConflictException("Order " + id + " cannot change product, quantity or price after leaving PENDING");
        }

        if (order.getStatus() == OrderStatus.PENDING && pricingFieldsChanged) {
            adjustReservation(order, request);
        }

        Product product = productRepository.findById(request.getProductId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + request.getProductId()));
        order.setCustomerName(request.getCustomerName());
        order.setProduct(product);
        order.setQuantity(request.getQuantity());
        order.setUnitPrice(request.getUnitPrice());
        return orderRepository.save(order);
    }

    @Transactional
    public Order transitionStatus(Long id, OrderStatus targetStatus, Authentication authentication) {
        if (targetStatus == null) {
            throw new BadRequestException("Status is required");
        }
        Order order = get(id);
        OrderStatus currentStatus = order.getStatus();
        boolean privileged = isStaffOrAdmin(authentication);

        if (!privileged) {
            if (targetStatus != OrderStatus.CANCELLED || currentStatus != OrderStatus.PENDING) {
                throw new ForbiddenException("Customers may only cancel their own PENDING orders");
            }
            if (order.getCustomerEmail() != null
                    && (authentication == null || !order.getCustomerEmail().equals(authentication.getName()))) {
                throw new ForbiddenException("You are not allowed to modify this order");
            }
        }

        Set<OrderStatus> allowed = ALLOWED_TRANSITIONS.getOrDefault(currentStatus, Set.of());
        if (!allowed.contains(targetStatus)) {
            throw new ConflictException(
                    "Invalid order status transition from " + currentStatus + " to " + targetStatus);
        }

        if (targetStatus == OrderStatus.CANCELLED) {
            Product product = order.getProduct();
            product.setStock(product.getStock() + order.getQuantity());
            productRepository.save(product);
        }

        order.setStatus(targetStatus);
        return orderRepository.save(order);
    }

    @Transactional
    public void delete(Long id) {
        Order order = get(id);
        if (order.getStatus() != OrderStatus.CANCELLED) {
            Product product = order.getProduct();
            product.setStock(product.getStock() + order.getQuantity());
            productRepository.save(product);
        }
        orderRepository.delete(order);
    }

    private void adjustReservation(Order order, OrderRequest request) {
        Product existingProduct = order.getProduct();
        existingProduct.setStock(existingProduct.getStock() + order.getQuantity());
        productRepository.save(existingProduct);

        Product newProduct = productRepository.findById(request.getProductId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + request.getProductId()));
        reserveStock(newProduct, request.getQuantity());
    }

    private boolean hasPricingFieldsChanged(Order order, OrderRequest request) {
        if (!order.getProduct().getId().equals(request.getProductId())) {
            return true;
        }
        if (!order.getQuantity().equals(request.getQuantity())) {
            return true;
        }
        BigDecimal requestedPrice = request.getUnitPrice();
        return requestedPrice == null || order.getUnitPrice().compareTo(requestedPrice) != 0;
    }

    private void reserveStock(Product product, Integer quantity) {
        if (product.getStatus() != ProductStatus.ACTIVE) {
            throw new ConflictException("Product " + product.getId() + " is not ACTIVE");
        }
        int available = product.getStock();
        if (available < quantity) {
            throw new ConflictException("Insufficient stock for product " + product.getId()
                    + ": requested " + quantity + ", available " + available);
        }
        product.setStock(available - quantity);
        productRepository.save(product);
    }

    private void validateQuantity(Integer quantity) {
        if (quantity == null || quantity <= 0) {
            throw new BadRequestException("Quantity must be positive");
        }
    }

    private boolean isStaffOrAdmin(Authentication authentication) {
        if (authentication == null) {
            return false;
        }
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            String value = authority.getAuthority();
            if ("ROLE_STAFF".equals(value) || "ROLE_ADMIN".equals(value)) {
                return true;
            }
        }
        return false;
    }
}
