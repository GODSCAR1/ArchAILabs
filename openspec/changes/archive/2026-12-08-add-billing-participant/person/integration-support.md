# PERSONA — Soporte común de integración

Destinos protegidos: `src/test/java/com/codeja/master_acdc/IntegrationTest.java` y, solo si es
necesario, `IntegrationTestBeans.java`. Aplicación humana tras disponer de las clases Billing;
no se propone contexto, perfil, contenedor o base de datos adicional.

## Cambios mínimos en la base

1. Añadir `billing_checkout_outbox` y `billing_invoice` a la lista de limpieza compartida, manteniendo
   su comportamiento contra esquemas que aún no tienen las tablas. Conservar orden y resto de tablas.
2. Inyectar el relay real de Billing. Ampliar `awaitCheckoutFixedPoint()` para publicar sus pendientes,
   contar también su outbox y esperar lag cero del grupo `billing-checkout` en
   `billing.checkout-commands`, antes de truncar. No resetear offsets ni borrarlos para pasar tests.
3. Conservar drenado de respuestas y de proyecciones y el lock de Testcontainers entre procesos.
   Un participante debe estar inactivo antes de borrar sus filas, no limpiarse con consumidores en vuelo.
4. Si se necesita fallo dirigido del outbox, incorporar un spy de `billing.domain.port.PublishInvoiceEvents`
   a esta base, disponible para todos, llamando al adaptador real salvo el fallo concreto.
   Es un fallo de almacenamiento simulado sobre un puerto real, no mock de una query o DB.
5. Para fallos del relay, preferir la frontera Kafka o un constructor propio del relay en el test con
   JDBC/transaction manager reales. No añadir un mock del broker a un IT ni un spy local de contexto.

Los tests Billing extienden la base y añaden fixtures después de su limpieza, sin @Import,
@TestPropertySource, @MockitoBean, @MockitoSpyBean, @ActiveProfiles, @DirtiesContext ni contenedores.
Tiempo con spiedClock y Awaitility; ninguna espera de Thread.sleep.

## TestcontainersConfiguration y configuración de aplicación

**Sin cambios previstos.** Se reutilizan PostgreSQL/Kafka y connection details existentes.
Los schedulers/config de Billing pueden seguir el patrón Inventory con valores por defecto locales,
sin añadir en este primer change el plazo de factura a application*.properties.
No se altera Compose, POM, scripts ni verify-quality.

## Respuestas del participante en esta etapa

El orquestador no entiende InvoiceIssued hasta el segundo change. Los IT de Billing observan el
contrato raw de su respuesta en el canal compartido; no atribuyen su recepción al dominio de la
SAGA. Una respuesta de prueba entregada al coordinador antiguo puede ir al DLT por tipo no soportado,
como ya exige su contrato. No cambiar offsets, parar el grupo permanentemente ni aflojar validación
para esconderlo. Los tests v2 de progreso sí deben comprobar ausencia en DLT para los cuatro lectores.

## Verificación de la adaptación humana

- `IntegrationTestInfrastructureIT`: conserva un único contexto y limpieza de tablas.
- Nuevos `BillingParticipantIT` y `BillingAtomicityIT`: aislamiento entre métodos y respuesta repetible.
- Suite completa ordering/identity: ninguna contaminación por respuestas/outboxes de Billing.
- `TableOwnershipTest`: propietario de ambas tablas y ningún SQL de otro contexto.
- Si otro guardián necesita cambiar, detenerse y elevar el diff exacto; no crear compatibilidad artificial.
