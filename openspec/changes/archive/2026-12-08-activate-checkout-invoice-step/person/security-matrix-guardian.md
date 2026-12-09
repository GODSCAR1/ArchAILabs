# Propuesta PERSONA — guardianes de la matriz de seguridad

Zona protegida (`scripts/protected-tests.txt`). El apply NO puede editar estos ficheros; la
verificación de `SecurityMatrixIT` queda en rojo hasta que una persona aplique estos cambios
mínimos, que no relajan ninguna aserción: solo actualizan los datos fijados y la versión del sobre.

## 1. `SecurityMatrixCheckoutOperations.java`

### 1.1 Semilla de la SAGA (línea ~123)

Antes:

```sql
'{"reservationTimeout":"PT10S","paymentTimeout":"PT30S",
  "refundTimeout":"PT30S","releaseTimeout":"PT10S"}'::jsonb,
```

Después (una clave nueva, mismo valor que V21):

```sql
'{"reservationTimeout":"PT10S","paymentTimeout":"PT30S",
  "refundTimeout":"PT30S","releaseTimeout":"PT10S",
  "invoiceTimeout":"PT30S"}'::jsonb,
```

### 1.2 Aserción del sobre de progreso (líneas 214 y 219)

Antes:

```java
assertThat(row).containsEntry("event_type", "order.checkout-progressed.v1");
...
assertThat(message.get("version").asInt()).isOne();
```

Después:

```java
assertThat(row).containsEntry("event_type", "order.checkout-progressed.v2");
...
assertThat(message.get("version").asInt()).isEqualTo(2);
```

### 1.3 Consulta de progreso (línea ~301)

Antes:

```sql
where aggregate_id = ? and event_type = 'order.checkout-progressed.v1'
```

Después:

```sql
where aggregate_id = ? and event_type = 'order.checkout-progressed.v2'
```

## 2. `SecurityMatrixCheckoutSupport.java`

### 2.1 Política persistida esperada (línea ~133)

Antes:

```java
assertThat(new JsonContent(saga.get("policy").toString()))
    .isStrictlyEqualTo(
        """
        {"reservationTimeout":"PT10S","paymentTimeout":"PT30S",
         "refundTimeout":"PT30S","releaseTimeout":"PT10S"}
        """);
```

Después:

```java
assertThat(new JsonContent(saga.get("policy").toString()))
    .isStrictlyEqualTo(
        """
        {"reservationTimeout":"PT10S","paymentTimeout":"PT30S",
         "refundTimeout":"PT30S","releaseTimeout":"PT10S",
         "invoiceTimeout":"PT30S"}
        """);
```

## Por qué

- La V21 rellena `invoiceTimeout` en las filas existentes, pero estas dos semillas insertan
  `policy` directamente con SQL y se saltan la migración. Sin la clave, `CheckoutSagaPersistenceMapper`
  no puede reconstruir la SAGA y el endpoint de relanzamiento falla (evidencia remota: 4 errores
  `DateTimeParseException` en `SecurityMatrixIT`).
- El productor de progreso ahora es v2 para todos los pasos (`CheckoutEventsOutboxMapper`); la
  aserción v1 del guardián queda desactualizada. Cambiar v1 por v2 no debilita: la comprobación de
  tipo, versión, clave, sagaVersion, stepIndex, plazo y contenido sigue igual.

## 3. `SecurityMatrixCheckoutSupport.java` — `seedCheckout` (líneas 46-48)

Este es el punto que faltaba en la primera propuesta. El fixture sigue esperando COMPLETED tras el
cobro, pero ahora el cobro deja la SAGA en ISSUING_INVOICE y el paso se activa en otra respuesta.

Antes:

```java
if ("COMPLETED".equals(state)) {
  handleReply.handle(new CheckoutReply.PaymentCaptured(orderId));
}
```

Después:

```java
if ("COMPLETED".equals(state)) {
  handleReply.handle(new CheckoutReply.PaymentCaptured(orderId));
  handleReply.handle(new CheckoutReply.InvoiceIssued(orderId));
}
```

Por qué: el fixture prepara el estado de la SAGA para comprobar autorización, no emite facturas. La
segunda respuesta es la misma que procesaría el coordinador al recibir `InvoiceIssued` y deja la
compra en COMPLETED/PAID sin crear comandos nuevos ni tocar stock. No cambia ningún 401/403/404 ni
ninguna aserción de la matriz. No se añade un relay de Facturación al fixture: eso obligaría a
esperar asíncronamente y a limpiar su outbox, sin aportar nada a esta matriz.

Evidencia remota del hueco: `SecurityMatrixIT` ejecuta 230 casos y falla exactamente 7 (los siete
roles de `should_preserve_checkout_when_cancellation_is_rejected`) con
`expected: "COMPLETED" but was: "ISSUING_INVOICE"` en `seedCheckout:50`.

No se toca ningún 401/403/404 esperado, ni la matriz de roles, ni el snapshot, ni las comparaciones
de efectos.
