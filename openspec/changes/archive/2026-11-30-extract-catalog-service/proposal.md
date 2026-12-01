# Proposal

## Why

Catálogo comparte despliegue y acceso a datos con Pedidos e Inventario. El ADR 0017 aprueba separar sus responsabilidades y convertir las integraciones en contratos HTTP explícitos, sin cambiar la API pública.

## What Changes

- Crear un servicio Maven independiente de Catálogo con MongoDB, Redis, seguridad y pipeline propios; retirar después Catálogo de la raíz.
- Consultar precios mediante HTTP con JWT de usuario y responder 503 reintentable si Catálogo no está disponible; conservar el 422 cuando falte un precio.
- Publicar la disponibilidad desde Inventario por HTTP con token de servicio, fuera de la transacción del relay, con reintentos y reconciliación.
- Conservar las comprobaciones existentes de caracterización e integración; actualizar arquitectura y verificar los tres puntos de control.
- **BREAKING** para integradores internos: las APIs Java de Catálogo se sustituyen por endpoints HTTP; no cambia el contrato público de catálogo.

## Capabilities

### New Capabilities

- `catalog-service-integration`: contratos internos de precios, proyección de stock y autenticación entre servicios.

### Modified Capabilities

- `order-payment`: indisponibilidad de Catálogo durante el cálculo de importe.

## Impact

Catálogo, Pedidos, Inventario, Identidad, seguridad, pruebas y arquitectura documentada. Según ADR 0017 §7, los tokens de servicio tienen audiencia `catalog-service`, distinta de la audiencia de usuario. La API pública existente y sus aserciones se conservan.

## Non-goals

- Implementar gateway, servicio de pagos, mensajería entre servicios o decisiones de negocio pendientes sobre precios y stock.
- Introducir un módulo común o cambiar límites, umbrales y reglas de calidad para pasar verificaciones.

## Cambios en zona protegida

Una persona debe realizar y revisar los siguientes cambios en el punto de control correspondiente; este change no autoriza al agente a editar esos archivos:

- `pom.xml` de raíz: añadir configuración del cliente HTTP y retirar dependencias exclusivas de Catálogo al retirarlo; conservar versiones y umbrales de calidad.
- `src/main/resources/application*`: configurar URL y timeouts del cliente catalog y mantener la propiedad de intervalo del job.
- `src/test/java/com/codeja/master_acdc/architecture/ContextMapTest.java`: catalogar los nuevos puertos `inventory.api.StockProjection` y `inventory.api.ServiceTokens` autorizados por ADR 0017, permitir a Identidad implementar `inventory.api` desde infraestructura y retirar excepciones obsoletas de Catálogo.
- `src/test/java/com/codeja/master_acdc/architecture/TableOwnershipTest.java`: retirar exclusivamente la excepción de lectura de stock desde Catálogo cuando desaparezca el código.
- Reglas protegidas de ArchUnit de raíz y `src/test/resources/archunit_store/`: una persona decide los ajustes mínimos inevitables por la extracción, sin debilitar reglas ni introducir deuda en la línea base.
- `verify-quality.sh` y `scripts/`: adaptar rutas, inventarios y verificaciones estrictamente necesarias para comprobar ambos proyectos y los tres puntos de control, sin reducir cobertura ni análisis.
- Si la configuración de integración compartida protegida necesita cambios para conservar los IT, una persona adapta `IntegrationTest`, `IntegrationTestBeans` o `TestcontainersConfiguration` sin crear contextos extra ni debilitar aserciones.
