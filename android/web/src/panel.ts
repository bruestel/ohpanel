import { computed, reactive } from 'vue'
import { getApi, pageGuard, postJson } from './api'

/* The panel's configuration (GET/POST /api/v1/panel, PanelConfig.kt), edited in the panel editor framed on the Panel
   page (EditorFrame.vue: the ESP32 page's editor, its NSPanel Pro copy, ?embed=nspanel-pro). While the editor is there
   it holds the configuration -- it loads and saves it (PUT with its version, merging what changed elsewhere) and
   tells each change here ('state'); the navbar's bar ("Unsaved panel changes") saves and discards through it. Before
   it was opened the configuration is loaded and saved here directly (a backup restored, Maintenance). */

// eslint-disable-next-line @typescript-eslint/no-explicit-any
export type PanelCfg = Record<string, any>

/* keys sorted, so the same config compares the same however its members were set */
function canonical(v: unknown): string {
  const sorted = (x: unknown): unknown => Array.isArray(x) ? x.map(sorted)
    : x && typeof x === 'object' ? Object.fromEntries(Object.keys(x).sort().map((k) => [k, sorted((x as PanelCfg)[k])])) : x
  return JSON.stringify(sorted(v))
}

export const panel = reactive({
  cfg: null as PanelCfg | null,
  saved: '' as string,
  /** why the last save failed: in the navbar's bar */
  error: '',
  /** why the config could not be loaded */
  loadError: '',
  busy: false,
})

let editor: Window | null = null
// attached: the editor there (followed by panelDirty, as `editor` is not)
const remote = reactive({ dirty: false, attached: false })
let saving: ((ok: boolean) => void) | null = null

/** The framed editor ready (its window), or gone (null). */
export function editorReady(w: Window | null) {
  editor = w
  // gone: what it had saved counts as saved here (else its configuration would look unsaved against an old one)
  if (!w && !remote.dirty && panel.cfg) panel.saved = canonical(panel.cfg)
  remote.attached = !!w
  if (!w) remote.dirty = false
}
function tellEditor(msg: Record<string, unknown>) { editor?.postMessage({ ohpanel: true, ...msg }, location.origin) }

/** What the framed editor says: its configuration (as it stands, saved or not), unsaved or not, why a save failed. */
export function editorState(text: string, dirty: boolean, error: string) {
  try { panel.cfg = JSON.parse(text) } catch { /* its JSON being typed: what was last whole stays */ }
  remote.dirty = dirty
  panel.error = error
  panel.loadError = ''
  if (saving && (!dirty || error)) { const done = saving; saving = null; panel.busy = false; done(!error) }
}

/** A dialog open in the framed editor (it asks something, a save's conflict say): a save's wait goes on meanwhile */
let editorAsking = false
export function editorDialog(on: boolean) { editorAsking = on }

export const panelDirty = computed(() => remote.attached ? remote.dirty
  : panel.cfg !== null && canonical(panel.cfg) !== panel.saved)

export async function loadPanel() {
  if (editor) { tellEditor({ kind: 'discard' }); return }
  const cfg = await getApi<PanelCfg>('/api/v1/panel')
  panel.cfg = cfg
  panel.saved = canonical(cfg)
  panel.error = ''
  panel.loadError = ''
}

export async function savePanel() {
  if (editor) {
    panel.busy = true
    // done once it says so (saved: nothing unsaved; or why not); 30 s at most, not counting a question it asks
    await new Promise<boolean>((done) => {
      saving = done
      tellEditor({ kind: 'save' })
      let due = Date.now() + 30000
      const giveUp = () => {
        if (saving !== done) return
        // it waits for an answer there -- or did: its confirm() held this page too (the same thread), this comes late
        if (editorAsking || Date.now() - due > 2000) { due = Date.now() + 30000; window.setTimeout(giveUp, 30000); return }
        saving = null; panel.busy = false
        panel.error = 'the editor did not answer: try again, or reload the page'
        done(false)
      }
      window.setTimeout(giveUp, 30000)
    })
    return
  }
  if (!panel.cfg) return
  // what is sent is what counts as saved: a change made while it is on its way stays unsaved
  const body = panel.cfg
  const sent = canonical(body)
  panel.busy = true
  try {
    await postJson('/api/v1/panel', body)
    panel.saved = sent
    panel.error = ''
  } catch (e) {
    panel.error = e instanceof Error ? e.message : String(e)
  } finally {
    panel.busy = false
  }
}

export function discardPanel() {
  if (!confirm('Discard the unsaved panel changes?')) return
  if (editor) { panel.error = ''; tellEditor({ kind: 'discard' }); return }
  loadPanel().catch((e) => { panel.error = e instanceof Error ? e.message : String(e) })
}

pageGuard.dirty = () => panelDirty.value
// leaving the page with changes not saved: the browser asks (not when the page reloads itself)
window.addEventListener('beforeunload', (ev) => { if (panelDirty.value && !pageGuard.reloading) ev.preventDefault() })
