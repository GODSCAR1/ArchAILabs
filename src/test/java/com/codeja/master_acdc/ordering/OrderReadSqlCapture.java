package com.codeja.master_acdc.ordering;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.codeja.master_acdc.identity.SqlCapture;
import java.util.List;
import org.slf4j.LoggerFactory;

/** Captura solo sentencias del hilo observado, sin confundirlas con el consumo de outbox. */
public final class OrderReadSqlCapture implements AutoCloseable {
  private final String thread = Thread.currentThread().getName();
  private final Logger logger =
      (Logger) LoggerFactory.getLogger("org.springframework.jdbc.core.JdbcTemplate");
  private final Level previous = logger.getLevel();
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

  public OrderReadSqlCapture() {
    appender.start();
    logger.addAppender(appender);
    logger.setLevel(Level.DEBUG);
    SqlCapture.start();
  }

  public List<String> hibernate() {
    return SqlCapture.statements();
  }

  public List<String> jdbc() {
    return appender.list.stream()
        .filter(event -> event.getThreadName().equals(thread))
        .map(ILoggingEvent::getFormattedMessage)
        .filter(message -> message.startsWith("Executing ") && message.contains("SQL"))
        .toList();
  }

  @Override
  public void close() {
    SqlCapture.stop();
    logger.detachAppender(appender);
    logger.setLevel(previous);
    appender.stop();
  }
}
