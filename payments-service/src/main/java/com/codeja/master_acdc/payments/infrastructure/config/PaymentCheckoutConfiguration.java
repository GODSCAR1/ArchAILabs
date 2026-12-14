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
import com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway.PaymentGatewayAdapter;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway.PaymentGatewayClient;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway.PaymentGatewayInvoker;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.messaging.PaymentRepliesKafkaRelay;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence.PaymentEventsAdapter;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence.PaymentRepositoryAdapter;
import com.codeja.master_acdc.payments.infrastructure.tracing.TraceContext;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.tracing.Tracer;
import java.net.http.HttpClient;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.http.client.JdkClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.ClientHttpRequestFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.service.registry.ImportHttpServices;

/** Ensambla el participante de Pagos: reloj, persistencia, pasarela, outbox y casos de uso. */
@Configuration
@EnableScheduling
@ImportHttpServices(group = "payment-gateway", types = PaymentGatewayClient.class)
public class PaymentCheckoutConfiguration {
  private final SagaGate sagaGate = new SagaGate();

  // WireMock 3 no lee el cuerpo de un POST con upgrade h2c; se fuerza HTTP/1.1 sin perder los
  // timeouts que Boot aplica con spring.http.serviceclient.payment-gateway.*.
  @Bean
  ClientHttpRequestFactoryBuilderCustomizer<JdkClientHttpRequestFactoryBuilder>
      paymentGatewayHttp11() {
    return builder ->
        builder.withHttpClientCustomizer(
            httpClient -> httpClient.version(HttpClient.Version.HTTP_1_1));
  }

  @Bean
  Clock paymentsClock() {
    return Clock.systemUTC();
  }

  @Bean
  PaymentRepository paymentRepository(JdbcTemplate jdbc, Clock paymentsClock) {
    return new PaymentRepositoryAdapter(jdbc, paymentsClock);
  }

  @Bean
  PaymentGatewayInvoker paymentGatewayInvoker(PaymentGatewayClient client) {
    return new PaymentGatewayInvoker(client);
  }

  @Bean
  PaymentGateway paymentGateway(PaymentGatewayInvoker invoker) {
    return new PaymentGatewayAdapter(invoker);
  }

  @Bean
  PublishPaymentEvents publishPaymentEvents(JdbcTemplate jdbc, TraceContext trace) {
    return new PaymentEventsAdapter(jdbc, trace);
  }

  @Bean
  CapturePaymentUseCase capturePaymentUseCase(
      PaymentRepository paymentRepository,
      PaymentGateway paymentGateway,
      PublishPaymentEvents publishPaymentEvents,
      Clock paymentsClock,
      PlatformTransactionManager manager) {
    return new TransactionalCapturePayment(
        new CapturePaymentService(paymentRepository, publishPaymentEvents, paymentsClock),
        paymentGateway,
        new TransactionTemplate(manager),
        sagaGate);
  }

  @Bean
  RefundPaymentUseCase refundPaymentUseCase(
      PaymentRepository paymentRepository,
      PaymentGateway paymentGateway,
      PublishPaymentEvents publishPaymentEvents,
      Clock paymentsClock,
      PlatformTransactionManager manager) {
    return new TransactionalRefundPayment(
        new RefundPaymentService(paymentRepository, publishPaymentEvents, paymentsClock),
        paymentGateway,
        new TransactionTemplate(manager),
        sagaGate);
  }

  @Bean
  PaymentGatewayCircuitBreakerLogger paymentGatewayCircuitBreakerLogger(
      CircuitBreakerRegistry circuitBreakers) {
    return new PaymentGatewayCircuitBreakerLogger(circuitBreakers);
  }

  @Bean
  PaymentCheckoutListener paymentCheckoutListener(
      CapturePaymentUseCase capturePaymentUseCase,
      RefundPaymentUseCase refundPaymentUseCase,
      Tracer tracer) {
    return new PaymentCheckoutListener(capturePaymentUseCase, refundPaymentUseCase, tracer);
  }

  @Bean
  PaymentRepliesKafkaRelay paymentRepliesKafkaRelay(
      JdbcTemplate jdbc,
      PlatformTransactionManager manager,
      @Qualifier("paymentRepliesProducerFactory") ProducerFactory<Object, Object> producerFactory,
      TraceContext trace) {
    return new PaymentRepliesKafkaRelay(
        jdbc, new TransactionTemplate(manager), producerFactory, trace);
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
