import { computed, reactive } from 'vue'

/* An update of OHpanel in progress, shown in the navbar as the ESP32 page shows a transfer: on every open page, as
   the panel tells it (/api/v1/transfer) -- the upload's bytes, the install, the outcome for 20 s after the new
   version came up. The page that sends the APK shows its upload from the browser's own count (finer), then follows
   the panel as every other page. */
export const transfer = reactive({
  shown: false,
  state: 'run' as 'run' | 'ok' | 'err',
  what: '',
  how: '',
  pct: 0,
})

interface ServerTransfer {
  kind: string
  phase: 'upload' | 'install'
  running: boolean
  done: number
  total: number
  elapsed_ms: number
  phase_ms: number
  ok: boolean
  error: string | null
  version: string | null
  ended_ago_ms: number
}

const INSTALL_MS = 15000   // what an install and the new version's start took: the bar's pace, Android telling nothing
const SHOWN_MS = 20000
let sending = false        // this page sends the APK: its own count while it does
let following = 0
let lastPhase: ServerTransfer | null = null
let lostAt = 0

function show(state: 'run' | 'ok' | 'err', what: string, how: string, pct: number) {
  Object.assign(transfer, { shown: true, state, what, how, pct })
}
const mb = (b: number) => (b / 1048576).toFixed(1) + ' MB'
const secs = (s: number) => (s < 60 ? `${Math.max(1, Math.round(s))} s` : `${Math.floor(s / 60)} min ${Math.round(s % 60)} s`)

function render(t: ServerTransfer) {
  if (t.running && t.phase === 'upload') {
    const pct = t.total ? Math.min(100, (t.done * 100) / t.total) : 0
    const left = t.done > 0 ? ((t.total - t.done) * t.elapsed_ms) / t.done / 1000 : 0
    show('run', `Update ${Math.floor(pct)} %`, `receiving ${mb(t.done)} of ${mb(t.total)}` + (t.elapsed_ms > 2000 && pct < 100 ? ` · ${secs(left)} left` : ''), pct)
  } else if (t.running) {
    show('run', `Installing ${t.version ?? ''}`.trim(), 'the panel installs it, the app starts again', Math.min(95, (t.phase_ms / INSTALL_MS) * 100))
  } else if (t.ok) {
    show('ok', 'Update: done', `now ${t.version ?? 'the new version'} · in ${secs(t.elapsed_ms / 1000)}`, 100)
  } else {
    show('err', 'Update failed', t.error ?? '', 100)
  }
}

/** Follows what the panel reports, every second, while an update runs and its outcome is shown. */
export function follow() {
  if (following) return
  const tick = async () => {
    let t: ServerTransfer | null = null
    let reached = true
    try {
      const r = await fetch(location.origin + '/api/v1/transfer', { cache: 'no-store' })
      if (!r.ok) throw new Error()
      t = ((await r.json()) as { transfer: ServerTransfer | null }).transfer
    } catch { reached = false }
    if (!reached) {
      // gone while the app restarts: still installing, as far as anyone here knows
      if (lastPhase?.phase === 'install') {
        if (!lostAt) lostAt = Date.now()
        const t2 = { ...lastPhase, phase_ms: lastPhase.phase_ms + (Date.now() - lostAt) }
        if (!sending) render(t2)
      }
    } else if (t) {
      lostAt = 0
      lastPhase = t
      if (!(sending && t.phase === 'upload')) render(t)
      if (!t.running && t.ended_ago_ms >= SHOWN_MS) t = null
    }
    if (reached && !t) {
      window.clearInterval(following)
      following = 0
      lastPhase = null
      if (transfer.state !== 'run' || !sending) transfer.shown = false
    }
  }
  following = window.setInterval(tick, 1000)
  tick()
}

/** Sends the APK; its upload counted here, the rest followed as the panel tells it. Returns the problem when refused. */
export function update(file: File, downgrade: boolean): Promise<string | null> {
  return new Promise((resolve) => {
    sending = true
    const started = Date.now()
    const xhr = new XMLHttpRequest()
    xhr.open('POST', location.origin + '/api/v1/ota' + (downgrade ? '?downgrade=1' : ''))
    xhr.setRequestHeader('Content-Type', 'application/vnd.android.package-archive')
    show('run', 'Uploading 0 %', `${mb(0)} of ${mb(file.size)}`, 0)
    xhr.upload.onprogress = (e) => {
      if (!e.lengthComputable) return
      const pct = (e.loaded / e.total) * 100
      const elapsed = (Date.now() - started) / 1000
      const left = e.loaded > 0 ? ((e.total - e.loaded) * elapsed) / e.loaded : 0
      show('run', `Uploading ${Math.floor(pct)} %`, `${mb(e.loaded)} of ${mb(e.total)}` + (elapsed > 2 && pct < 100 ? ` · ${secs(left)} left` : ''), pct)
    }
    xhr.onerror = () => { sending = false; show('err', 'Update failed', 'the panel did not answer', transfer.pct)
      window.setTimeout(() => { if (transfer.state === 'err') transfer.shown = false }, SHOWN_MS); resolve('The panel did not answer.') }
    xhr.onload = () => {
      sending = false
      let body: { error?: string } = {}
      try { body = JSON.parse(xhr.responseText) } catch { /* no JSON */ }
      if (xhr.status !== 200) {
        const why = body.error ?? `HTTP ${xhr.status}`
        show('err', 'Update refused', why, 100)
        follow()
        resolve(why)
        return
      }
      follow()   // the install, as the panel tells it; the page loads the new version by itself (App.vue)
      resolve(null)
    }
    xhr.send(file)
  })
}

/* An update on its way (uploading, installing, the app starting again): the panel not answering for a moment is
   expected then, also while its outcome shows (the page's next poll still to come) -- the pages show no error for it. */
export const updating = computed(() => transfer.shown && transfer.state !== 'err')
