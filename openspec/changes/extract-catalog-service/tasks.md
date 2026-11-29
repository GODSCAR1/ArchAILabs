# Tasks

## 1. Punto de control: servicio independiente, raíz intacta

- [x] 1.1 Copiar código y tests de Catálogo con paquetes intactos a `catalog-service/`, crear `CatalogServiceApplication`, Maven independiente y wrapper; verificar compilación y tests de caracterización originales sin cambiar aserciones.
- [x] 1.2 Reproducir pipeline y umbrales de raíz usando `../config/`, sin JPA/Flyway/PostgreSQL; copiar literalmente las reglas ArchUnit aplicables y sus `because`. Verificar análisis, JaCoCo, Failsafe y guardianes del servicio.
- [x] 1.3 Copiar soporte Mongo/Redis y tokens de gestor, adaptar únicamente preparación de datos y ejecutar cada IT de Catálogo copiado con Failsafe; verificar sus aserciones originales.
- [x] 1.4 Añadir `catalog-service/AGENTS.md` con frontera, contratos público e internos y frase literal «No modifiques código fuera de este directorio.»; verificar contenido mediante revisión del fichero.
- [x] 1.5 Con Docker disponible, ejecutar `bash ./verify-quality.sh --full` en raíz y la orden equivalente documentada en `catalog-service/`; ambos deben pasar antes de avanzar.

## 2. Punto de control: integración HTTP con catálogo aún en raíz

- [x] 2.0 Detenerse y pedir a la persona los cambios protegidos de este punto (`pom.xml`: cliente HTTP; `application.properties`: grupos catalog y catalog-stock y `shop.services.*`; guardianes: `inventory.api.StockProjection` y `inventory.api.ServiceTokens` implementado por Identidad); verificar los diffs humanos y los guardianes afectados antes de continuar.
- [x] 2.1 Implementar resource server y endpoints internos en el servicio; recuperar `CatalogPricesMongoAdapter` y sus dos tests detrás de GET `/internal/catalog/prices`, con un puerto propio en `application/port` en lugar de `catalog.api`; verificar `@DisplayName("Consulta parcial de precios")`, `@DisplayName("Consulta de precios sin autenticación")`, `@DisplayName("Proyección de stock autenticada")`, `@DisplayName("Proyección de stock sin permiso")`, `@DisplayName("Proyección de stock sin autenticación")`, `@DisplayName("Proyección ignora productos desconocidos")` y `@DisplayName("Token de servicio no accede como usuario a catálogo")`; ejecutar los IT afectados y los tests públicos originales.
- [x] 2.2 Añadir cliente HTTP de precios, propagación bearer, timeouts y traducción de errores; WireMock verifica HTTP 200, ausencia, 5xx, demora de 3 s y conexión reiniciada, con `@DisplayName("Catálogo falla al consultar precios")`, `@DisplayName("Catálogo tarda demasiado en responder")` y `@DisplayName("Falta precio en la respuesta del catálogo")`; comprobar que demora termina antes de 2,5 s.
- [x] 2.3 Implementar `inventory.api.ServiceTokens` en `identity.infrastructure.adapters.out.inventory` y verificar firma, issuer, audiencia `catalog-service` distinta de la de usuario, sujeto, rol y vida corta con `shop.jwt.service-audience` y `shop.jwt.service-token-ttl`; comprobar `@DisplayName("Token de servicio no accede a pedidos")` en un IT nuevo sin tocar la matriz protegida, `Role.java` ni `HttpSecurityConfiguration`.
- [x] 2.4 Implementar `inventory.api.StockProjection`, cliente autenticado en `inventory.infrastructure.adapters.out.http` con el grupo `catalog-stock` y lectura por lotes; verificar con WireMock payload, bearer, errores y ceros para ids sin saldo, más invalidación de caché en Catálogo.
- [x] 2.5 Trasladar job a Inventario manteniendo intervalo y habilitación; publicar todas sus filas de stock por lotes y verificar `@DisplayName("Reconciliación periódica recupera fallo")`. En Catálogo, comprobar con `@DisplayName("Producto nuevo comienza sin stock")` que un producto nuevo empieza con `availableStock` cero.
- [x] 2.6 Sacar HTTP de la transacción del relay, marcar condicionalmente y probar concurrencia, duplicados, fallos y recuperación con `@DisplayName("Reintento de disponibilidad")` y `OutboxRelayIdempotencyIT`. Mantener el módulo Catálogo de raíz sin consumidores; adaptar fixtures sin cambiar aserciones y ejecutar pruebas existentes de pago y proyección y cada IT modificado.
- [x] 2.7 Con Docker disponible, ejecutar `bash ./verify-quality.sh --full` en raíz y la orden equivalente documentada en `catalog-service/`; ambos deben pasar antes de avanzar.

## 3. Punto de control: retirar catálogo de raíz

- [ ] 3.1 Detenerse y pedir a la persona los cambios protegidos restantes de `pom.xml`, configuración, guardianes y scripts según la propuesta; comprobar diffs y ejecutar guardianes sin reducir reglas o umbrales antes de continuar.
- [ ] 3.2 Retirar de raíz Catálogo y solo sus dependencias exclusivas, adaptar fixtures sin cambiar lo que comprueban y ejecutar los tests de caracterización y todos los IT modificados.
- [ ] 3.3 Actualizar `docs/architecture/workspace.dsl` con contenedor, relaciones y ficheros justificativos; verificar Structurizr validate y coherencia con ADR 0017 y mapa de contextos.
- [ ] 3.4 Con Docker disponible, ejecutar `bash ./verify-quality.sh --full` en raíz y la orden equivalente documentada en `catalog-service/`; ambos deben pasar, junto con cada IT nuevo o modificado.
