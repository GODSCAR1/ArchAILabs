# Artefactos del pipeline `acdc`

Inventario de lo que produce y consume el workflow `.github/workflows/acdc.yml` (lab S47): artefactos de
Actions, caches, salidas entre jobs, subidas a Code Scanning y los ficheros del repositorio que gobiernan el
reparto. Sirve para saber qué se puede descargar después de una ejecución y quién depende de cada cosa.

## Flujo

```text
changes ──(legs, ordering, shards)──▶ verify ×N ──┬─ reports-<pata> ──────────▶ persona / agente (gh run download)
                                                  ├─ jar-<servicio> ──────────▶ image (paso 5)
                                                  ├─ coverage-<trozo> ────────▶ coverage ──▶ reports-ordering-service-coverage
                                                  └─ SARIF ───────────────────▶ Code Scanning (pestaña Security)
```

## Artefactos de Actions

Se descargan con `gh run download <run> -n <nombre> -D <carpeta>` o desde la página del run (*Artifacts*).

| Artefacto | Lo sube | Cuándo | Contenido | Tamaño (PR #55) | Retención | Lo usa |
|---|---|---|---|---|---|---|
| `reports-<pata>` | cada pata de `verify` | siempre (`if: always()`) | `target/site/jacoco/`, `target/pit-reports/`, `target/surefire-reports/`, `target/failsafe-reports/` del servicio y `.acdc/` (`open-findings.md`, `pit-survivors.md`) | ordering sin trozos: 105 MB (failsafe 64, PIT 18, surefire 13, JaCoCo 11); catalog 2 MB; payments 1,2 MB; gateway 0,4 MB | 14 días | la persona o el agente que diagnostica un fallo (paso 12) |
| `jar-<servicio>` | la pata que construye el jar: `ordering-service-tests-1`, `catalog-service` (main), `payments-service`, `gateway` | solo si la pata pasa | `target/*-SNAPSHOT.jar` | ordering 102 MB, payments 87 MB, catalog 75 MB, gateway 47 MB | 7 días | job `image` (paso 5): la imagen se construye con el jar verificado |
| `coverage-ordering-service-tests-K` | cada trozo de ordering | solo si el trozo pasa | `jacoco.exec` del trozo y `classes/` (las clases que midió) | ~ 5 MB | 3 días | job `coverage` |
| `reports-ordering-service-coverage` | job `coverage` | siempre | `target/site/jacoco/` de la cobertura juntada (HTML, XML, CSV) | 11 MB | 14 días | la persona: cobertura de identity sobre todos los IT |

### Qué hay dentro de `failsafe-reports` y `surefire-reports`

| Fichero | Para qué | Peso |
|---|---|---|
| `TEST-<clase>.xml` | resultado de cada test y, en `<testsuite time="…">`, la duración de la clase | pequeño (172 ficheros en ordering) |
| `<clase>-output.txt` | salida completa de la clase (logs de Spring y de los contenedores, `-Dmaven.test.redirectTestOutputToFile=true`) | casi todo el peso (343 ficheros, ~60 MB en ordering) |

Los tiempos con los que se reparten los IT (`scripts/it-timings.txt`) salen de los `TEST-*.xml` de failsafe de las
patas de ordering.

## Salidas entre jobs

| Salida | Job | Valor | Lo usa |
|---|---|---|---|
| `legs` | `changes` (`.github/scripts/ci-legs.sh`) | JSON de `matrix.include`: `service`, `part`, `leg`, `jar`, `coverage` | `verify` |
| `ordering` | `changes` | `true` si el cambio toca ordering-service | `coverage` (si es `false`, se salta) |
| `shards` | `changes` | número de trozos de los IT de ordering (`ORDERING_SHARDS`) | `coverage` (`--part coverage:N`) |

## Caches

| Cache | Clave | Contenido | Lo usa |
|---|---|---|---|
| dependencias de Maven (`setup-java`, `cache: maven`) | hash del `pom.xml` del servicio | `~/.m2/repository` | todas las patas y `coverage` |
| distribución de Maven | `maven-wrapper-<hash de los maven-wrapper.properties>` | `~/.m2/wrapper` (Maven 3.10.0 que descarga `./mvnw`) | todas las patas y `coverage` |

Una cache solo se guarda si el job termina en verde.

## Code Scanning

Las patas que ejecutan la capa 2 suben `target/semgrep.sarif` y `target/gitleaks.sarif` con categoría
`semgrep-<servicio>` y `gitleaks-<servicio>`. Se ven en *Security → Code scanning*. Como la capa 2 analiza todo el
repositorio, un mismo hallazgo aparece una vez por categoría. Un PR que estrena una categoría muestra el check
*Code scanning results* como *neutral* ("configuration not found") hasta que main la tiene.

## Resumen del job

No es un artefacto, pero es lo primero que hay que mirar: `verify-quality.sh` escribe en `$GITHUB_STEP_SUMMARY` si
la pata pasó o qué sección falló (con `open-findings.md` o `pit-survivors.md` si es la capa 2 o la 3) y el tiempo
de cada sección.

## Ficheros del repositorio que gobiernan el pipeline

Todos en la zona protegida.

| Fichero | Qué decide |
|---|---|
| `verify-quality.sh` | todas las comprobaciones; `--service` y `--part` solo deciden qué corre en cada pata |
| `.github/scripts/install-tools.sh` | versiones de Semgrep, Gitleaks y OpenSpec; descarga de Maven con reintentos |
| `.github/scripts/ci-legs.sh` | de los servicios que toca el cambio a las patas de la matrix |
| `scripts/it-shards.py` | qué IT ejecuta cada trozo de ordering (determinista) |
| `scripts/it-timings.txt` | tiempo de cada clase de IT en CI; una clase sin medir cuenta 15 s |

## Hallazgos

- **`.acdc/` no se subía** (corregido): desde la v4.4, `upload-artifact` excluye por defecto los ficheros y carpetas
  que empiezan por punto, sin aviso. `reports-*` lleva ahora `include-hidden-files: true`.
