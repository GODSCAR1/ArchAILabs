# PERSONA — empaquetado previo en Verify

Propuesta protegida, no implementada. **Única ruta: `verify-quality.sh`.** No requiere cambios en `.github`, POM, dependencias, contenedores, configuración de tests, flags del compilador, umbrales o reglas.

## Orden del build

Insertar la preparación después de las comprobaciones estáticas de Verify y antes de su rama que lanza `./mvnw ... verify` de raíz con todos los IT. Ejecutarla solamente con `--full`, incluida su invocación remota; nunca en el PC antes de delegar al homelab.

Antes del Maven de raíz de `--full`, ejecutar desde la raíz:

```bash
(cd payments-service && bash ./mvnw -B clean package -DskipTests)
```

Un error aborta Verify antes de los IT de raíz. El `clean` queda limitado al target de Pagos y no usa borrados manuales. No saltar herramientas estáticas ni introducir un «construir solo si falta». Es preparación de un artefacto, no ejecución de tests: mantener intacto el pipeline completo posterior de Pagos con sus IT, matrices y cobertura.

CI ya invoca `bash ./verify-quality.sh --full` y hereda exactamente ese orden, sin otro build en el workflow. `--fast` conserva su funcionamiento y no prepara ni exige el JAR para `SchemaIT`.

## Focalizados y guarda de test

Empaquetado e IT en el **mismo payload** de remote-run, bajo su mismo candado:

```bash
bash scripts/remote-run.sh '(cd payments-service && bash ./mvnw -B clean package -DskipTests) && bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutPaymentsParticipantIT,CheckoutFailurePathsIT -Dcheckout.failure.seed=2209 -Dspotbugs.skip -Dpmd.skip'
```

El soporte de test, no Verify, comprueba existencia/lectura del JAR exacto y de su `.jar.original`, que ambos resuelven dentro de `payments-service/target` y que el mtime del `.jar.original` sea igual o posterior al máximo de los archivos regulares de `payments-service/src/main/` y de `payments-service/pom.xml`. Falla antes del proceso si falta cualquiera, es antiguo o no se pueden leer los inputs:

> payments-service JAR ausente/obsoleto; empaqueta el estado actual antes de los IT.

Motivo del `.original`: el repackage de Spring Boot fija el mtime del JAR ejecutable en `1980-02-01` (build reproducible), así que el instante real del empaquetado solo queda en el `.original`. El JAR que se lanza es el ejecutable.

El mensaje incluye ruta y comando de preparación, nunca credenciales. Sin skip ni fallback. No manifiesto, hashes, Python ni `PaymentsArtifact`: la guarda pequeña se prueba en `CheckoutPaymentsParticipantTest` con archivos temporales. No promete detectar cambios con timestamps conservados o borrados; el empaquetado limpio por ejecución es la garantía principal.

## Aceptación humana

- Un `--full` sobre copia limpia prepara Pagos antes del primer IT de raíz que lo usa y ejecuta después su pipeline normal.
- Otra ejecución vuelve a empaquetarlo aunque el JAR exista. Un fallo de empaquetado no permite continuar con un JAR anterior.
- El job quality de CI ejecuta los nuevos IT por Failsafe, sin cambios al workflow ni otro contexto.
- `--fast` permanece intacto; la preparación no imprime secretos ni modifica otros gates.
