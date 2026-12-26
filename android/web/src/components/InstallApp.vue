<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { apiUrl, getApi, postJson, reloadForLogin, type ApkJob, type ApkOffer } from '@/api'

/* Another app installed on the panel (AppInstall.kt): its APK is sent, the panel looks at it and says what it is,
   and installs it once agreed to in the dialog; the job is then followed, also on a page opened meanwhile. */
const emit = defineEmits<{ installed: [] }>()
const dlg = ref<HTMLDialogElement | null>(null)
const over = ref(false)
const sending = ref<{ name: string; pct: number } | null>(null)
const offer = ref<ApkOffer | null>(null)
const noIcon = ref(false)
const optimise = ref(false)
const job = ref<ApkJob | null>(null)
const msg = ref({ text: '', cls: '' })

const running = computed(() => job.value?.phase === 'installing' || job.value?.phase === 'optimising')
const busy = computed(() => sending.value !== null || offer.value !== null || running.value)
const mb = (b: number) => (b < 1048576 ? `${Math.ceil(b / 1024)} KB` : `${(b / 1048576).toFixed(1)} MB`)
const clock = (ms: number) => { const s = Math.floor(ms / 1000); return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}` }

function pick(ev: Event) {
  const box = ev.target as HTMLInputElement
  const f = box.files?.[0]
  box.value = ''   // the same file chosen again counts too
  if (f) send(f)
}
function drop(ev: DragEvent) {
  over.value = false
  const f = ev.dataTransfer?.files[0]
  if (f && !busy.value) send(f)
}

let xhr: XMLHttpRequest | null = null
function send(f: File) {
  job.value = null
  if (!/\.(apk|apks|xapk|apkm)$/i.test(f.name)) { msg.value = { text: `${f.name} is not an APK.`, cls: 'err' }; return }
  msg.value = { text: '', cls: '' }
  sending.value = { name: f.name, pct: 0 }
  const x = xhr = new XMLHttpRequest()
  const failed = (text: string) => { sending.value = null; xhr = null; msg.value = { text, cls: 'err' } }
  x.open('POST', apiUrl('/api/v1/android/apk'))
  x.setRequestHeader('Content-Type', 'application/vnd.android.package-archive')
  x.upload.onprogress = (e) => { if (e.lengthComputable && sending.value) sending.value.pct = (e.loaded / e.total) * 100 }
  x.onerror = () => failed('The panel did not answer.')
  x.onabort = () => { sending.value = null; xhr = null }
  x.onload = () => {
    if (x.status === 401) reloadForLogin()
    let a: { offer?: ApkOffer; error?: string } = {}
    try { a = JSON.parse(x.responseText) } catch { /* no JSON */ }
    if (x.status !== 200 || !a.offer) return failed(a.error ?? `HTTP ${x.status}`)
    sending.value = null; xhr = null
    noIcon.value = false
    offer.value = a.offer
    dlg.value?.showModal()
  }
  x.send(f)
}

/** The dialog closed without installing: the panel lets the APK go. */
function decline() {
  const o = offer.value
  offer.value = null
  if (o && !o.problem) postJson('/api/v1/android/apk/discard', { id: o.id }).catch(() => { /* let go by itself later */ })
}

async function install() {
  const o = offer.value
  if (!o) return
  offer.value = null   // agreed to: closing the dialog declines nothing
  dlg.value?.close()
  try {
    await postJson('/api/v1/android/apk/install', { id: o.id, optimise: optimise.value })
    job.value = { phase: 'installing', label: o.label, version: o.version, note: null, phase_ms: 0 }
    follow()
  } catch (e) {
    msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}

let timer = 0
function follow() {
  window.clearInterval(timer)
  timer = window.setInterval(async () => {
    const r = await getApi<{ job: ApkJob | null }>('/api/v1/android/apk').catch(() => null)
    if (!r) return   // not reached for a moment
    const was = job.value?.phase
    job.value = r.job
    if (!r.job) { msg.value = { text: 'OHpanel started anew meanwhile: the list shows whether the app is installed.', cls: '' }; emit('installed') }
    // it can be started as soon as it is installed, optimised or not
    if (r.job && r.job.phase !== was && r.job.phase !== 'installing') emit('installed')
    if (!running.value) window.clearInterval(timer)
  }, 1000)
}
onMounted(async () => {
  const j = (await getApi<{ job: ApkJob | null }>('/api/v1/android/apk').catch(() => null))?.job
  if (j && (j.phase === 'installing' || j.phase === 'optimising') && !job.value) { job.value = j; follow() }
})
onUnmounted(() => { window.clearInterval(timer); xhr?.abort(); if (offer.value) decline() })
</script>

<template>
  <div class="install">
    <h3>Install an app</h3>
    <label class="drop" :class="{ over, off: busy }" @dragover.prevent="over = !busy" @dragleave="over = false" @drop.prevent="drop">
      <input type="file" accept=".apk,application/vnd.android.package-archive" hidden :disabled="busy" @change="pick">
      <span class="dropicon" aria-hidden="true"></span>
      <span class="droptext"><b>{{ sending ? sending.name : 'An APK' }}</b><small>.apk: choose or drop it here. The panel looks at it and asks before it installs it.</small></span>
    </label>
    <template v-if="sending">
      <progress :value="sending.pct" max="100"></progress>
      <div class="phase"><b>{{ sending.pct < 100 ? `Sending ${Math.floor(sending.pct)} %` : 'The panel looks at it…' }}</b>
        <button v-if="sending.pct < 100" class="b sec" type="button" @click="xhr?.abort()">Cancel</button></div>
    </template>
    <template v-else-if="running">
      <progress></progress>
      <div class="phase" role="status"><b>{{ job!.phase === 'installing' ? `Installing ${job!.label} ${job!.version}` : `Optimising ${job!.label}` }}</b>
        {{ clock(job!.phase_ms) }}{{ job!.phase === 'optimising' ? ' · installed, it can be started already' : '' }}</div>
    </template>
    <div v-else-if="job" class="msg" :class="job.phase === 'done' ? 'ok' : 'err'" role="status">{{ job.phase === 'done'
      ? `${job.label} ${job.version} is installed.` : `${job.label} ${job.version} was not installed.` }} {{ job.note }}</div>
    <div v-if="msg.text" class="msg" :class="msg.cls" role="status">{{ msg.text }}</div>

    <dialog ref="dlg" class="icons confirm" @close="decline">
      <template v-if="offer">
        <div class="who">
          <img v-if="!noIcon" :src="apiUrl(`/api/v1/android/apk/icon/${offer.id}`)" alt="" @error="noIcon = true">
          <div><h2>{{ offer.label }}</h2><small>{{ offer.package }}</small></div>
        </div>
        <p v-if="offer.kind === 'new'">Version {{ offer.version }}, {{ mb(offer.size) }}. Not on the panel yet.</p>
        <p v-else>Version {{ offer.version }}, {{ mb(offer.size) }}. {{ offer.problem ? `On the panel: ${offer.installed}.` : offer.kind === 'same' ? 'This version is on the panel already; it is installed anew, its data stays.'
          : `On the panel: ${offer.installed}; its data stays.` }}</p>
        <p v-if="offer.problem" class="msg err">{{ offer.problem }}</p>
        <template v-else>
          <p class="note">Install only what you trust: it runs on the panel, in your network.</p>
          <label class="check"><input v-model="optimise" type="checkbox" role="switch"> Optimise it afterwards</label>
          <p class="note">Android then translates the whole app ahead of time: it starts and runs faster. It takes up to a few
            minutes, in which the panel is slower, and some more room.</p>
        </template>
      </template>
      <div class="end">
        <button class="b sec" type="button" @click="dlg?.close()">{{ offer?.problem ? 'Close' : 'Cancel' }}</button>
        <button v-if="offer && !offer.problem" class="b" type="button" @click="install">{{ offer.kind === 'update' ? 'Update' : 'Install' }}</button>
      </div>
    </dialog>
  </div>
</template>

<style scoped>
.install { margin-top: 1rem }
h3 { margin: 0 0 .5rem; font-size: 14px }
.off { opacity: .6; pointer-events: none }
progress { margin-top: .9rem }
.phase { display: flex; flex-wrap: wrap; align-items: center; gap: .5rem; margin-top: .35rem; font-size: 13px; color: var(--dim) }
.phase b { color: var(--fg); font-weight: 600 }
.phase button { margin-left: auto }
.msg { margin-top: .75rem }
.who { display: flex; align-items: center; gap: .9rem; margin-bottom: .6rem }
.who img { width: 3rem; height: 3rem; flex: none }
.who h2 { margin: 0 }
.who small, .note { color: var(--dim) }
.who small { overflow-wrap: anywhere }
dialog .note { font-size: 13px }
</style>
