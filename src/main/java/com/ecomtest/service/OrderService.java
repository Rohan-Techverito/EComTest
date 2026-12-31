package com.ecomtest.service;

import com.ecomtest.dto.OrderRequest;
import com.ecomtest.entity.IdempotencyRecord;
import com.ecomtest.entity.Order;
import com.ecomtest.entity.OrderStatus;
import com.ecomtest.entity.Product;
import com.ecomtest.entity.ProductStatus;
import com.ecomtest.exception.BadRequestException;
import com.ecomtest.exception.ConflictException;
import com.ecomtest.exception.ForbiddenException;
import com.ecomtest.exception.ResourceNotFoundException;
import com.ecomtest.repository.IdempotencyRecordRepository;
import com.ecomtest.repository.OrderRepository;
import com.ecomtest.repository.ProductRepository;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

    private static final String ORDER_NUMBER_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final IdempotencyRecordRepository idempotencyRecordRepository;

    public OrderService(OrderRepository orderRepository,
                        ProductRepository productRepository,
                        IdempotencyRecordRepository idempotencyRecordRepository) {
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
    }

    @Transactional
    public Order create(OrderRequest request, Authentication authentication) {
        return create(request, authentication, null);
    }

    @Transactional
    public Order create(OrderRequest request, Authentication authentication, String idempotencyKey) {
        String key = normalizeIdempotencyKey(idempotencyKey);
        String owner = ownerOf(authentication);
        String requestHash = null;
        if (key != null) {
            requestHash = fingerprint(request);
            Optional<IdempotencyRecord> existing =
                    idempotencyRecordRepository.findByOwnerEmailAndIdempotencyKey(owner, key);
            if (existing.isPresent()) {
                IdempotencyRecord record = existing.get();
                if (!record.getRequestHash().equals(requestHash)) {
                    throw new ConflictException("Idempotency-Key was already used with a different request payload");
                }
                return orderRepository.findById(record.getOrderId())
                        .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + record.getOrderId()));
            }
        }

        validateQuantity(request.getQuantity());

        Product product = productRepository.findById(request.getProductId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + request.getProductId()));
        validateRequestedUnitPrice(request, product);
        reserveStock(product, request.getQuantity());

        Order order = new Order();
        order.setOrderNumber(generateOrderNumber());
        order.setCustomerName(request.getCustomerName());
        order.setProduct(product);
        order.setQuantity(request.getQuantity());
        order.setUnitPrice(product.getPrice());
        order.setTotalAmount(product.getPrice().multiply(BigDecimal.valueOf(request.getQuantity())));
        order.setStatus(OrderStatus.PENDING);
        if (authentication != null) {
            order.setCustomerEmail(authentication.getName());
        }
        Order saved = orderRepository.save(order);

        if (key != null) {
            IdempotencyRecord record = new IdempotencyRecord();
            record.setOwnerEmail(owner);
            record.setIdempotencyKey(key);
            record.setRequestHash(requestHash);
            record.setOrderId(saved.getId());
            idempotencyRecordRepository.save(record);
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public Order get(Long id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + id));
    }

    @Transactional(readOnly = true)
    public List<Order> list() {
        return orderRepository.findAllByOrderByCreatedAtAscOrderNumberAsc();
    }

    @Transactional
    public Order update(Long id, OrderRequest request) {
        validateQuantity(request.getQuantity());
        Order order = get(id);
        if (order.getStatus() != OrderStatus.PENDING) {
            throw new ConflictException("Order " + id + " cannot be edited after leaving PENDING");
        }

        boolean reservationChanged = !order.getProduct().getId().equals(request.getProductId())
                || !order.getQuantity().equals(request.getQuantity());
        if (reservationChanged) {
            adjustReservation(order, request);
        }

        Product product = productRepository.findById(request.getProductId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + request.getProductId()));
        order.setCustomerName(request.getCustomerName());
        order.setProduct(product);
        order.setQuantity(request.getQuantity());
        order.setUnitPrice(product.getPrice());
        order.setTotalAmount(product.getPrice().multiply(BigDecimal.valueOf(request.getQuantity())));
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

    private void validateRequestedUnitPrice(OrderRequest request, Product product) {
        BigDecimal requestedPrice = request.getUnitPrice();
        if (requestedPrice != null && product.getPrice() != null
                && requestedPrice.compareTo(product.getPrice()) != 0) {
            throw new BadRequestException("unitPrice does not match the product price");
        }
    }

    private String normalizeIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null) {
            return null;
        }
        String trimmed = idempotencyKey.trim();
        if (trimmed.isEmpty()) {
            throw new BadRequestException("Idempotency-Key must not be blank");
        }
        if (trimmed.length() > 100) {
            throw new BadRequestException("Idempotency-Key must not exceed 100 characters");
        }
        return trimmed;
    }

    private String ownerOf(Authentication authentication) {
        if (authentication == null || authentication.getName() == null) {
            return "anonymous";
        }
        return authentication.getName();
    }

    private String fingerprint(OrderRequest request) {
        String canonical = String.valueOf(request.getCustomerName())
                + "|" + request.getProductId()
                + "|" + request.getQuantity()
                + "|" + (request.getUnitPrice() == null ? "null" : request.getUnitPrice().stripTrailingZeros().toPlainString())
                + "|" + (request.getStatus() == null ? "null" : request.getStatus().name());
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    private String generateOrderNumber() {
        int year = LocalDate.now(ZoneOffset.UTC).getYear();
        for (int attempt = 0; attempt < 20; attempt++) {
            StringBuilder suffix = new StringBuilder(6);
            for (int i = 0; i < 6; i++) {
                suffix.append(ORDER_NUMBER_ALPHABET.charAt(RANDOM.nextInt(ORDER_NUMBER_ALPHABET.length())));
            }
            String candidate = "ORD-" + year + "-" + suffix;
            if (!orderRepository.existsByOrderNumber(candidate)) {
                return candidate;
            }
        }
        throw new ConflictException("Unable to generate a unique order number");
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
