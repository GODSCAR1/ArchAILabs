package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.codeja.master_acdc.catalog.application.port.CreateProductUseCase;
import com.codeja.master_acdc.catalog.application.port.EditProductUseCase;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.test.context.support.WithMockUser;

class CatalogMethodAuthorizationIT extends IntegrationTest {
  @Autowired private CreateProductUseCase create;
  @Autowired private EditProductUseCase edit;

  @BeforeEach
  void clear_repository_observations() {
    clearInvocations(spiedProducts, spiedProductEditing);
  }

  @ParameterizedTest
  @ValueSource(strings = {"create", "edit"})
  @WithMockUser(authorities = "order:create")
  @DisplayName("Permisos antes de consultar propiedad")
  void should_deny_before_delegation_when_bean_caller_lacks_permission(String command) {
    assertThatThrownBy(() -> invoke(command)).isInstanceOf(AccessDeniedException.class);
    verifyNoInteractions(spiedProducts, spiedProductEditing);
  }

  @ParameterizedTest
  @ValueSource(strings = {"create", "edit"})
  void should_reject_before_delegation_when_bean_caller_has_no_authentication(String command) {
    assertThatThrownBy(() -> invoke(command))
        .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    verifyNoInteractions(spiedProducts, spiedProductEditing);
  }

  @Test
  @WithMockUser(authorities = "product:write")
  void should_delegate_create_and_edit_when_caller_has_product_write() {
    assertThat(AopUtils.isAopProxy(create)).isTrue();
    assertThat(AopUtils.isAopProxy(edit)).isTrue();
    var product =
        create.create(
            "Authorized",
            "AUTH-" + UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT),
            BigDecimal.TEN);
    var changed = edit.edit(product.id(), "Changed", BigDecimal.ONE, 0L);
    assertThat(changed.name().value()).isEqualTo("Changed");
    verify(spiedProducts).save(product);
    verify(spiedProductEditing).findById(product.id());
  }

  private void invoke(String command) {
    switch (command) {
      case "create" -> create.create("Product", "AUTH-TEST", BigDecimal.TEN);
      case "edit" -> edit.edit(UUID.randomUUID(), "Product", BigDecimal.TEN, 0L);
      default -> throw new IllegalArgumentException(command);
    }
  }
}
