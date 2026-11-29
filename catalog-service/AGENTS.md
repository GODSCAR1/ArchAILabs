# catalog-service

No modifiques código fuera de este directorio.

Catálogo es dueño de sus productos en MongoDB y usa Redis para la caché de fichas. No accede a
persistencia de otros servicios ni usa JPA, Flyway o PostgreSQL.

La API pública conserva la búsqueda y ficha de productos y la creación y edición autorizadas por
`product:write`. Los contratos internos de precios y proyección de stock se implementan en el
punto 2 del cambio `extract-catalog-service`; aún no están disponibles.

Ejecuta el pipeline desde `catalog-service/`:

```bash
bash ./mvnw -B verify
```

El ciclo `verify` ejecuta Spotless y Checkstyle (fase `validate`), la compilación con Error Prone y
NullAway, Surefire, Failsafe, SpotBugs, PMD y el informe de JaCoCo. El umbral de cobertura solo es
vinculante con `-Dacdc.coverage.gate=true`, que lanza la persona (o `verify-quality.sh --full`); tú
mide con el aviso de `Rule violated` y no cambies el umbral.
