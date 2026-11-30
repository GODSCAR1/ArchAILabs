# Proposal

## Why

El paso final del lab S23 sustituye OpenFeign por el cliente declarativo nativo ya utilizado para Catálogo. La migración debe demostrar que el contrato de autorización de pagos permanece estable y permitir retirar Spring Cloud de la aplicación raíz.

## What Changes

- Sustituir el cliente Feign por una interfaz `@HttpExchange`, registrada con `@ImportHttpServices` en el grupo `payments`.
- Configurar exclusivamente ese grupo con la URL y los timeouts actuales, reenvío del JWT autenticado y traducción de errores de respuesta.
- Sustituir el conocimiento de Feign de `PaymentsAdapter` por las excepciones del cliente Spring, manteniendo el puerto `PaymentGateway`, los resultados, las excepciones de negocio y la ausencia de reintentos automáticos. Dominio y aplicación permanecen aislados de HTTP.
- Retirar el starter OpenFeign, y el BOM y la propiedad de versión de Spring Cloud si no quedan consumidores en el POM raíz. Eliminar las propiedades de test exclusivas de Feign.
- Mantener todos los tests existentes sin cambios, en especial el guardián `PaymentsAdapterIT`. Documentar en el lab los ficheros realmente afectados, las dependencias retiradas y la conclusión sobre aislamiento.

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

Ninguna. Es un refactor sin cambios de requisitos ni comportamiento observable. Se conserva `order-payment` y el contrato del delta `payment-authorizations` del change previo `add-payments-service`, todavía sin archivar. Se declara `skip_specs: true`: el delta de specs es vacío deliberadamente y no se crean requisitos artificiales de implementación.

## Impact

- Aplicación raíz (`ordering-service`): adaptador saliente de pagos y su ensamblado; no se modifica `payments-service`, Catálogo ni el gateway.
- `pom.xml`: retirada acotada a las dependencias sin uso, autorizada por `.acdc/protected-window.txt`. `spring-boot-starter-restclient` ya está instalado; no se añaden dependencias.
- `src/test/resources/application-test.properties`: retirada de `spring.cloud.openfeign.*`, conservando el timeout compartido.
- `docs/lab-s23.md`: sección «Migración de Feign a @HttpExchange». El comentario de evidencia en `docs/architecture/workspace.dsl` apuntará al cliente nuevo, sin alterar componentes ni relaciones.
- Sin cambios en endpoints, payloads, idempotencia, moneda, permisos, persistencia, pedido, stock ni transacciones. No se requieren nuevas fronteras ni decisiones sobre hotspots abiertos.

## Non-goals

- Implementar este cambio durante la propuesta.
- Modificar guardianes, matrices de seguridad, reglas de arquitectura, ADR o mapa de contextos.
- Introducir reintentos, circuit breakers, DTO compartidos, abstracciones generales para otros clientes o nuevas propiedades de configuración.
- Resolver caducidad de reservas, fijación de precios u otros hotspots de negocio; actualizar las specs principales o archivar changes.
