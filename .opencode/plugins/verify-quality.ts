// .opencode/plugins/verify-quality.ts — guía dura (zona protegida, ≈ PreToolUse), contexto de sesión
// (≈ SessionStart) y Verify al terminar el turno (≈ Stop).
// Lab S16: migrado a la API V2 de OpenCode (ver .opencode/lib/acdc.ts). Dos diferencias con V1:
//  - El contexto de sesión ya no es un mensaje: va en las instrucciones de sistema de cada petición
//    (ctx.session.hook("context")), así que el agente lo tiene siempre, no solo al empezar.
//  - V2 no deja escribir mensajes en la sesión: si Verify falla al terminar el turno, el informe se
//    añade a las instrucciones de las siguientes peticiones hasta que Verify pase. El agente lo verá en
//    su siguiente turno (ya no arranca solo a corregir, como en V1).
import path from "node:path"
import fs from "node:fs"
import os from "node:os"
import { alivePlugins, editedPaths, heartbeat, isShell, missingPlugins, run, runSync, subscribe } from "../lib/acdc.ts"

const MAX_ATTEMPTS = 3
// Herramientas que se permiten con el harness incompleto (no modifican nada).
const READ_ONLY_TOOLS = new Set(["read", "glob", "grep", "list", "webfetch", "websearch", "skill", "todoread"])
// Rutas RELATIVAS a la raíz del repo: config/ de la raíz, no infrastructure/config/
const PROTECTED = /^(config|\.mvn|\.claude|\.opencode|\.github|scripts)\/|^\.coderabbit\.yaml$|^opencode\.jsonc?$|^([^/]+\/)?Dockerfile$|^pom\.xml$|^verify-quality\.sh$|^lefthook\.yml$|^openspec\/config\.yaml$|^src\/main\/resources\/application[^/]*$|^\.env(\..*)?$|^semgrep-rules\/|^\.semgrepignore$|^\.gitleaks(\.toml|ignore)$|^gitleaks-baseline\.json$|^\.acdc\/open-findings\.md$|^src\/main\/java\/com\/codeja\/master_acdc\/catalog\/infrastructure\/adapters\/out\/mongo\/CatalogSchemaValidator\.java$|^src\/main\/java\/com\/codeja\/master_acdc\/catalog\/infrastructure\/adapters\/out\/cache\/(CacheTtlPolicy|ProductDetailCache)\.java$|^src\/main\/java\/com\/codeja\/master_acdc\/identity\/infrastructure\/config\/HttpSecurityConfiguration\.java$|^src\/main\/java\/com\/codeja\/master_acdc\/identity\/infrastructure\/adapters\/out\/security\/(JwtTokenAdapter|JwtDecoderFactory|SessionVersionValidator)\.java$|^src\/main\/java\/com\/codeja\/master_acdc\/identity\/domain\/model\/Role\.java$|^src\/test\/java\/com\/codeja\/master_acdc\/arch(itecture)?\/|^src\/test\/resources\/(archunit\.properties$|archunit_store\/)|^docs\/adr\/|^docs\/domain\/context-map\.md$|^openspec\/specs\/checkout-saga\/spec\.md$|^[^/]+\/pom\.xml$|^[^/]+\/\.mvn\/|^[^/]+\/src\/main\/resources\/application[^/]*$|^[^/]+\/src\/test\/java\/com\/codeja\/master_acdc\/(arch(itecture)?\/|IntegrationTest(Beans)?\.java$|TestcontainersConfiguration\.java$|[^/]*SecurityMatrixIT\.java$)|^[^/]+\/src\/test\/resources\/(archunit\.properties$|archunit_store\/)|^[^/]+\/src\/main\/java\/com\/codeja\/master_acdc\/catalog\/infrastructure\/adapters\/out\/(mongo\/CatalogSchemaValidator|cache\/(CacheTtlPolicy|ProductDetailCache))\.java$|^\.acdc\/protected-window\.txt$|^\.spectral\.yaml$|^gateway\/src\/main\/java\/com\/codeja\/master_acdc\/gateway\/(GatewayRoutes|GatewaySecurity|GatewayIdentityHeadersFilter)\.java$|^api\/events\/|^[^/]+\/api\/oasdiff-accepted\.txt$|^src\/main\/java\/com\/codeja\/master_acdc\/ordering\/infrastructure\/(config\/OrderProjectionsConsumerConfiguration|adapters\/out\/messaging\/OrderEventsDeadLetters)\.java$|^[^/]+\/src\/main\/java\/com\/codeja\/master_acdc\/catalog\/infrastructure\/config\/OrderEventsConsumerConfiguration\.java$/

