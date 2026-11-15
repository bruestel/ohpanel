<script setup lang="ts">
import { updating } from '@/transfer'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { getApi, postJson, type Crash, type DiagOverview, type KernelAnswer, type LogLine } from '@/api'
import { fmtUptime } from '@/format'
import DotText from '@/components/DotText.vue'
import LoadingNote from '@/components/LoadingNote.vue'

/* Diagnostics, as the ESP32 page's: how the panel started and what crashed; Android's log (logcat) followed while
   the page is open, every 2 seconds what came since; the kernel's log. */

// ---- overview ----
const ov = ref<DiagOverview | null>(null)
const ovError = ref('')
const ovBusy = ref(false)
async function loadOverview() {
  ovBusy.value = true
  try { ov.value = await getApi<DiagOverview>('/api/v1/diag'); ovError.value = '' }
  catch (e) { ovError.value = e instanceof Error ? e.message : String(e) }
  finally { ovBusy.value = false }
}

// crash reports deleted: one, or every tombstone and ANR
const delMsg = ref({ text: '', cls: '' })
async function del(kind: string, name: string | null, what: string) {
  if (!confirm(`Delete ${what}? It cannot be brought back.`)) return
  ovBusy.value = true
  try {
    ov.value = await postJson<DiagOverview>('/api/v1/diag/delete', name ? { kind, name } : { kind })
    delMsg.value = { text: 'Deleted.', cls: 'ok' }
  } catch (e) {
    delMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    ovBusy.value = false
  }
}
const counter = computed(() => {
  const c = ov.value?.boot_counter
  if (c == null) return { dot: '' as const, text: 'unknown (no longer in the log)' }
  return c === 0 ? { dot: 'ok' as const, text: '0' }
    : { dot: (c >= 3 ? 'err' : 'warn') as 'err' | 'warn', text: `${c}: starts that did not last; at 5 the panel restores its factory firmware` }
})
// Android's boot reason, "<kind>,<detail>[,<detail>]" ("reboot," with none): its kind in words, the detail after
const KINDS: Record<string, string> = {
  reboot: 'Restart', cold: 'Power on', warm: 'Warm restart', hard: 'Hard reset', watchdog: 'Watchdog',
  kernel_panic: 'Kernel panic', shutdown: 'Shutdown', bootloader: 'Bootloader', recovery: 'Recovery',
}
const bootReason = computed(() => {
  const r = ov.value?.boot_reason
  if (!r) return '–'
  const [kind, ...rest] = r.split(',')
  const detail = rest.filter((x) => x).join(', ')
  return (KINDS[kind] ?? kind) + (detail ? ` (${detail})` : '')
})
const panic = computed(() => ov.value?.pstore.find((p) => p.name.startsWith('dmesg-ramoops')) ?? null)
const KIND: Record<string, string> = { tombstone: 'crashed (native)', anr: 'not responding', pstore: 'kernel' }
const fileUrl = (c: Crash) => `/api/v1/diag/file?kind=${c.kind}&name=${encodeURIComponent(c.name)}`
const when = (ms: number) => new Date(ms).toLocaleString('en-GB', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })

// ---- logcat ----
const LEVELS = [['V', 'Verbose'], ['D', 'Debug'], ['I', 'Info'], ['W', 'Warning'], ['E', 'Error']] as const
const level = ref('I')
const proc = ref('')
const query = ref('')
const audit = ref(false)
const paused = ref(false)
const lines = ref<LogLine[]>([])
const processes = ref<string[]>([])
const logError = ref('')
const logLoaded = ref(false)   // the first answer came (after a filter change too)
let next = 0
let timer: number | undefined
const box = ref<HTMLElement | null>(null)

async function followLog() {
  window.clearTimeout(timer)
  if (!paused.value) {
    try {
      let more = true
      while (more) {
        const params = new URLSearchParams({ since: String(next), level: level.value, process: proc.value, q: query.value, audit: audit.value ? '1' : '0' })
        const r = await getApi<{ next: number; lines: LogLine[]; more: boolean; processes: string[] }>(`/api/v1/diag/log?${params}`)
        more = r.more
        next = r.next
        processes.value = r.processes
        if (r.lines.length) {
          const atEnd = box.value ? box.value.scrollTop + box.value.clientHeight >= box.value.scrollHeight - 20 : true
          lines.value = lines.value.concat(r.lines).slice(-3000)
          if (atEnd) nextTick(() => { if (box.value) box.value.scrollTop = box.value.scrollHeight })
        }
      }
      logError.value = ''
    } catch (e) {
      logError.value = e instanceof Error ? e.message : String(e)
    }
    logLoaded.value = true
  }
  timer = window.setTimeout(followLog, 2000)
}
// a filter changed: what is kept, anew
let refilter: number | undefined
watch([level, proc, query, audit], () => {
  window.clearTimeout(refilter)
  refilter = window.setTimeout(() => { lines.value = []; next = 0; logLoaded.value = false; followLog() }, 300)
})
const fmtT = (ms: number) => {
  const d = new Date(ms)
  return d.toLocaleTimeString('en-GB', { hourCycle: 'h23' }) + '.' + String(d.getMilliseconds()).padStart(3, '0')
}
const cls = (l: string) => (l === 'E' || l === 'F' ? 'e' : l === 'W' ? 'w' : '')
const logUrl = computed(() => `/api/v1/diag/log.txt?${new URLSearchParams({ level: level.value, process: proc.value, q: query.value, audit: audit.value ? '1' : '0' })}`)

