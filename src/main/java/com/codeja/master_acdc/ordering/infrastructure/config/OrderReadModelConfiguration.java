package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.OrderDetailsQuery;
import com.codeja.master_acdc.ordering.application.port.OrderSummaryQuery;
import com.codeja.master_acdc.ordering.application.port.OrderSupportQuery;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSummary;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSupport;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.DailySalesProjectionListener;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.OrderDetailProjectionListener;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.OrderSummaryProjectionListener;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.LegacyOrderProjectionPass;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.LegacyOrderProjectionStartupRunner;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.DailySalesIndexInitializer;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.DailySalesProjector;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.MongoOrderDetails;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.MongoOrderSummaries;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.MongoOrderSupport;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderDetailProjector;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderReadModelIndexInitializer;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderSummaryProjector;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderSupportProjector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
public class OrderReadModelConfiguration {
  /** Lab S48: el entrenamiento de la AOT cache arranca sin Mongo y no puede crear índices. */
  private static final String CREATE_INDEXES = "shop.projections.create-indexes";

  @Bean
  OrderSummaryQuery orderSummaryQuery(
      MongoTemplate mongo,
      @Value("${shop.projections.summaries.collection:order_summaries}") String collection) {
    return new MongoOrderSummaries(mongo, collection);
  }

  @Bean
  OrderDetailsQuery orderDetailsQuery(
      MongoTemplate mongo,
      @Value("${shop.projections.details.collection:order_details}") String collection) {
    return new MongoOrderDetails(mongo, collection);
  }

  @Bean
  OrderSupportQuery orderSupportQuery(
      MongoTemplate mongo,
      @Value("${shop.projections.details.collection:order_details}") String collection) {
    return new MongoOrderSupport(mongo, collection);
  }

  @Bean(initMethod = "initialize")
  @ConditionalOnProperty(name = CREATE_INDEXES, havingValue = "true", matchIfMissing = true)
  OrderReadModelIndexInitializer orderReadModelIndexes(
      MongoTemplate mongo,
      @Value("${shop.projections.summaries.collection:order_summaries}") String summaries,
      @Value("${shop.projections.details.collection:order_details}") String details) {
    return new OrderReadModelIndexInitializer(mongo, summaries, details);
  }

  @Bean
  ProjectDailySales dailySalesProjector(
      MongoTemplate mongo,
      @Value("${shop.projections.daily-sales.contributions:daily_sales_contributions}")
          String contributions,
      @Value("${shop.projections.daily-sales.days:daily_sales}") String days) {
    return new DailySalesProjector(mongo, contributions, days);
  }

  @Bean(initMethod = "initialize")
  @ConditionalOnProperty(name = CREATE_INDEXES, havingValue = "true", matchIfMissing = true)
  DailySalesIndexInitializer dailySalesIndexes(
      MongoTemplate mongo,
      @Value("${shop.projections.daily-sales.contributions:daily_sales_contributions}")
          String contributions,
      @Value("${shop.projections.daily-sales.days:daily_sales}") String days) {
    return new DailySalesIndexInitializer(mongo, contributions, days);
  }

  @Bean
  ProjectOrderSummary projectOrderSummary(
      MongoTemplate mongo,
      @Value("${shop.projections.summaries.collection:order_summaries}") String collection) {
    return new OrderSummaryProjector(mongo, collection);
  }

  @Bean
  ProjectOrderDetail projectOrderDetail(
      MongoTemplate mongo,
      @Value("${shop.projections.details.collection:order_details}") String collection) {
    return new OrderDetailProjector(mongo, collection);
  }

  @Bean
  ProjectOrderSupport projectOrderSupport(
      MongoTemplate mongo,
      @Value("${shop.projections.details.collection:order_details}") String collection) {
    return new OrderSupportProjector(mongo, collection);
  }

  @Bean
  OrderSummaryProjectionListener orderSummaryProjectionListener(
      ProjectOrderSummary summaryProjector) {
    return new OrderSummaryProjectionListener(summaryProjector);
  }

  @Bean
  OrderDetailProjectionListener orderDetailProjectionListener(
      ProjectOrderDetail detailProjector, ProjectOrderSupport supportProjector) {
    return new OrderDetailProjectionListener(detailProjector, supportProjector);
  }

  @Bean
  DailySalesProjectionListener dailySalesProjectionListener(ProjectDailySales dailySales) {
    return new DailySalesProjectionListener(dailySales);
  }

  @Bean
  LegacyOrderProjectionPass legacyOrderProjectionPass(
      JdbcTemplate jdbc,
      ProjectOrderSummary summaryProjector,
      ProjectOrderDetail detailProjector,
      ProjectDailySales dailySales) {
    return new LegacyOrderProjectionPass(jdbc, summaryProjector, detailProjector, dailySales);
  }

  @Bean
  @ConditionalOnProperty(name = "shop.projections.legacy-rebuild-on-startup", havingValue = "true")
  LegacyOrderProjectionStartupRunner legacyOrderProjectionStartupRunner(
      LegacyOrderProjectionPass pass) {
    return new LegacyOrderProjectionStartupRunner(pass);
  }
}
