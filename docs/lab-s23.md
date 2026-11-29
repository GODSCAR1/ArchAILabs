# Lab S23

## Hallazgos de la extracción

En la raíz, las transacciones del catálogo usaban el gestor JPA y no cubrían MongoDB. En
`catalog-service` son transacciones reales de MongoDB y requieren un replica set, también en
Compose durante el paso 3 del lab.

- Catálogo aportaba dos efectos globales sin imports que los delataran: la configuración de Redis
  usada por Identidad y el advice que traducía cuerpos inválidos o ausentes de todos los
  controladores. Cada módulo afectado gestiona ahora sus propios errores HTTP.
- Durante el punto 2 coexisten el job antiguo de Catálogo y el nuevo de Inventario, con el mismo
  intervalo y habilitación. El antiguo y su IT se retiran con Catálogo en 3.2.
- El relay publica fuera de la transacción: las publicaciones concurrentes pueden duplicarse y
  envían el stock actual; `processed_at` se marca condicionalmente (ADR 0017 §4).
- El PUT de stock solo invalida fichas cuyo valor cambia. Desaparece la invalidación forzada
  tras confirmar: una invalidación perdida se corrige por TTL, hasta 11 minutos en L2.
- `PasswordResetControllerTest` falló una vez al arrancar Spring con
  `CONSOLE_LOG_STRUCTURED_FORMAT_IS_UNDEFINED`; dos ejecuciones aisladas posteriores pasaron.
  Fallo intermitente observado en la suite; causa aún no confirmada.
- En pagos, el enunciado pide «declined con el motivo», pero el puerto conserva `PaymentResult` como
  enum: el adaptador devuelve `DECLINED` y registra solo el estado HTTP y el `type` controlado del
  problema, si existe; nunca registra el `detail`, el cuerpo ni las cabeceras.
