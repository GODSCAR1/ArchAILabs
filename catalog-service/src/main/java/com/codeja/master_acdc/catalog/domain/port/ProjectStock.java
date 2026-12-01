package com.codeja.master_acdc.catalog.domain.port;

import com.codeja.master_acdc.catalog.domain.model.StockLevel;
import java.util.List;

public interface ProjectStock {
  List<String> update(List<StockLevel> levels);
}
