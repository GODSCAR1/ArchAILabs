package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.OrderDetailsQuery;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionBatch;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionControl;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionProcessor;
import com.codeja.master_acdc.ordering.application.port.OrderSummaryQuery;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSummary;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.OrderDetailProjectionRunner;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.OrderProjectionProcessorAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.OrderSummaryProjectionRunner;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.DailySalesIndexInitializer;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.DailySalesProjector;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.MongoOrderDetails;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.MongoOrderSummaries;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderDetailProjector;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderReadModelIndexInitializer;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderSummaryProjector;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
public class OrderReadModelConfiguration {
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

  @Bean(initMethod = "initialize")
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
  DailySalesIndexInitializer dailySalesIndexes(
      MongoTemplate mongo,
      @Value("${shop.projections.daily-sales.contributions:daily_sales_contributions}")
          String contributions,
      @Value("${shop.projections.daily-sales.days:daily_sales}") String days) {
    return new DailySalesIndexInitializer(mongo, contributions, days);
  }

  @Bean
  OrderProjectionControl orderProjectionControl(
      @Value("${shop.projections.enabled:true}") boolean enabled) {
    return new CoordinatedOrderProjections(enabled);
  }

  @Bean
  OrderProjectionProcessor summaryProjectionProcessor(
      JdbcTemplate jdbc,
      ProjectOrderSummary projector,
      Clock clock,
      @Value("${shop.projections.summaries.name:order-summaries}") String name,
      @Value("${shop.projections.batch-size:100}") int batchSize) {
    return new OrderProjectionProcessorAdapter(jdbc, projector::project, clock, name, batchSize);
  }

  @Bean
  OrderProjectionProcessor detailProjectionProcessor(
      JdbcTemplate jdbc,
      ProjectOrderDetail projector,
      Clock clock,
      @Value("${shop.projections.details.name:order-details}") String name,
      @Value("${shop.projections.batch-size:100}") int batchSize) {
    return new OrderProjectionProcessorAdapter(jdbc, projector::project, clock, name, batchSize);
  }

  @Bean
  OrderProjectionBatch summaryProjectionBatch(
      @Qualifier("summaryProjectionProcessor") OrderProjectionProcessor processor,
      PlatformTransactionManager manager,
      OrderProjectionControl control) {
    return new TransactionalOrderProjectionBatch(
        processor, new TransactionTemplate(manager), control);
  }

  @Bean
  OrderProjectionBatch detailProjectionBatch(
      @Qualifier("detailProjectionProcessor") OrderProjectionProcessor processor,
      PlatformTransactionManager manager,
      OrderProjectionControl control) {
    return new TransactionalOrderProjectionBatch(
        processor, new TransactionTemplate(manager), control);
  }

  @Bean
  OrderSummaryProjectionRunner orderSummaryProjectionRunner(
      @Qualifier("summaryProjectionBatch") OrderProjectionBatch batch) {
    return new OrderSummaryProjectionRunner(batch);
  }

  @Bean
  OrderDetailProjectionRunner orderDetailProjectionRunner(
      @Qualifier("detailProjectionBatch") OrderProjectionBatch batch) {
    return new OrderDetailProjectionRunner(batch);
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
}