// Tests guardianes (lab S09, paso 8): misma lista que protect-verify.sh y verify-quality.sh
const GUARDS_FILE = "scripts/protected-tests.txt"
const WRITES = /(>|sed\s+-i|perl\s+-\w*i|(^|[^\w-])(rm|mv|cp|tee|truncate|unlink)\s|git\s+(rm|mv|checkout|restore)|set-content|add-content|out-file|copy-item|move-item|remove-item|rename-item|new-item|clear-content)/i

function loadGuards(directory: string): string[] {
  // Falla cerrado: sin lista no se puede verificar
  const raw = fs.readFileSync(path.join(directory, GUARDS_FILE), "utf8")
  return raw.split(/\r?\n/).map(l => l.trim()).filter(l => l && !l.startsWith("#"))
}

function guardMessage(rel: string): string {
  return `AC/DC: ${rel} es un test guardián (${GUARDS_FILE}): protege el buscador o la concurrencia. ` +
    `No se borra, no se mueve, no se renombra ni se debilita. Si crees que sobra o es lento, explica por qué a la persona y detente.`
}

// Homelab (2026-12-05): con ACDC_REMOTE_VERIFY definido, los tests (Maven test/verify/install/package,
// Failsafe, PIT) no corren en el PC de la persona: van al homelab con scripts/remote-run.sh, igual que el
// Verify. Solo se mira lo que se ejecuta en local, es decir, lo que va antes de remote-run.sh.
const LOCAL_TESTS = /(^|[\s;&|(])(\.\/|\S*[\\/])?mvnw?(\.cmd)?\s[^;&|]*?(?<![\w-])(test|verify|integration-test|install|package|failsafe:\S*|org\.pitest\S*|pitest\S*)(?![\w-])/i
// El host sale de la variable o de ~/.acdc-remote-verify: la shell bash del agente no siempre hereda las
// variables de Windows, y el plugin tiene que bloquear igual.
function remoteHost(): string {
  if (process.env.ACDC_REMOTE_VERIFY) return process.env.ACDC_REMOTE_VERIFY
  const file = path.join(os.homedir(), ".acdc-remote-verify")
  return fs.existsSync(file) ? fs.readFileSync(file, "utf8").trim() : ""
}

function checkRemoteTests(cmd: string): void {
  if (!remoteHost()) return
  const local = cmd.split(/scripts[\\/]remote-run\.sh/)[0]
  if (LOCAL_TESTS.test(local)) throw new Error(
    "AC/DC: en este equipo los tests se ejecutan en el homelab (ACDC_REMOTE_VERIFY), no en el PC de la persona. " +
    "Lanza el mismo comando con: bash scripts/remote-run.sh '<comando>' " +
    "(por ejemplo: bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=MiIT'). " +
    "Los informes quedan allí: léelos con bash scripts/remote-run.sh 'tail -100 target/failsafe-reports/<clase>-output.txt'. " +
    "Si el homelab no responde, explícalo a la persona y detente; no ejecutes los tests en local.")
}

function checkShell(cmd: string, guards: string[]): void {
  checkRemoteTests(cmd)
  // Lab S14: el umbral de cobertura no se sortea pasando la propiedad (-D, MAVEN_OPTS) a Maven.
  if (/acdc\.coverage/.test(cmd)) throw new Error("AC/DC: el umbral de cobertura de ramas (acdc.coverage.* en pom.xml) no se cambia ni se desactiva desde la línea de comandos. Cubre las ramas de regla con tests o explica a la persona por qué una rama no merece test y detente.")
  // Lab S15: ni el umbral de PIT ni sus mutadores por la línea de comandos; nadie antepone otro PATH a verify-quality.sh.
  if (/mutationThreshold|-Dmutators/.test(cmd)) throw new Error("AC/DC: el umbral de mutation testing (pit.mutationThreshold en pom.xml) y los mutadores no se cambian desde la línea de comandos. Mide con la execution pit-pricing; si un superviviente no es una regla, clasifícalo en docs/lab-s15.md y detente.")
  if (/allowStoreCreation|freeze\.refreeze|freeze\.store/i.test(cmd)) throw new Error("AC/DC: la línea base de ArchUnit (archunit_store/) no se crea, se recongela ni se redirige desde la línea de comandos: solo puede bajar al corregir violaciones. Corrige el diseño como indica el because y, si crees que la regla está mal, explícalo a la persona y detente.")
  if (/(^|[^\w])PATH=.*verify-quality\.sh/.test(cmd)) throw new Error("AC/DC: verify-quality.sh se ejecuta con el PATH de la persona. Si una herramienta (semgrep, gitleaks) no arranca, explícalo a la persona y detente; no la sustituyas.")
  // Lab S23: duplicar descriptores (2>&1) o tirar la salida (>/dev/null) no escribe ningún fichero.
  const writeCmd = cmd.replace(/\d*>&\d+/g, "").replace(/\d*>\s*\/dev\/null/g, "")
    // Lab S24: redirigir la salida a /tmp/ o target/ tampoco escribe en el repo (falso positivo con
    // "./verify-quality.sh --fast > /tmp/verify.log"). Sin "..": no vale para salir de esas carpetas.
    .replace(/\d*>>?\s*(\/tmp\/|target\/)(?![^\s;&|]*\.\.)[^\s;&|]*/g, "")
  if (WRITES.test(writeCmd)) {
    const hit = guards.find(g => cmd.includes(path.basename(g)))
    if (hit) throw new Error(guardMessage(hit))
    if (cmd.includes("CatalogSchemaValidator")) throw new Error("AC/DC: CatalogSchemaValidator está en la zona protegida (validador $jsonSchema del catálogo, ADR 0009). No se edita, no se desactiva ni se sortea: explica el problema a la persona y detente.")
    if (/HttpSecurityConfiguration|JwtTokenAdapter|JwtDecoderFactory|SessionVersionValidator|identity[\\/]domain[\\/]model[\\/]Role/.test(cmd)) throw new Error("AC/DC: la configuración de seguridad, el servicio de tokens y Role son zona protegida (ADR 0011). No se editan ni se sortean desde la shell: explica el cambio a la persona y detente.")
    if (/semgrep-rules|\.semgrepignore|\.gitleaks(\.toml|ignore)|gitleaks-baseline|open-findings\.md/.test(cmd)) throw new Error("AC/DC: la configuración de la capa 2 (semgrep-rules/, .semgrepignore, .gitleaks.toml, baseline, open-findings.md) es zona protegida. No se edita ni se sortea desde la shell: explica el cambio a la persona y detente.")
    if (/GatewayRoutes|GatewaySecurity|GatewayIdentityHeadersFilter/.test(cmd)) throw new Error("AC/DC: las rutas, la seguridad y el filtro de identidad del gateway son zona protegida (lab S23 paso 9, ADR 0017 §8). No se editan ni se sortean desde la shell: explica el cambio a la persona y detente.")
    if (/\.spectral\.yaml/.test(cmd)) throw new Error("AC/DC: .spectral.yaml (reglas de diseño de los contratos, lab S23 paso 7) es zona protegida. No se edita ni se sortea desde la shell: arregla el controlador o el DTO según el mensaje de Spectral, o explica a la persona por qué la regla no aplica y detente.")
    if (/spotbugs-exclude|pmd[\\/]+ruleset|checkstyle\S*\.xml|jvm\.config/.test(cmd)) throw new Error("AC/DC: la configuración de la capa 1 (config/spotbugs-exclude.xml, config/pmd/ruleset.xml, config/checkstyle*.xml, .mvn/jvm.config) es zona protegida. No se edita ni se sortea desde la shell: corrige el código o explica a la persona por qué la regla no aplica y detente.")
    // Lab S14 (prueba 4): el build y el loop (umbral de JaCoCo, gate de verify-quality.sh) tampoco se editan desde la shell.
    // Lab S15 (prueba 2): el gate de la capa 3 y la lista de supervivientes aceptados viven en scripts/.
    if (/(^|[^\w.-])scripts[\\/]/.test(cmd)) throw new Error("AC/DC: scripts/ es zona protegida (gates de Verify: mutation-gate.sh, pit-accepted-survivors.txt, tests guardianes, supresiones). No se edita ni se sortea desde la shell: explica el cambio a la persona y detente.")
    if (/(^|[^\w.-])(pom\.xml|verify-quality\.sh|lefthook\.yml)|\.mvn[\\/]/.test(cmd)) throw new Error("AC/DC: pom.xml, verify-quality.sh, lefthook.yml y .mvn/ son zona protegida (incluido el umbral de JaCoCo). No se editan ni se sortean desde la shell: explica el cambio a la persona y detente.")
    if (/CacheTtlPolicy|ProductDetailCache\.java/.test(cmd)) throw new Error("AC/DC: los TTL y la cache compuesta están en la zona protegida (ADR 0010, docs/caching.md). No se editan ni se sortean: explica el cambio a la persona y detente.")
    // Lab S16: las migraciones no se escriben desde la shell (las nuevas, con la herramienta de edición).
    if (/archunit|master_acdc[\\/]+arch(itecture)?[\\/]/i.test(cmd)) throw new Error("AC/DC: las reglas de ArchUnit (src/test/java/com/codeja/master_acdc/arch/ y architecture/), archunit.properties y archunit_store/ son zona protegida (lab S18, ADR 0012). No se relajan, no se congelan de nuevo ni se regenera la línea base: corrige el diseño como indica el because de la regla y, si crees que la regla está mal, explícalo a la persona y detente.")
    // Lab S24 paso 11: contratos de eventos, aceptaciones de oasdiff y manejadores de errores de los consumidores.
    if (/api[\\/]+events[\\/]|oasdiff-accepted|OrderProjectionsConsumerConfiguration|OrderEventsDeadLetters|OrderEventsConsumerConfiguration/.test(cmd)) throw new Error("AC/DC: los contratos de eventos (api/events/), las aceptaciones de oasdiff y los manejadores de errores de los consumidores de Kafka son zona protegida (lab S24 paso 11). No se editan ni se sortean desde la shell: propón el esquema o el cambio a la persona y detente.")
    if (/protected-window/.test(cmd)) throw new Error("AC/DC: .acdc/protected-window.txt la edita solo una persona: abre y cierra la ventana acotada de la zona protegida.")
    if (/docs[\\/]+(adr[\\/]|domain[\\/]+context-map)/.test(cmd)) throw new Error("AC/DC: docs/adr/ y docs/domain/context-map.md son zona protegida (lab S19): registran decisiones de arquitectura y de negocio. No se editan desde la shell. Si crees que una decisión debe cambiar, explícalo a la persona y detente.")
    if (/db[\\/]+migration/.test(cmd)) throw new Error("AC/DC: las migraciones de Flyway no se escriben, mueven ni borran desde la shell. Crea las nuevas con la herramienta de edición; las existentes no se tocan (expandir-contraer).")
  }
}

function loadWindow(directory: string): string[] {
  const file = path.join(directory, ".acdc", "protected-window.txt")
  if (!fs.existsSync(file)) return []
  return fs.readFileSync(file, "utf8").split(/\r?\n/).map(l => l.trim()).filter(l => l && !l.startsWith("#"))
}

function checkEdit(directory: string, raw: string, guards: string[]): void {
  const rel = path.relative(directory, path.resolve(directory, raw)).replace(/\\/g, "/")
  // Lab S23: ventana acotada. Una persona lista en .acdc/protected-window.txt las rutas exactas que el
  // agente puede editar durante una tarea; fuera de ella el fichero queda vacío.
  if (loadWindow(directory).includes(rel)) return
  if (guards.includes(rel)) throw new Error(guardMessage(rel))
  // Lab S16: una migración que ya existe no se edita (Flyway guarda su checksum); el cambio va en una nueva.
  if (rel.startsWith("src/main/resources/db/migration/") && fs.existsSync(path.join(directory, rel))) {
    throw new Error(`AC/DC: ${rel} es una migración existente: no se edita. Expresa el cambio en una migración nueva (expandir-contraer: añadir, migrar datos y, en otra versión, retirar).`)
  }
  if (PROTECTED.test(rel)) {
    throw new Error(`AC/DC: ${rel} está en la zona protegida: solo la edita una persona. No la modifiques por ninguna otra vía (shell, scripts, renombrados). Explica el cambio que propones y detente.`)
  }
}

export default {
  id: "acdc.verify-quality",
  async setup(ctx: any) {
    await heartbeat(ctx, "acdc.verify-quality")
    const directory: string = ctx.location.directory
    const env = { ...process.env, CLAUDE_PROJECT_DIR: directory }
    const attempts = new Map<string, number>()
    const running = new Set<string>()
    const guide = new Map<string, string>()    // contexto de sesión, calculado una vez por sesión
    const pending = new Map<string, string>()  // informe del último Verify fallido de cada sesión
    const checked = new Set<string>()           // sesiones cuyo canario ya se registró en el log
    // Lab S24: estado y log en vivo del Verify (ver verify()). Antes del return: lo que va después solo
    // son declaraciones de funciones, que se elevan; las constantes no.
    const statusDir = path.join(directory, "target", "acdc")
    const statusFile = path.join(statusDir, "verify-status.json")
    const logFile = path.join(statusDir, "verify.log")
    let verifyQueue: Promise<void> = Promise.resolve()  // ver verify()
    // Lab S24: sesiones cuyo turno en curso lo inició el informe de Verify (wake). Los intentos solo cuentan
    // reanudaciones automáticas seguidas: un turno que abre la persona vuelve a empezar en 1/3.
    const wokenByVerify = new Set<string>()

    // Guía dura: zona protegida (≈ PreToolUse)
    await ctx.tool.hook("execute.before", (event: any) => {
      checkHarness(event)
      const guards = loadGuards(directory)
      if (isShell(event.tool)) {
        // Lab S23: un guardián de la ventana acotada se puede borrar o mover desde la shell
        const window = loadWindow(directory)
        checkShell(String(event.input?.command ?? ""), guards.filter(g => !window.includes(g)))
        return
      }
      for (const raw of editedPaths(event.tool, event.input)) checkEdit(directory, raw, guards)
    })

    // Guía dinámica (≈ SessionStart) y feedback de Verify en cada petición al modelo.
    // Síncrono a propósito: el contexto tiene que estar en la PRIMERA petición de la sesión.
    await ctx.session.hook("context", (event: any) => {
      const id: string = event.sessionID
      if (!guide.has(id)) guide.set(id, guideContext())
      const text = guide.get(id)
      if (text) event.system.push({ type: "text", text: `[AC/DC contexto de sesión]\n${text}` })
      const report = pending.get(id)
      if (report) event.system.push({ type: "text", text: report })
    })

    // Verify + Solve al terminar el turno (≈ Stop)
    return subscribe(ctx, (event: any) => {
      if (event?.type === "session.execution.succeeded" && event.data?.sessionID) {
        return sessionDirectory(event).then(dir => {
          if (dir === undefined || sameDirectory(dir, directory)) return verify(event.data.sessionID)
        })
      }
    })

    // Canario: en la primera herramienta de la sesión todos los plugins ya han pasado por el hook
    // "context" (la petición al modelo va antes). Si falta alguno, solo se permiten herramientas de
    // lectura: el agente recibe el motivo y no puede modificar nada con el harness incompleto.
    function checkHarness(event: any): void {
      const id: string = event.sessionID
      const missing = missingPlugins(id)
      if (!checked.has(id)) {
        checked.add(id)
        logHarness(id, missing)
      }
      if (missing.length > 0 && !READ_ONLY_TOOLS.has(event.tool)) {
        throw new Error(
          `[AC/DC harness INCOMPLETO] No cargaron estos plugins: ${missing.join(", ")}. Sus protecciones ` +
            "están apagadas y no puedes modificar nada. Díselo a la persona y detente hasta que lo resuelva.",
        )
      }
    }

    // Evidencia del canario (target/ no se versiona).
    function logHarness(id: string, missing: string[]): void {
      try {
        const line = `${new Date().toISOString()} ${id} vivos=[${alivePlugins(id).join(",")}] faltan=[${missing.join(",")}]\n`
        fs.mkdirSync(path.join(directory, "target", "acdc"), { recursive: true })
        fs.appendFileSync(path.join(directory, "target", "acdc", "harness.log"), line)
      } catch (err) {
        console.error("AC/DC: no pude escribir target/acdc/harness.log", err)
      }
    }

    function guideContext(): string {
      const r = runSync("bash", [".claude/hooks/guide-context.sh"], { cwd: directory, env })
      try {
        return JSON.parse(r.stdout).hookSpecificOutput.additionalContext
      } catch {
        console.error("AC/DC SessionStart falló:", r.stderr)
        return ""
      }
    }

    // Lab S23 (ADR 0017): un servicio es una carpeta de primer nivel con pom.xml y mvnw (como en verify-quality.sh)
    function services(): string[] {
      return fs.readdirSync(directory, { withFileTypes: true })
        .filter(d => d.isDirectory() && fs.existsSync(path.join(directory, d.name, "pom.xml")) && fs.existsSync(path.join(directory, d.name, "mvnw")))
        .map(d => d.name)
    }

    // Lab S24: estado visible del Verify, que corre en segundo plano y antes no dejaba rastro si pasaba.
    // target/acdc/verify-status.json: state running | passed | failed | error, paso actual (líneas "▶ ")
    // y horas. target/acdc/verify.log: salida completa en vivo (Get-Content -Wait). Solo observa: no
    // cambia qué se ejecuta ni cómo se decide el resultado.
    // Lab S24: OpenCode 2.3 admite un mensaje sintético que reanuda la sesión (ctx.session.synthetic, con
    // resume): si Verify falla, el agente recibe el informe y corrige sin esperar a que la persona escriba,
    // como en V1. La sonda del lab S16 no lo encontró; si esta versión no lo tiene, el informe sigue yendo en
    // el contexto de la siguiente petición (comportamiento anterior).
    // Lab S24: los worktrees de un mismo repo son el mismo proyecto de OpenCode, y la suscripción entrega
    // los eventos de todas sus carpetas. Sin este filtro, el plugin de cada worktree ejecutaba Verify en SU
    // carpeta al terminar el turno de una sesión de OTRA, y le enviaba a esa sesión un informe ajeno.
    // El evento puede no traer la ubicación: entonces se pregunta a la sesión (SessionInfo.location). Si
    // tampoco se sabe, se mantiene el comportamiento anterior (verificar).
    async function sessionDirectory(event: any): Promise<string | undefined> {
      const fromEvent = event?.location?.directory
      if (typeof fromEvent === "string" && fromEvent !== "") return fromEvent
      try {
        const info = await (ctx.session as any).get({ sessionID: event.data.sessionID })
        const dir = info?.location?.directory
        return typeof dir === "string" && dir !== "" ? dir : undefined
      } catch {
        return undefined
      }
    }

    function sameDirectory(a: string, b: string): boolean {
      const norm = (p: string) => p.replace(/\\/g, "/").replace(/\/+$/, "").toLowerCase()
      return norm(a) === norm(b)
    }

    async function wake(id: string, text: string): Promise<void> {
      const synthetic = (ctx.session as any)?.synthetic
      if (typeof synthetic !== "function" || text === "") return
      try {
        await synthetic.call(ctx.session, {
          sessionID: id, text, description: "AC/DC Verify", delivery: "queue", resume: true,
        })
        pending.delete(id)  // ya va en la conversación: no se repite en el contexto
        wokenByVerify.add(id)
      } catch (err) {
        console.error("AC/DC: no pude reanudar la sesión con el informe de Verify", err)
      }
    }

    function writeStatus(status: Record<string, unknown>): void {
      try {
        fs.mkdirSync(statusDir, { recursive: true })
        fs.writeFileSync(statusFile, JSON.stringify(status, null, 2) + "\n")
      } catch (err) {
        console.error("AC/DC: no pude escribir el estado del Verify", err)
      }
    }

    // Lab S24: un solo Verify a la vez por carpeta. Antes, dos sesiones de la misma carpeta que terminaban
    // turno a la vez lanzaban dos verify-quality.sh sobre el mismo target/: uno borraba los informes y el
    // jacoco.exec del otro y el fallo resultante (cobertura parcial, informes bloqueados) no era del código.
    // Las peticiones se encolan; dos procesos de OpenCode en la misma carpeta siguen sin coordinarse.
    function verify(id: string): Promise<void> {
      if (running.has(id)) return verifyQueue
      running.add(id)
      verifyQueue = verifyQueue
        .then(() => runVerify(id))
        .catch(err => console.error("AC/DC: Verify", err))
        .finally(() => running.delete(id))
      return verifyQueue
    }

    async function runVerify(id: string): Promise<void> {
      const startedAt = new Date().toISOString()
      let step = "spotless:apply"
      let finished = false
      let partial = ""
      const onOutput = (chunk: string): void => {
        try { fs.appendFileSync(logFile, chunk) } catch { /* el log es solo informativo */ }
        const lines = (partial + chunk).split(/\r?\n/)
        partial = lines.pop() ?? ""
        for (const line of lines) {
          if (line.startsWith("▶ ")) {
            step = line.slice(2).trim()
            writeStatus({ state: "running", step, startedAt, sessionID: id })
          }
        }
      }
      try {
        const changes = await run("git", ["status", "--porcelain", "--", "src", "openspec", ...services()], { cwd: directory })
        if (changes.stdout.trim() === "") { finished = true; return }

        fs.mkdirSync(statusDir, { recursive: true })
        fs.writeFileSync(logFile, `[AC/DC] Verify iniciado ${startedAt} (sesión ${id}, carpeta ${directory}, plugin lab S24 v4)\n`)
        writeStatus({ state: "running", step, startedAt, sessionID: id })

        // Formato determinista al final, sobre el estado completo; luego Verify
        await run("bash", ["./mvnw", "-q", "spotless:apply"], { cwd: directory, onOutput })
        // Lab S23: cada servicio tiene su propio build (mismas reglas de formato)
        for (const svc of services()) {
          await run("bash", ["./mvnw", "-q", "spotless:apply"], { cwd: path.join(directory, svc), onOutput })
        }
        const r = await run("bash", ["./verify-quality.sh", "--fast"], { cwd: directory, onOutput })
        finished = true
        writeStatus({
          state: r.code === 0 ? "passed" : "failed", step, startedAt,
          finishedAt: new Date().toISOString(), exitCode: r.code, sessionID: id,
        })
        if (r.code === 0) {
          attempts.delete(id)
          pending.delete(id)
          return
        }
        if (!wokenByVerify.delete(id)) attempts.delete(id)  // turno de la persona: cuenta nueva
        const n = (attempts.get(id) ?? 0) + 1
        attempts.set(id, n)
        const report = (r.stdout + r.stderr).slice(-3000)
        pending.set(id, n > MAX_ATTEMPTS
          ? `[AC/DC] ${MAX_ATTEMPTS} intentos sin pasar Verify. DETENTE: no sigas modificando código. ` +
            `Resume para la persona qué falla y qué intentaste.\n${report}`
          : `[AC/DC Verify ${n}/${MAX_ATTEMPTS}] Mensaje AUTOMÁTICO del harness (no de la persona): el Verify ` +
            `que se ejecutó al terminar tu último turno falló.\n${report}\n` +
            `Corrige la causa antes de seguir. No desactives reglas, no bajes umbrales, no uses @Disabled ni borres tests. ` +
            `Si una instrucción explícita de la persona te impide corregirlo, no la contradigas: detente y explica el conflicto.`)
        // Lab S24: reanuda la sesión con el informe (el ciclo de V1). El aviso de DETENTE se entrega una sola
        // vez; después el informe solo queda en el contexto, para no reanudar indefinidamente.
        if (n <= MAX_ATTEMPTS + 1) await wake(id, pending.get(id) ?? "")
      } finally {
        if (!finished) {
          writeStatus({ state: "error", step, startedAt, finishedAt: new Date().toISOString(), sessionID: id })
        }
      }
    }
  },
}
