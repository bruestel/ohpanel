import { onBeforeUnmount, onMounted, ref } from 'vue'

/* GET /api/v1/info (WebServer.kt, SystemInfo.kt) */

export interface Info {
  device: string
  version: string
  /** the build number */
  version_code: number
  /** the network hostname, fixed by the firmware ("smart"): what the router shows */
  hostname: string | null
  /** new with every install of the app: an open page reloads for the new web interface */
  build: number
  /** an update running or just ended (update/Transfer.kt): followed then (transfer.ts) */
  transfer: { running: boolean; ended_ago_ms: number } | null
  /** how OHpanel runs (PanelMode.kt): "unset" until chosen, every page then asks */
  setup: PanelMode | 'unset' | 'pending'
  /** the Voice assistant page in the menu: only where the panel has its marker file (SystemInfo.kt VOICE_MENU) */
  voice_menu?: boolean
  /** openHAB as set (empty url: not set up), its state stream and items (OpenhabClient.kt) */
  openhab: {
    url: string; connected: boolean; last_error: string | null; version: string | null
    subscribed: number; received: number; reconnects: number
    tls: { protocol: string; full_handshakes: number; resumed: number; reused: number; session_age_s: number | null; renew_after_s: number } | null
    http: string | null
  }
  /** which panel (PanelModel.kt): model and generation by the eWeLink app's UIID; relays, proximity, display measured */
  panel: {
    model: string; generation: number; uiid: number | null; product_model: string | null; ewelink_name: string | null
    relays: number; proximity: boolean; ram_mb: number; display: string
  }
  uptime_s: number
  app_uptime_s: number
  system: {
    model: string
    manufacturer: string
    android: string
    sdk: number
    firmware: string
    kernel: string | null
    ewelink: string | null
  }
  cpu: { cores: number; mhz: number | null; load_pct: number | null; cores_pct: number[] }
  memory: { total: number; available: number; app_heap_used: number; app_heap_max: number }
  temperature_c: number | null
  relays: boolean[] | null
  net: {
    state: string
    ssid: string | null
    rssi: number | null
    channel: number | null
    frequency_mhz: number | null
    link_mbps: number | null
    ip: string | null
    prefix: number | null
    ipv6: string[]
    gateway: string | null
    gateway6: string | null
    dns: string[]
    time_servers: { server: string; source: string }[]
    interface: string | null
  }
  time: { epoch_ms: number; tz_name: string; ntp_server: string; auto: boolean }
  /** force: "Always use https" */
  https: { running: boolean; port: number; http_port: number; force: boolean }
  /** the password protection (WebAuth.kt), the ESP32's */
  auth: { enabled: boolean; has_password: boolean; user: string }
}

/* A 401: the panel wants its password (protection switched on, the password or user changed -- here, in another
   tab). Until the browser has it, every request in the background fails (its login dialog, if it shows one for such a
   request, cancelled or not answered); the page loaded anew asks for it with the page itself: reloaded once, as the
   ESP32 page does. (It keeps it from unsaved panel changes; there is no such editor here yet: at most half-filled
   fields go.) */
let authReload = false
export function reloadForLogin(delayMs = 0) {
  if (authReload || pageGuard.dirty()) return   // unsaved panel changes: kept, as the ESP32 page keeps them
  authReload = true
  window.setTimeout(() => reloadPage(), delayMs)
}

/* Unsaved panel changes (panel.ts): the page is not reloaded by itself then, and leaving it asks. */
export const pageGuard = { dirty: () => false, reloading: false }

/* The page loaded anew by the page itself (a new build, a login): no "leave the page?" question. */
export function reloadPage() {
  pageGuard.reloading = true
  location.reload()
}

/* The API's address from location.origin, which never holds credentials: opened as http://admin:…@panel/,
   the browser refuses a fetch of a relative path (it would carry them). */
export function apiUrl(path: string): string {
  return location.origin + path
}

async function getJson<T>(path: string): Promise<T> {
  const r = await fetch(apiUrl(path), { cache: 'no-store' })
  if (r.status === 401) reloadForLogin()
  if (!r.ok) throw new Error(`${path}: HTTP ${r.status}`)
  return (await r.json()) as T
}

/* GET /api/v1/services (Services.kt, AdbControl.kt) */
export interface Service {
  id: string
  name: string
  running: boolean
  port: number | null
  url: string | null
  hint: string | null
  by: string
  local_only: boolean
}
export interface ServicesAnswer { services: Service[] }

/* GET /api/v1/android (AdbControl.kt, Apps.kt) */
export interface AdbState {
  running: boolean
  network: boolean
  tcp_port: number | null
  wireless: boolean
  wireless_port: number | null
  /** as switched here; off until switched on */
  wanted: boolean
  /** the port used when switched on */
  port: number
}
export interface AndroidApp {
  package: string
  label: string
  component: string
  version: string | null
  system: boolean
  running: boolean
  foreground: boolean
  /** why it cannot be stopped here, null if it can */
  no_stop: string | null
  /** installed besides: it can be uninstalled here */
  removable: boolean
  /** what stopping it ends, asked before */
  stop_warning: string | null
}
/** An APK sent to the panel (AppInstall.kt): what it is; problem: why it cannot be installed there */
export interface ApkOffer {
  id: string; package: string; label: string; version: string
  installed: string | null; kind: 'new' | 'update' | 'same' | 'older'; size: number; problem: string | null
}
/** The install running, or the last one's outcome */
export interface ApkJob {
  phase: 'installing' | 'optimising' | 'done' | 'failed'
  label: string; version: string; note: string | null; phase_ms: number
}
export interface AndroidAnswer {
  adb: AdbState
  apps: AndroidApp[]
  /** the eWeLink app's Home App; null without the eWeLink app */
  home_app: string | null
  setup: SetupState
}
export type PanelMode = 'interface' | 'beside' | 'custom'
export type BackButton = 'ohpanel' | 'ewelink' | 'none'
/* How OHpanel runs and its parts (PanelMode.kt) */
export interface SetupState {
  mode: PanelMode | 'unset' | 'pending'
  /** the one back button */
  back: BackButton
  /** the eWeLink app's start screen black with OHpanel's logo: switched on, and in use */
  start_screen: { enabled: boolean; active: boolean }
  /** OHpanel's own back button over other apps: as chosen, in Android's list, connected */
  ohpanel_back: { enabled: boolean; listed: boolean; running: boolean }
  /** the eWeLink app's floating back button: as chosen here, and as eWeLink has it (null without it) */
  ewelink_back: { enabled: boolean; shown: boolean | null }
}

