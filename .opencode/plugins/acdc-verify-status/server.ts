// .opencode/plugins/acdc-verify-status/server.ts — parte de servidor vacía (lab S24).
// OpenCode V2 carga la parte TUI de los plugins que carga su servidor ("The TUI loads the TUI parts of
// the plugins its server loads"); este fichero solo existe para que se descubra tui.tsx. El estado lo
// escribe verify-quality.ts en target/acdc/verify-status.json.
export default {
  id: "acdc.verify-status",
  async setup(): Promise<void> {},
}