// ---- kernel ----
const kernel = ref<KernelAnswer | null>(null)
const kProblems = ref(true)
const kAll = ref(false)
const kError = ref('')
const kBusy = ref(false)
let kTimer: number | undefined
const kbox = ref<HTMLElement | null>(null)
async function loadKernel() {
  window.clearTimeout(kTimer)
  kBusy.value = true
  try {
    kernel.value = await getApi<KernelAnswer>(`/api/v1/diag/kernel?problems=${kProblems.value ? 1 : 0}&all=${kAll.value ? 1 : 0}`)
    kError.value = ''
    nextTick(() => { if (kbox.value) kbox.value.scrollTop = kbox.value.scrollHeight })
  } catch (e) {
    kError.value = e instanceof Error ? e.message : String(e)
  }
  kBusy.value = false
  kTimer = window.setTimeout(loadKernel, 15000)
}
watch([kProblems, kAll], loadKernel)
const kcls = (lv: number) => (lv <= 3 ? 'e' : lv === 4 ? 'w' : '')

onMounted(() => { loadOverview(); followLog(); loadKernel() })
onBeforeUnmount(() => { window.clearTimeout(timer); window.clearTimeout(kTimer); window.clearTimeout(refilter) })
</script>

<template>
  <section>
    <div class="card">
      <h2>Diagnostics<LoadingNote v-if="ovBusy" class="hload" :text="ov ? 'Refreshing…' : 'Loading…'" /></h2>
      <p class="sub">How the panel last started and what crashed since: Android keeps a report of an app that crashed
        (a tombstone) or stopped answering (an ANR), the kernel one of a panic before the start.</p>
      <div v-if="ovError && !updating" class="msg err">{{ ovError }}</div>
      <div class="stats">
        <div class="stat"><b :title="ov?.boot_reason ?? ''">{{ bootReason }}</b><span>Last start</span></div>
        <div class="stat"><b>{{ ov ? fmtUptime(ov.uptime_s) : '–' }}</b><span>Up for</span></div>
        <div class="stat"><b><DotText v-if="ov" :state="counter.dot" :text="counter.text" /><template v-else>–</template></b><span>Boot counter</span></div>
        <div class="stat"><b><DotText v-if="ov" :state="ov.incremental ? 'err' : 'ok'"
          :text="ov.incremental ? `${ov.incremental}: the kernel panics on them at every start, reinstall with --no-incremental` : 'none'" /><template v-else>–</template></b>
          <span>Incremental installs</span></div>
        <div class="stat"><b><DotText v-if="ov" :state="panic ? 'err' : 'ok'" :text="panic ? `panicked (${when(panic.time)})` : 'none'" /><a
          v-if="panic" class="dl" :href="fileUrl(panic)" download>Download</a><button v-if="panic" class="dl" type="button"
          :disabled="ovBusy" @click="del('pstore', panic.name, 'the kernel\'s crash report')">Delete</button><template v-if="!ov">–</template></b><span>Kernel crash before this start</span></div>
      </div>
      <h3 class="screenh">Crash reports</h3>
      <div class="stats">
        <div v-for="c in ov?.crashes ?? []" :key="c.kind + c.name" class="stat">
          <b>{{ c.process ?? '?' }} · {{ KIND[c.kind] }} · {{ when(c.time) }}<a class="dl" :href="fileUrl(c)" download>Download</a><button
            class="dl" type="button" :disabled="ovBusy" @click="del(c.kind, c.name, `the report of ${c.process ?? c.name}`)">Delete</button></b>
          <span>{{ c.kind === 'anr' ? 'ANR' : 'Tombstone' }}</span>
        </div>
        <div v-if="ov && !ov.crashes.length" class="stat"><b>none</b><span>Reports</span></div>
        <div v-if="!ov && !ovError" class="stat"><b><LoadingNote /></b><span>Reports</span></div>
      </div>
      <div class="actions" style="margin-top:.75rem">
        <button class="b sec" type="button" :disabled="ovBusy" @click="loadOverview">Refresh</button>
        <button v-if="ov?.crashes.length" class="b sec" type="button" :disabled="ovBusy"
          @click="del('all', null, `all ${ov.crashes.length} crash reports`)">Delete all</button>
        <span class="msg" :class="delMsg.cls">{{ delMsg.text }}</span>
      </div>
    </div>

    <div class="card">
      <h2>Log</h2>
      <p class="sub">Android's log (logcat: every app and the system), followed while this page is open. The SELinux
        audit's lines (it logs every access it would deny, from every process) are left out unless asked for.</p>
      <div class="row filters">
        <label>Level<select v-model="level"><option v-for="[v, name] in LEVELS" :key="v" :value="v">{{ name }} and above</option></select></label>
        <label>App<select v-model="proc"><option value="">All</option><option v-for="p in processes" :key="p" :value="p">{{ p }}</option></select></label>
        <label>Contains<input v-model="query" type="text" placeholder="text or tag" spellcheck="false" autocapitalize="off"></label>
      </div>
      <label class="check"><input v-model="audit" type="checkbox" role="switch"> Also the SELinux audit's lines</label>
      <pre ref="box" class="box log"><template v-for="l in lines" :key="l.seq"><span :class="cls(l.level)">{{ fmtT(l.t) }} {{ l.level }} {{ l.process }} {{ l.tag }}: {{ l.msg }}</span>
