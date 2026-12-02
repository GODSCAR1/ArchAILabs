package com.codeja.master_acdc.ordering.domain.port;

import java.util.Optional;
import java.util.UUID;

public interface FindCustomerName {
  Optional<String> findById(UUID customerId);
}
