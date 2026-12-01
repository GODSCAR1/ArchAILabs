# Design

## Context

`CatalogInternalController` publica precios por UUID, sin nombre; la ficha pública usa SKU. `OrderDetail` contiene líneas con UUID y `OrderController` comparte `OrderResponse` con operaciones de escritura. La seguridad del catálogo aplica audiencia de usuario a las rutas internas salvo la proyección de stock.

## Goals / Non-Goals

**Goals:** consultar los nombres en lote después de autorizar y localizar el pedido, sin transacción abierta durante HTTP y sin modificar las demás respuestas de pedido.

**Non-Goals:** cambiar precios, la seguridad existente o almacenar nombres en Pedidos.

## Decisions

- Publicar primero GET `/internal/catalog/products?ids=...`, con proyección Mongo de id, SKU y nombre en una consulta, omitiendo ausentes. Un endpoint por producto produciría llamadas proporcionales a las líneas; reutilizar precios cambiaría su contrato y está fuera del alcance autorizado.
- Aplicar la misma política que precios y reenviar el JWT del usuario; no cambiar configuración de seguridad. Añadir exclusivamente los casos nuevos de la matriz en la ruta autorizada por la ventana protegida.
- En Pedidos, usar puerto de salida de negocio, adaptador HTTP con DTO propio y cliente `@HttpExchange`, configurado con timeouts de conexión y lectura. Enriquecer solo el detalle y conservar el filtrado por propietario previo a la llamada; no consultar Catálogo para un pedido invisible.
- Interpretar respuesta correcta con productos omitidos como disponible. Los fallos remotos o de transporte degradables producen nombres nulos y disponibilidad falsa; distinguir respuestas HTTP por estado y tipo cuando corresponda, sin registrar cuerpos ni credenciales. Comprobar expresamente 4xx, 5xx, timeout y conexión reiniciada.
- Separar el DTO de detalle si fuera necesario para no cambiar las respuestas de creación y cancelación. Regenerar los contratos desde la aplicación y comprobar compatibilidad, sin editar YAML a mano.
- Actualizar mínimamente `docs/architecture/workspace.dsl` para reflejar la consulta, con referencia a su adaptador, sin alterar claves de vistas.

## Reglas de arquitectura

- ADR 0013: Catálogo y Pedidos son contextos separados; no se amplía el shared kernel.
- ADR 0014 y ADR 0017: Pedidos consulta Catálogo únicamente por su API HTTP desde infraestructura; sin acceso a documentos o repositorios ajenos. ArchUnit comprueba que dominio y aplicación no dependen de clientes HTTP, que las dependencias apuntan hacia el dominio y que los adaptadores no se conocen entre sí.
- La relación 1 ya está aprobada en `docs/domain/context-map.md`; ninguna tabla ni frontera nueva.

## Risks / Trade-offs

- [Catálogo lento aumenta la latencia] → timeouts explícitos y pruebas WireMock de lentitud.
- [Confundir producto ausente con caída] → respuesta por lote con ausentes omitidos y pruebas específicas.
- [Cambio de contrato compartido afecta escrituras] → DTO de detalle diferenciado y comprobación de compatibilidad.
- [Ventana protegida abierta] → añadir solo casos nuevos a la matriz; una persona revisa y cierra la ventana.

## Migration Plan

Publicar y verificar primero el proveedor compatible; desplegar después el consumidor. Al revertir, retirar primero el consumidor y conservar el endpoint añadido hasta que no tenga clientes.
