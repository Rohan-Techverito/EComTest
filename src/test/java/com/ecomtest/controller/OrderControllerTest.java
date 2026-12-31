package com.ecomtest.controller;

import tools.jackson.databind.ObjectMapper;
import com.ecomtest.dto.OrderRequest;
import com.ecomtest.entity.Product;
import com.ecomtest.entity.ProductStatus;
import com.ecomtest.repository.ProductRepository;
import com.ecomtest.service.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@WithMockUser
class OrderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private OrderService orderService;

    @Autowired
    private ProductRepository productRepository;

    private String productPayload(String sku) {
        return productPayload(sku, 100);
    }

    private String productPayload(String sku, int stock) {
        return """
                {
                  "name": "Wireless Mouse",
                  "sku": "%s",
                  "price": 19.99,
                  "stock": %d,
                  "status": "ACTIVE"
                }
                """.formatted(sku, stock);
    }

    private Long createProduct(String sku) throws Exception {
        return createProduct(sku, 100);
    }

    private Long createProduct(String sku, int stock) throws Exception {
        String response = mockMvc.perform(post("/api/products")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productPayload(sku, stock)))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).get("id").asLong();
    }

    private String orderPayload(Long productId) {
        return orderPayload(productId, 2);
    }

    private String orderPayload(Long productId, int quantity) {
        return """
                {
                  "customerName": "Jane Doe",
                  "productId": %d,
                  "quantity": %d,
                  "unitPrice": 19.99,
                  "status": "PENDING"
                }
                """.formatted(productId, quantity);
    }

    private String statusPayload(String status) {
        return """
                {
                  "status": "%s"
                }
                """.formatted(status);
    }

    private Long createOrder(Long productId) throws Exception {
        String response = mockMvc.perform(post("/api/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderPayload(productId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).get("id").asLong();
    }

    private int getStock(Long productId) throws Exception {
        String response = mockMvc.perform(get("/api/products/{id}", productId))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).get("stock").asInt();
    }

    @Test
    void createsAndFetchesOrder() throws Exception {
        Long productId = createProduct("SKU-ORD-CREATE-1");

        String response = mockMvc.perform(post("/api/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderPayload(productId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.productId").value(productId))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString();

        Long id = objectMapper.readTree(response).get("id").asLong();

        mockMvc.perform(get("/api/orders/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerName").value("Jane Doe"));
        assertEquals(98, getStock(productId));
    }

    @Test
    void listsOrders() throws Exception {
        Long productId = createProduct("SKU-ORD-LIST-1");

        mockMvc.perform(post("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .content(orderPayload(productId)));

        mockMvc.perform(get("/api/orders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", org.hamcrest.Matchers.not(org.hamcrest.Matchers.empty())));
    }

    @Test
    void updatesOrder() throws Exception {
        Long productId = createProduct("SKU-ORD-UPDATE-1");

        String created = mockMvc.perform(post("/api/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderPayload(productId)))
                .andReturn().getResponse().getContentAsString();
        Long id = objectMapper.readTree(created).get("id").asLong();

        String updatedPayload = """
                {
                  "customerName": "Jane Smith",
                  "productId": %d,
                  "quantity": 5,
                  "unitPrice": 19.99,
                  "status": "CONFIRMED"
                }
                """.formatted(productId);

        mockMvc.perform(put("/api/orders/{id}", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updatedPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerName").value("Jane Smith"))
                .andExpect(jsonPath("$.status").value("PENDING"));
        assertEquals(95, getStock(productId));
    }

    @Test
    void deletesOrder() throws Exception {
        Long productId = createProduct("SKU-ORD-DELETE-1");

        String created = mockMvc.perform(post("/api/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderPayload(productId)))
                .andReturn().getResponse().getContentAsString();
        Long id = objectMapper.readTree(created).get("id").asLong();

        mockMvc.perform(delete("/api/orders/{id}", id))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/orders/{id}", id))
                .andExpect(status().isNotFound());
        assertEquals(100, getStock(productId));
    }

    @Test
    void rejectsOrderWithUnknownProduct() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderPayload(999999L)))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsInsufficientStockWithoutPersisting() throws Exception {
        Long productId = createProduct("SKU-ORD-STOCK-1", 1);

        mockMvc.perform(post("/api/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderPayload(productId, 2)))
                .andExpect(status().isConflict());

        assertEquals(1, getStock(productId));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void followsHappyPathTransitions() throws Exception {
        Long productId = createProduct("SKU-ORD-HAPPY-1");
        Long id = createOrder(productId);

        mockMvc.perform(patch("/api/orders/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusPayload("CONFIRMED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        mockMvc.perform(patch("/api/orders/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusPayload("SHIPPED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SHIPPED"));

        mockMvc.perform(patch("/api/orders/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusPayload("DELIVERED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"));

        mockMvc.perform(patch("/api/orders/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusPayload("PENDING")))
                .andExpect(status().isConflict());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void rejectsInvalidTransitionAndLeavesStockUnchanged() throws Exception {
        Long productId = createProduct("SKU-ORD-INVALID-1");
        Long id = createOrder(productId);

        mockMvc.perform(patch("/api/orders/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusPayload("SHIPPED")))
                .andExpect(status().isConflict());

        mockMvc.perform(get("/api/orders/{id}", id))
                .andExpect(jsonPath("$.status").value("PENDING"));
        assertEquals(98, getStock(productId));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void cancellationRestoresStockExactlyOnce() throws Exception {
        Long productId = createProduct("SKU-ORD-CANCEL-1", 10);
        Long id = createOrder(productId);
        assertEquals(8, getStock(productId));

        mockMvc.perform(patch("/api/orders/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusPayload("CANCELLED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertEquals(10, getStock(productId));

        mockMvc.perform(patch("/api/orders/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusPayload("CANCELLED")))
                .andExpect(status().isConflict());
        assertEquals(10, getStock(productId));
    }

    @Test
    @WithMockUser(username = "customer1", roles = "USER")
    void customerCanOnlyCancelOwnPendingOrder() throws Exception {
        Long productId = createProduct("SKU-ORD-OWNER-1", 10);
        Long id = createOrder(productId);

        mockMvc.perform(patch("/api/orders/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusPayload("CONFIRMED")))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/orders/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusPayload("CANCELLED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertEquals(10, getStock(productId));
    }

    @Test
    @WithMockUser(username = "customer2", roles = "USER")
    void customerCannotCancelAnotherCustomersOrder() throws Exception {
        Long productId = createProduct("SKU-ORD-OTHER-1");
        OrderRequest request = new OrderRequest();
        request.setCustomerName("Jane Doe");
        request.setProductId(productId);
        request.setQuantity(2);
        request.setUnitPrice(new BigDecimal("19.99"));
        UsernamePasswordAuthenticationToken customer1 = new UsernamePasswordAuthenticationToken(
                "customer1", "pw", List.of(new SimpleGrantedAuthority("ROLE_USER")));
        Long id = orderService.create(request, customer1).getId();

        mockMvc.perform(patch("/api/orders/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusPayload("CANCELLED")))
                .andExpect(status().isForbidden());
        assertEquals(98, getStock(productId));
    }

    @Test
    void concurrentOrdersCannotOversellStock() throws Exception {
        Product product = new Product();
        product.setName("Concurrent Mouse");
        product.setSku("SKU-ORD-CONCURRENT-1");
        product.setPrice(new BigDecimal("19.99"));
        product.setStock(5);
        product.setStatus(ProductStatus.ACTIVE);
        product = productRepository.save(product);

        int attempts = 8;
        ExecutorService executor = Executors.newFixedThreadPool(attempts);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();

        try {
            @SuppressWarnings("unchecked")
            Future<Void>[] futures = new Future[attempts];
            for (int i = 0; i < attempts; i++) {
                final Long productId = product.getId();
                futures[i] = executor.submit(() -> {
                    try {
                        start.await();
                        OrderRequest request = new OrderRequest();
                        request.setCustomerName("Concurrent Customer");
                        request.setProductId(productId);
                        request.setQuantity(1);
                        request.setUnitPrice(new BigDecimal("19.99"));
                        orderService.create(request, null);
                        successes.incrementAndGet();
                    } catch (Exception ignored) {
                    }
                    return null;
                });
            }
            start.countDown();
            for (Future<Void> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        int remaining = productRepository.findById(product.getId()).orElseThrow().getStock();
        assertTrue(successes.get() >= 1);
        assertTrue(successes.get() <= 5);
        assertTrue(remaining >= 0);
        assertEquals(5 - successes.get(), remaining);
    }
}
