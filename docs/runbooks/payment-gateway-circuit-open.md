# Runbook · PaymentGatewayCircuitOpen

**Qué significa:** el circuit breaker `paymentGateway` de payments-service lleva más de 1 minuto sin cerrarse (en `open` o en `half_open`: con la pasarela caída, alterna entre los dos cada ~20 s). Pagos no llama a la pasarela y responde enseguida `PAYMENT_GATEWAY_UNAVAILABLE`: los checkouts fallan rápido, sin cargo y con el stock liberado (ADR 0023).

**Qué mirar primero en `Shop · overview`:**
1. *Dependencias › Estado de los circuit breakers*: desde cuándo está `open` y si pasa a `half_open` sin volver a cerrarse (la pasarela sigue mal).
2. *Dependencias › Llamadas salientes*: la latencia y los errores justo antes de la apertura dicen si la causa fue lentitud (timeouts) o caída (errores de conexión).
3. *Dependencias › Reintentos*: muchos `failed_with_retry` antes de abrirse confirman que la pasarela no responde.
4. *Negocio › Pedidos pagados por minuto*: el impacto en ventas mientras el circuito sigue abierto.

**Acciones seguras:** comprobar la pasarela desde la red interna (en el lab: `toxiproxy-cli inspect payment_gateway`) y escalar al proveedor. El circuito se cierra solo. **No** forzar el cierre ni reiniciar payments-service para "desatascarlo": volvería a cargar una pasarela caída. **No** cambiar los valores de `resilience4j.*`: es zona protegida.
