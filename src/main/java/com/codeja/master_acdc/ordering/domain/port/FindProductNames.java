package com.codeja.master_acdc.ordering.domain.port;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface FindProductNames {
  Optional<Map<UUID, String>> findByIds(List<UUID> ids);
}
