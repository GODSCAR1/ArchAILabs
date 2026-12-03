/** @jsxImportSource @opentui/solid */
// .opencode/plugins/acdc-verify-status/tui.tsx — indicador del Verify en el pie del prompt (lab S24).
// Lee cada 2 s target/acdc/verify-status.json, que escribe verify-quality.ts, y muestra:
//   ⏳ Verify 03:12 · Capa 1: …   mientras corre (tiempo transcurrido y paso actual)
//   ✓ Verify 12:32 / ✗ Verify 12:32 · <paso>   al terminar
// Además, un toast al empezar y al terminar. Solo lee: no ejecuta nada ni influye en el Verify.
import { Plugin } from "@opencode/plugin/tui"
import fs from "node:fs"
import path from "node:path"

type Status = { state?: string; step?: string; startedAt?: string; finishedAt?: string }

const POLL_MS = 2000

function time(iso?: string): string {
  const d = iso ? new Date(iso) : undefined
  return d && !Number.isNaN(d.getTime())
    ? d.toLocaleTimeString("es-CO", { hour: "2-digit", minute: "2-digit", hour12: false })
    : ""
}

function elapsed(iso?: string): string {
  const start = iso ? new Date(iso).getTime() : Number.NaN
  if (Number.isNaN(start)) return ""
  const s = Math.max(0, Math.floor((Date.now() - start) / 1000))
  return `${String(Math.floor(s / 60)).padStart(2, "0")}:${String(s % 60).padStart(2, "0")}`
}

function label(s: Status | undefined): string {
  switch (s?.state) {
    case "running": return `⏳ Verify ${elapsed(s.startedAt)} · ${s.step ?? ""}`
    case "passed": return `✓ Verify ${time(s.finishedAt)}`
    case "failed": return `✗ Verify ${time(s.finishedAt)} · ${s.step ?? ""}`
    case "error": return `! Verify ${time(s.finishedAt)} (el plugin no pudo terminarlo)`
    default: return ""
  }
}

function read(file: string): Status | undefined {
  try {
    return JSON.parse(fs.readFileSync(file, "utf8")) as Status
  } catch {
    return undefined
  }
}

export default Plugin.define({
  id: "acdc.verify-status",
  setup(context: any) {
    const directory: string = context.location?.directory ?? process.cwd()
    const file = path.join(directory, "target", "acdc", "verify-status.json")
    const [view, update] = context.storage.memory("acdc-verify-status", { initial: { text: "" } })

    let lastText = ""
    let lastKey: string | undefined
    const tick = (): void => {
      const s = read(file)
      const text = label(s)
      if (text !== lastText) {
        lastText = text
        update(draft => { draft.text = text })  // API 2.3.0: el setter recibe una mutación, no un objeto
      }
      // Toast solo en las transiciones que ocurren con la TUI abierta (no al arrancar).
      const key = s?.state ? `${s.state}@${s.startedAt}` : undefined
      if (lastKey !== undefined && key !== undefined && key !== lastKey) {
        try {
          if (s?.state === "running") context.ui.toast.show({ title: "AC/DC", message: "Verify en curso", variant: "info", duration: 3000 })
          if (s?.state === "passed") context.ui.toast.show({ title: "AC/DC", message: "Verify en verde", variant: "success", duration: 5000 })
          if (s?.state === "failed") context.ui.toast.show({ title: "AC/DC", message: `Verify falló en: ${s.step ?? "?"}`, variant: "error", duration: 8000 })
          if (s?.state === "error") context.ui.toast.show({ title: "AC/DC", message: "El plugin no pudo terminar el Verify", variant: "warning", duration: 8000 })
        } catch { /* sin toasts disponibles: queda el indicador del pie */ }
      }
      lastKey = key ?? lastKey
    }

    tick()
    lastKey = lastKey ?? "inicio"
    const timer = setInterval(tick, POLL_MS)

    context.ui.slot({
      append: "prompt.footer.status",
      render: () => <text fg={context.theme?.text?.base}>{view.text}</text>,
    })

    return () => clearInterval(timer)
  },
})
