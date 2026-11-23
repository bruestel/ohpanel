import { computed, reactive } from 'vue'
import { getApi, pageGuard, postJson } from './api'

/* The panel's config (GET/POST /api/v1/panel, PanelConfig.kt), as the ESP32 page edits it: changed on the Panel
   page, kept while other pages are shown, saved whole from the navbar's bar ("Unsaved panel changes"). */

// eslint-disable-next-line @typescript-eslint/no-explicit-any
export type PanelCfg = Record<string, any>

/* the ESP32's languages (its texts), its names and order; en is the default */
export const LANGUAGES: [string, string][] = [
  ['en', 'English'], ['de', 'Deutsch'], ['fr', 'Français'], ['es', 'Español'], ['it', 'Italiano'],
  ['nl', 'Nederlands'], ['pt', 'Português'], ['da', 'Dansk'], ['sv', 'Svenska'], ['nb', 'Norsk'], ['fi', 'Suomi'],
  ['bg', 'Български'], ['cs', 'Čeština'], ['el', 'Ελληνικά'], ['et', 'Eesti'], ['ga', 'Gaeilge'], ['hr', 'Hrvatski'],
  ['hu', 'Magyar'], ['lt', 'Lietuvių'], ['lv', 'Latviešu'], ['mt', 'Malti'], ['pl', 'Polski'], ['ro', 'Română'],
  ['sk', 'Slovenčina'], ['sl', 'Slovenščina'],
]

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
  /** why the config could not be loaded: on the Panel page */
  loadError: '',
  busy: false,
})

export const panelDirty = computed(() => panel.cfg !== null && canonical(panel.cfg) !== panel.saved)

export async function loadPanel() {
  const cfg = await getApi<PanelCfg>('/api/v1/panel')
  panel.cfg = cfg
  panel.saved = canonical(cfg)
  panel.error = ''
  panel.loadError = ''
}

/* the panel's config loaded, unless there are changes not saved yet */
export async function loadPanelIfClean() {
  if (panelDirty.value) return
  try {
    await loadPanel()
  } catch (e) {
    panel.loadError = e instanceof Error ? e.message : String(e)
  }
}

/* one member of display; the default (`fallback`) leaves it out, as the ESP32 page does */
export function editDisplay(key: string, value: unknown, fallback: unknown) {
  if (!panel.cfg) return
  const display = { ...(panel.cfg.display ?? {}) }
  if (value === fallback) delete display[key]
  else display[key] = value
  const cfg = { ...panel.cfg }
  if (Object.keys(display).length) cfg.display = display
  else delete cfg.display
  panel.cfg = cfg
  panel.error = ''
}

/* one member of home (left out when it is its default) */
export function editHome(key: string, value: unknown, fallback?: unknown) {
  if (!panel.cfg) return
  const home = { ...((panel.cfg.home as Record<string, unknown>) ?? {}) }
  if (value === fallback || value === undefined) delete home[key]
  else home[key] = value
  const cfg = { ...panel.cfg }
  if (Object.keys(home).length) cfg.home = home
  else delete cfg.home
  panel.cfg = cfg
  panel.error = ''
}

/* one member of display.screen (it lives in the eWeLink app and Android: the panel reads it for the page, sets it as
   it saves) */
export function editScreen(key: string, value: unknown) {
  if (!panel.cfg) return
  const display = { ...(panel.cfg.display ?? {}) }
  display.screen = { ...(display.screen ?? {}), [key]: value }
  panel.cfg = { ...panel.cfg, display }
  panel.error = ''
}

/* display.sound changed by `change`, as the ESP32 page's editSound: what is left empty is left out */
export function editSound(change: (so: PanelCfg) => void) {
  if (!panel.cfg) return
  const display = { ...(panel.cfg.display ?? {}) }
  const so: PanelCfg = { ...(display.sound ?? {}) }
  change(so)
  if (so.notifications && !Object.keys(so.notifications).length) delete so.notifications
  if (so.melodies && !Object.keys(so.melodies).length) delete so.melodies
  if (Object.keys(so).length) display.sound = so
  else delete display.sound
  const cfg = { ...panel.cfg }
  if (Object.keys(display).length) cfg.display = display
  else delete cfg.display
  panel.cfg = cfg
  panel.error = ''
}

export async function savePanel() {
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
  loadPanel().catch((e) => { panel.error = e instanceof Error ? e.message : String(e) })
}

pageGuard.dirty = () => panelDirty.value
// leaving the page with changes not saved: the browser asks (not when the page reloads itself)
window.addEventListener('beforeunload', (ev) => { if (panelDirty.value && !pageGuard.reloading) ev.preventDefault() })