/** A GET fetched now and every `everyMs` while the component is shown. */
function usePoll<T>(path: string, everyMs: number) {
  const data = ref<T | null>(null)
  const error = ref<string | null>(null)
  let timer: number | undefined
  async function load() {
    try {
      data.value = (await getJson<T>(path)) as T
      error.value = null
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
    }
  }
  onMounted(() => {
    load()
    timer = window.setInterval(load, everyMs)
  })
  onBeforeUnmount(() => window.clearInterval(timer))
  return { data, error, reload: load }
}

export function useInfo(everyMs = 2000) {
  const { data, error, reload } = usePoll<Info>('/api/v1/info', everyMs)
  return { info: data, error, reload }
}

export function useServices(everyMs = 5000) {
  const { data, error, reload } = usePoll<ServicesAnswer>('/api/v1/services', everyMs)
  return { services: data, error, reload }
}

export function useAndroid(everyMs = 5000) {
  const { data, error, reload } = usePoll<AndroidAnswer>('/api/v1/android', everyMs)
  return { android: data, error, reload }
}

/* GET /api/v1/tls (Tls.kt), the ESP32's: the CA, the server certificate, what Settings → Security sets */
export interface TlsAnswer {
  ca: { subject: string; fingerprint: string; valid_to: string; own: boolean } | null
  server: { own: boolean; fingerprint: string; valid_to: string; names: string[] } | null
  running: boolean
  port: number
  force: boolean
  hosts: string[]
}

/** Fetched as the page opens (they change seldom) and when reloaded. */
export function useTls(everyMs = 60000) {
  const { data, error, reload } = usePoll<TlsAnswer>('/api/v1/tls', everyMs)
  return { tls: data, error, reload }
}

/** "2049-12-31" as the ESP32 page writes a date: 31 Dec 2049. */
export function fmtDay(d: string): string {
  const x = new Date(d + 'T12:00:00')
  return isNaN(x.getTime()) ? d : x.toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' })
}

/** Days left until a "2049-12-31" (its end of day). */
export function daysLeft(d: string): number {
  return Math.floor((new Date(d + 'T23:59:59').getTime() - Date.now()) / 86400000)
}

/* Diagnostics (diag/Diagnostics.kt, diag/LogcatBuffer.kt) */
export interface Crash { kind: 'tombstone' | 'anr' | 'pstore'; name: string; time: number; size: number; process: string | null }
export interface DiagOverview {
  boot_reason: string | null
  uptime_s: number
  boot_counter: number | null
  incremental: number
  pstore: Crash[]
  crashes: Crash[]
}
export interface LogLine { seq: number; t: number; level: string; tag: string; pid: number; process: string; msg: string }
export interface LogAnswer { next: number; lines: LogLine[]; more: boolean; processes: string[]; running: boolean }
export interface KernelLine { t: number; level: number; msg: string }
export interface KernelAnswer { lines: KernelLine[]; total: number; errors: number; warnings: number }

export async function getApi<T>(path: string): Promise<T> {
  return getJson<T>(path)
}

/** A service's url or hint with the host this page was opened with ({host}). */
export function withHost(s: string): string {
  return s.replace('{host}', location.hostname)
}

/** A POST to the panel's API; its JSON answer, or an Error with its message. */
export async function postJson<T>(path: string, body?: unknown): Promise<T> {
  const r = await fetch(apiUrl(path), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  if (r.status === 401) reloadForLogin()
  const data = (await r.json().catch(() => ({}))) as T & { error?: string }
  if (!r.ok) throw new Error(data.error ?? `HTTP ${r.status}`)
  return data
}

/* How the eWeLink app drives the relays (RelayModes.kt) */
export type PowerOn = 'off' | 'on' | 'stay'
export interface RelayMode { pulse: boolean; pulse_ms: number; power_on: PowerOn; separated: boolean; thermostat?: string | null }
export interface RelayModes { interlock: boolean; relays: RelayMode[] }

/* A relay's modes in a few words, for the status page */
export function describeMode(m: RelayModes, i: number): string {
  const r = m.relays[i]
  if (!r) return ''
  const parts: string[] = []
  if (r.thermostat) parts.push(`thermostat "${r.thermostat}"`)
  if (m.interlock) parts.push('interlocked')
  if (r.pulse) parts.push(`pulse ${r.pulse_ms >= 1000 ? (r.pulse_ms / 1000).toLocaleString('en') + ' s' : r.pulse_ms + ' ms'}`)
  if (r.separated) parts.push('separated from its switch')
  if (r.power_on !== 'off') parts.push(`after a power cut ${r.power_on === 'on' ? 'on' : 'as before'}`)
  return parts.join(' · ')
}
