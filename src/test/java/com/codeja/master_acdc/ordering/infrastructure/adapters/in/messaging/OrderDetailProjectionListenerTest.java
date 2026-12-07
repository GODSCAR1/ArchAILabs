package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSupport;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class OrderDetailProjectionListenerTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final ProjectOrderDetail details = mock(ProjectOrderDetail.class);
  private final ProjectOrderSupport support = mock(ProjectOrderSupport.class);
  private final OrderDetailProjectionListener listener =
      new OrderDetailProjectionListener(details, support);

  @Test
  void should_write_metadata_before_state_when_lifecycle_event_is_valid() {
    listener.onOrderEvent(message("order-rejected"));
    var order = inOrder(support, details);
    order.verify(support).project(any());
    order.verify(details).project(any());
  }

  @Test
  void should_write_only_support_when_progress_event_arrives() {
    listener.onOrderEvent(message("order-checkout-progressed"));
    verify(support).project(any());
    verifyNoInteractions(details);
  }

  @Test
  void should_write_nothing_when_rejection_metadata_is_invalid() {
    var tree = tree("order-rejected");
    ((ObjectNode) tree.path("payload")).remove("reason");
    assertThatThrownBy(() -> listener.onOrderEvent(JSON.treeToValue(tree, OrderEventMessage.class)))
        .isInstanceOf(OrderProjectionRejectedException.class);
    verifyNoInteractions(details, support);
  }

  @Test
  void should_write_nothing_when_lifecycle_validation_fails() {
    var tree = tree("order-placed");
    ((ObjectNode) tree.path("payload")).put("placedAt", "2026-12-01T00:00:00Z");
    assertThatThrownBy(() -> listener.onOrderEvent(JSON.treeToValue(tree, OrderEventMessage.class)))
        .isInstanceOf(OrderProjectionRejectedException.class);
    verifyNoInteractions(details, support);
  }

  private static OrderEventMessage message(String name) {
    return JSON.treeToValue(tree(name), OrderEventMessage.class);
  }

  private static ObjectNode tree(String name) {
    return (ObjectNode) JSON.readTree(Path.of("api/events", name + ".v1.example.json").toFile());
  }
}
