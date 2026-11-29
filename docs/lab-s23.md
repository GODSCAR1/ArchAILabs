# Lab S23

## Hallazgos de la extracción

En la raíz, las transacciones del catálogo usaban el gestor JPA y no cubrían MongoDB. En
`catalog-service` son transacciones reales de MongoDB y requieren un replica set, también en
Compose durante el paso 3 del lab.

- Durante el punto 2 coexisten el job antiguo de Catálogo y el nuevo de Inventario, con el mismo
  intervalo y habilitación. El antiguo y su IT se retiran con Catálogo en 3.2.
- El relay publica fuera de la transacción: las publicaciones concurrentes pueden duplicarse y
  envían el stock actual; `processed_at` se marca condicionalmente (ADR 0017 §4).
