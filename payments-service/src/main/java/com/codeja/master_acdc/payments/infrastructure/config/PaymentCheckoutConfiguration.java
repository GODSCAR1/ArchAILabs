package com.codeja.master_acdc.payments.infrastructure.config;

import com.codeja.master_acdc.payments.application.CapturePaymentService;
import com.codeja.master_acdc.payments.application.RefundPaymentService;
import com.codeja.master_acdc.payments.application.port.CapturePaymentUseCase;
import com.codeja.master_acdc.payments.application.port.RefundPaymentUseCase;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import com.codeja.master_acdc.payments.domain.port.PaymentRepository;
import com.codeja.master_acdc.payments.domain.port.PublishPaymentEvents;
import com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging.PaymentCheckoutListener;
import com.codeja.master_acdc.payments.infrastructure.adapters.in.scheduler.ScheduledPaymentRepliesRelay;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway.FakePaymentGateway;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway.FakePaymentGatewayBehavior;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.messaging.PaymentRepliesKafkaRelay;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence.PaymentEventsAdapter;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence.PaymentRepositoryAdapter;
import java.math.BigDecimal;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Ensambla el participante de Pagos: reloj, persistencia, pasarela, outbox y casos de uso. */
@Configuration
@EnableScheduling
public class PaymentCheckoutConfiguration {
  @Bean
  Clock paymentsClock() {
    return Clock.systemUTC();
  }

  @Bean
  PaymentRepository paymentRepository(JdbcTemplate jdbc, Clock paymentsClock) {
    return new PaymentRepositoryAdapter(jdbc, paymentsClock);
  }

  @Bean
  FakePaymentGatewayBehavior fakePaymentGatewayBehavior(
      @Value("${payments.fake-gateway.approved-amount}") BigDecimal approved,
      @Value("${payments.fake-gateway.declined-amount}") BigDecimal declined,
      @Value("${payments.fake-gateway.no-response-amount}") BigDecimal noResponse,
      @Value("${payments.fake-gateway.captured-no-response-amount}")
          BigDecimal capturedNoResponse) {
    return new FakePaymentGatewayBehavior(approved, declined, noResponse, capturedNoResponse);
  }

  @Bean
  PaymentGateway paymentGateway(
      JdbcTemplate jdbc,
      FakePaymentGatewayBehavior fakePaymentGatewayBehavior,
      Clock paymentsClock) {
    return new FakePaymentGateway(jdbc, fakePaymentGatewayBehavior, paymentsClock);
  }

  @Bean
  PublishPaymentEvents publishPaymentEvents(JdbcTemplate jdbc) {
    return new PaymentEventsAdapter(jdbc);
  }

  @Bean
  CapturePaymentUseCase capturePaymentUseCase(
      PaymentRepository paymentRepository,
      PaymentGateway paymentGateway,
      PublishPaymentEvents publishPaymentEvents,
      Clock paymentsClock,
      PlatformTransactionManager manager) {
    return new TransactionalCapturePayment(
        new CapturePaymentService(
            paymentRepository, paymentGateway, publishPaymentEvents, paymentsClock),
        new TransactionTemplate(manager));
  }

  @Bean
  RefundPaymentUseCase refundPaymentUseCase(
      PaymentRepository paymentRepository,
      PaymentGateway paymentGateway,
      PublishPaymentEvents publishPaymentEvents,
      Clock paymentsClock,
      PlatformTransactionManager manager) {
    return new TransactionalRefundPayment(
        new RefundPaymentService(
            paymentRepository, paymentGateway, publishPaymentEvents, paymentsClock),
        new TransactionTemplate(manager));
  }

  @Bean
  PaymentCheckoutListener paymentCheckoutListener(
      CapturePaymentUseCase capturePaymentUseCase, RefundPaymentUseCase refundPaymentUseCase) {
    return new PaymentCheckoutListener(capturePaymentUseCase, refundPaymentUseCase);
  }

  @Bean
  PaymentRepliesKafkaRelay paymentRepliesKafkaRelay(
      JdbcTemplate jdbc,
      PlatformTransactionManager manager,
      @Qualifier("paymentRepliesProducerFactory") ProducerFactory<Object, Object> producerFactory) {
    return new PaymentRepliesKafkaRelay(
        jdbc,
        new TransactionTemplate(manager),
        producerFactory,
        PaymentCheckoutKafkaConfiguration.REPLIES_TOPIC);
  }

  @Bean
  @ConditionalOnProperty(
      name = "payments.checkout.relay.enabled",
      havingValue = "true",
      matchIfMissing = true)
  ScheduledPaymentRepliesRelay scheduledPaymentRepliesRelay(
      PaymentRepliesKafkaRelay paymentRepliesKafkaRelay) {
    return new ScheduledPaymentRepliesRelay(paymentRepliesKafkaRelay::publishPending);
  }
}
