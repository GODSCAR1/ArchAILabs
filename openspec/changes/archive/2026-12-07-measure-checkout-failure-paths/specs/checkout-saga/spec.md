# Spec Delta

## ADDED Requirements

### Requirement: Saldos integrados de los caminos de checkout

El checkout SHALL conservar stock y dinero según su resultado con Inventario y Pagos reales. La aceptación SHALL medir cobrado menos devuelto en los movimientos durables de Pagos, cuya pasarela es simulada, no bancaria; SHALL no inferir dinero de comandos o respuestas. La evidencia SHALL distinguir mediciones nuevas y evidencia previa del reinicio.

#### Scenario: Cinco caminos de checkout conservan los saldos medidos

- **GIVEN** cinco compras independientes de una unidad, con precios fijados sin descuento por volumen y participantes reales de Inventario y Pagos
- **WHEN** cada POST `/api/orders` responde HTTP 202 con pedido PENDING, Location del pedido y ETag `"1"` y se completa cada camino, procesando los vencimientos con tiempo controlado sin esperar sus plazos reales
- **THEN** los estados y saldos observados coinciden con esta tabla, expresada en COP:

  | Camino | Stock inicial | Importe fijado | SAGA final | Pedido final | Stock final | CAPTURE | REFUND | Cobrado menos devuelto |
  |---|---:|---:|---|---|---:|---:|---:|---:|
  | Compra completada | 10 | 100.00 | COMPLETED | PAID | 9 | 100.00 | 0.00 | 100.00 |
  | Stock insuficiente | 0 | 100.00 | FAILED | REJECTED | 0 | 0.00 | 0.00 | 0.00 |
  | Pago rechazado | 10 | 20.00 | FAILED | REJECTED | 10 | 0.00 | 0.00 | 0.00 |
  | Timeout de Inventario | 10 | 100.00 | FAILED | REJECTED | 10 | 0.00 | 0.00 | 0.00 |
  | Timeout de Pagos que sí cobró | 10 | 40.00 | FAILED | REJECTED | 10 | 40.00 | 40.00 | 0.00 |

- **AND** el timeout de Inventario ocurre después de reservar realmente, reteniendo la respuesta; el timeout de Pagos ocurre después de observar un CAPTURE de 40.00 sin respuesta de cobro
- **AND** tras drenar el trabajo pendiente y la respuesta retenida, los saldos siguen siendo los medidos; los fallos conservan identidad, líneas e importe del pedido, restituyen el stock inicial y no dejan dinero retenido
- **AND** la evidencia registra valores observados e identidades correlacionables sin credenciales; la sexta fila «Reinicio a mitad» cita la medición previa del 6a, sin presentarla como una ejecución nueva ni volver a medirla

### Requirement: Conservación de stock y dinero en cien compras reproducibles

Cien compras con resultados de los cinco caminos SHALL terminar en COMPLETED o FAILED, nunca COMPENSATION_STUCK, y conservar saldos por producto y moneda. La aceptación SHALL usar movimientos del participante real de Pagos con pasarela simulada, no bancaria; registrar semilla, forma de repetición y duración real de arranque y lote. La semilla SHALL reproducir entradas e incidencias planificadas, no el orden interno de ejecución.

#### Scenario: Fallos compensados restituyen stock y dinero

- **GIVEN** cien compras de una unidad, veinte de cada uno de los cinco caminos, ordenadas pseudoaleatoriamente con semilla fija registrada y stock suficiente salvo en el producto destinado a stock insuficiente
- **WHEN** las cien se crean mediante POST `/api/orders` con HTTP 202, Location y ETag `"1"`, se procesan sus resultados y vencimientos con tiempo controlado, y se drenan comandos y respuestas pendientes antes de medir
- **THEN** por cada producto, stock final = stock inicial − unidades de las compras COMPLETED de ese producto
- **AND** en COP, cobrado − devuelto = suma de los importes fijados de las COMPLETED, calculando el primer miembro con movimientos monetarios reales del participante y el segundo con los importes fijados de las compras
- **AND** cada COMPLETED tiene pedido PAID y neto igual a su importe; cada FAILED tiene pedido REJECTED, neto cero, mismas identidad, líneas e importe y no consume stock neto
- **AND** existen exactamente cien compras medidas, todas terminales, ninguna COMPENSATION_STUCK; no se fabrican respuestas de participantes ni se añaden variantes de cobro tardío al lote
- **AND** se registran semilla efectiva, distribución de resultados, saldos observados y duración real de arranque y cien compras, indicando que la pasarela es simulada, no bancaria

#### Scenario: Una semilla reproduce el plan de cien compras

- **GIVEN** una semilla predeterminada documentada y una forma explícita de proporcionar otra semilla entera
- **WHEN** se genera dos veces el plan con la misma semilla
- **THEN** conserva los cien casos, su orden e incidencias previstas y veinte casos de cada camino, sin depender del reloj o del identificador asignado a cada compra
- **AND** la salida registra la semilla efectiva y cómo repetirla, incluso si la ejecución falla; una semilla inválida produce un diagnóstico antes de crear pedidos, sin modificar pedidos ni stock