</template><template v-if="!lines.length"><LoadingNote v-if="!logLoaded" /><template v-else>{{ (!updating && logError) || 'Nothing yet.' }}</template></template></pre>
      <div class="actions" style="margin-top:.75rem">
        <button class="b sec" type="button" @click="paused = !paused; if (!paused) followLog()">{{ paused ? 'Resume' : 'Pause' }}</button>
        <button class="b sec" type="button" @click="lines = []">Clear view</button>
        <a class="b sec" :href="logUrl" download>Download</a>
      </div>
    </div>

    <div class="card">
      <h2>Kernel<LoadingNote v-if="kBusy" class="hload" :text="kernel ? 'Refreshing…' : 'Loading…'" /></h2>
      <p class="sub">The kernel's own log (dmesg). The panel's drivers write a lot at warning level; the SELinux audit's
        lines (it logs every access it would deny) are left out unless asked for.</p>
      <div class="stats">
        <div class="stat"><b><template v-if="kernel">{{ `${kernel.errors} errors · ${kernel.warnings} warnings · ${kernel.total} lines` }}</template><template v-else-if="kError && !updating">{{ kError }}</template><LoadingNote v-else /></b><span>Since the start</span></div>
      </div>
      <label class="check"><input v-model="kProblems" type="checkbox" role="switch"> Errors and warnings only</label>
      <label class="check"><input v-model="kAll" type="checkbox" role="switch"> Also the system's and the audit's lines</label>
      <pre ref="kbox" class="box log"><template v-for="(l, i) in kernel?.lines ?? []" :key="i"><span :class="kcls(l.level)">[{{ l.t.toFixed(1).padStart(8) }}] {{ l.msg }}</span>
</template></pre>
      <div class="actions" style="margin-top:.75rem">
        <button class="b sec" type="button" :disabled="kBusy" @click="loadKernel">Refresh</button>
        <a class="b sec" href="/api/v1/diag/kernel.txt" download>Download</a>
      </div>
    </div>
  </section>
</template>

<style scoped>
section { display: grid; gap: 1rem }
.screenh { margin: 1.1rem 0 .2rem; font-size: 14px }
.dl { margin-left: .75rem; color: var(--theme); font-weight: 600; text-decoration: none; font-size: 13px;
  background: none; border: none; padding: 0; cursor: pointer; font-family: inherit }
button.dl:disabled { opacity: .5; cursor: default }
.hload { margin-left: .75rem; vertical-align: .05em }
.filters { margin: .3rem 0 .6rem }
pre.box { margin: 0; padding: .6rem .7rem; max-height: 18rem; overflow: auto; background: var(--surface2);
  border: 1px solid var(--line); border-radius: .5rem; font: 12px/1.5 ui-monospace, Menlo, monospace }
pre.box.log { max-height: 28rem; font: 12px/1.45 ui-monospace, SFMono-Regular, Menlo, monospace; white-space: pre-wrap; overflow-wrap: anywhere }
pre.box.log .w { color: var(--warn) }
pre.box.log .e { color: var(--err) }
.check { display: flex; margin: .3rem 0 }
</style>
