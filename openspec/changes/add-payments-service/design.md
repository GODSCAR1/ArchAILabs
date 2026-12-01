# Design

## Context

`RestPaymentGateway` envía `/authorizations`, COP y `order-<uuid>-<intento>`; la URL configurada ya termina en `/api/payments`. Actualmente traduce errores HTTP como indisponibilidad. El nuevo servicio solo simula la pasarela; `OrderPayments` permanece en ordering (ADR 0017 y fila 5 del mapa). La dependencia OpenFeign ya está en el pom de la raíz.

## Goals / Non-Goals

**Goals:** preservar la API de pedidos y su puerto, incluso en fallos; garantizar idempotencia frente a concurrencia y reinicios.

**Non-Goals:** introducir un contexto de negocio o compartir persistencia, DTOs o librerías nuevas entre servicios.

## Decisions

- Servicio hexagonal en `com.codeja.master_acdc.payments`, aplicación en `com.codeja.master_acdc.PaymentsServiceApplication`. `payments-service/AGENTS.md` incluirá literalmente «No modifiques código fuera de este directorio.» y delimitará su alcance como el de catálogo.
- Flyway crea la tabla de autorizaciones en el esquema propio `payments` con sujeto del JWT, clave, importe, moneda y resultado persistido, incluido rechazo; la restricción única es compuesta por sujeto y clave. La operación atómica y la restricción única resuelven carreras del mismo sujeto; ante conflicto se relee el resultado confirmado de ese sujeto y se compara el cuerpo. Otra persona con la misma clave obtiene una autorización independiente. Probar repetición tras reinicio y solicitudes concurrentes.
- Resource server RS256 consulta JWKS de `shop.services.ordering`, valida issuer y audiencia y deriva el permiso del rol, sin añadir claims. `order:confirm-own` permite POST; health es público. Los errores preservan ProblemDetail y challenge. La matriz concuerda con `Role.java`; no modificar la matriz protegida de la raíz. ADR 0017 admite la ventana de revocación hasta la expiración del token.
- `PaymentsFeignClient` usa `${shop.payments.base-url}` y `/authorizations`; `PaymentsAdapter` implementa `PaymentGateway` sin cambiarlo. Un interceptor Feign reenvía el bearer del usuario; no incluirlo en el adaptador ni registrar tokens. Configurar connect y read timeout desde `shop.payments.timeout` y desactivar reintentos automáticos. Feign y su `ErrorDecoder` se aíslan tras el puerto: frente a mantener RestClient, esto cumple el paso 5 y permite cambiar después el cliente sin cambiar pruebas del adaptador.
- Traducción: 200 AUTHORIZED → AUTHORIZED; 200 DECLINED, 402 y 409 → DECLINED; 5xx y conexión reiniciada → `PaymentUnavailableException`; timeout → `PaymentTimeoutException`. `PaymentResult` sigue siendo el enum del dominio y del puerto de ordering: `PaymentsAdapter` registra el estado HTTP y el `type` controlado del ProblemDetail de 402/409; si no hay `type`, solo el estado. Nunca registra cuerpo, `detail` ni cabeceras y devuelve `DECLINED` sin trasladar el motivo. Esto difiere del enunciado del lab «declined con el motivo» y se anotará en `docs/lab-s23.md`. Respuesta malformada o sin estado → indisponibilidad. No suponer que Feign distingue automáticamente timeout de otros fallos: probar la cadena real con WireMock.
- Actualizar mínimamente `workspace.dsl`: servicio simulado, persistencia propia, llamada de Pedidos y obtención JWKS; eliminar la relación obsoleta con pasarela externa y ajustar vistas dinámicas conservando sus claves. Justificar relaciones con archivos. La fila 5 ya permite HTTP y JWT; si al implementar se descubre una frontera adicional, proponer cambio del mapa y detenerse.

### Reglas de arquitectura

- En cada servicio domain solo depende de Java, dominio y concesiones documentadas; application solo de domain y application; infraestructura implementa puertos y config ensambla.
- Los adaptadores no dependen entre sí; entrada usa casos de uso, no puertos de salida. La persistencia pertenece exclusivamente a payments.
- La raíz no importa clases de payments-service ni accede a sus tablas; payments-service no depende de módulos de la raíz. La comunicación es HTTP según ADR 0013, 0014 y 0017.
- Copiar los guardianes de catálogo literalmente salvo reglas sin sujeto, incluyendo `PersistenceRulesTest`, dentro de las rutas exactas de la ventana; no debilitar reglas aplicables.

## Risks / Trade-offs

- [Carrera por sujeto y clave] → restricción única compuesta y prueba concurrente con PostgreSQL real; no depender solo de lectura previa.
- [Timeout confundido con caída] → prueba de retraso y reinicio de conexión por adaptador y excepción precisa.
- [Clave JWKS sin caché] → fallo cerrado 401; tokens revocados pueden ser aceptados hasta su caducidad (ADR 0017).
- [Ventana protegida] → comprobar que siga abierta antes de editar; no tocar pom, propiedades, mapa ni matriz de raíz.

## Migration Plan

Primero ejecutar el pipeline autónomo del servicio con su migración; después sustituir el adaptador y comprobar WireMock; por último ejecutar `verify-quality.sh --fast`. La persona ejecuta `--full` tras revisar y cerrar la ventana. Desplegar servicio y esquema antes de apuntar ordering; rollback del cliente conserva los datos persistidos, sin borrar migraciones ni autorizaciones.
