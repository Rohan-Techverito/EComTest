package com.ecomtest.repository;

import com.ecomtest.entity.IdempotencyRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, Long> {
    Optional<IdempotencyRecord> findByOwnerEmailAndIdempotencyKey(String ownerEmail, String idempotencyKey);
}
