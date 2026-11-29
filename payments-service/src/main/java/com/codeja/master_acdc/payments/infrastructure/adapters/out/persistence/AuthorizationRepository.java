package com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuthorizationRepository extends JpaRepository<AuthorizationEntity, UUID> {
  Optional<AuthorizationEntity> findBySubjectAndKey(String subject, String key);
}
