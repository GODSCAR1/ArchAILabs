package com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.payments.domain.model.AuthorizationRequest;
import com.codeja.master_acdc.payments.domain.model.AuthorizationResult;
import com.codeja.master_acdc.payments.domain.port.Authorizations;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public final class AuthorizationPersistenceAdapter implements Authorizations {
  private final JdbcTemplate jdbc;
  private final AuthorizationRepository repository;

  public AuthorizationPersistenceAdapter(JdbcTemplate jdbc, AuthorizationRepository repository) {
    this.jdbc = jdbc;
    this.repository = repository;
  }

  @Override
  public AuthorizationResult authorize(AuthorizationRequest request, AuthorizationResult result) {
    jdbc.update(
        """
        INSERT INTO payments.authorizations (id, subject, idempotency_key, amount, currency, result)
        VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (subject, idempotency_key) DO NOTHING
        """,
        UUID.randomUUID(),
        request.subject(),
        request.key(),
        request.amount(),
        request.currency(),
        result.name());
    AuthorizationEntity entity =
        repository
            .findBySubjectAndKey(request.subject(), request.key())
            .orElseThrow(() -> new IllegalStateException("Authorization not found after insert"));
    return request.matches(entity.amount(), entity.currency())
        ? AuthorizationPersistenceMapper.result(entity)
        : AuthorizationResult.CONFLICT;
  }
}
