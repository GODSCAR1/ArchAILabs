package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderJpaRepository
    extends JpaRepository<OrderJpaEntity, UUID>, JpaSpecificationExecutor<OrderJpaEntity> {

  @Override
  @EntityGraph(attributePaths = "lines")
  Optional<OrderJpaEntity> findOne(Specification<OrderJpaEntity> spec);

  @EntityGraph(attributePaths = "lines")
  Optional<OrderJpaEntity> findByIdAndCustomerId(UUID id, UUID customerId);

  @Modifying(flushAutomatically = true)
  @Query(
      value =
          """
          update orders set status = 'CANCELLED', version = :version
          where id = :orderId and customer_id = :customerId
          and status = 'PENDING' and version = :version - 1
          and not exists (select 1 from checkout_saga s where s.order_id = orders.id)
          """,
      nativeQuery = true)
  int cancelIfCancelable(
      @Param("orderId") UUID orderId,
      @Param("customerId") UUID customerId,
      @Param("version") int version);

  @Modifying(flushAutomatically = true)
  @Query(
      """
      update OrderJpaEntity o set o.status = 'REFUNDED', o.version = :version
      where o.id = :orderId and o.status in ('PAID', 'SHIPPED') and o.version = :version - 1
      """)
  int refundIfRefundable(@Param("orderId") UUID orderId, @Param("version") int version);

  @Modifying(flushAutomatically = true)
  @Query(
      """
      update OrderJpaEntity o set o.status = 'PAID', o.version = :version
      where o.id = :orderId and o.status = 'PENDING' and o.version = :version - 1
      """)
  int confirmCheckoutIfPending(@Param("orderId") UUID orderId, @Param("version") int version);

  @Modifying(flushAutomatically = true)
  @Query(
      """
      update OrderJpaEntity o set o.status = 'REJECTED', o.version = :version
      where o.id = :orderId and o.status = 'PENDING' and o.version = :version - 1
      """)
  int rejectIfPending(@Param("orderId") UUID orderId, @Param("version") int version);
}
