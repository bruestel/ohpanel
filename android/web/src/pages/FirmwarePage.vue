<script setup lang="ts">
import DocLink from '@/components/DocLink.vue'
import { computed, onMounted, ref, watch } from 'vue'
import { getApi } from '@/api'
import { transfer, update, updating } from '@/transfer'
import { download, latest, newer, RELEASE_SIGNER, type Release } from '@/updates'
import DotText from '@/components/DotText.vue'

/* Settings → Firmware, as the ESP32 page's: the app running, a newer version from GitHub (looked for only when
   asked; updates.ts), and an update from an APK -- checked by the panel (this
   app's, signed with the same key, not older unless asked), installed, the app started again; this page then loads
   the new web interface by itself (a new build id). Also from a script:
   curl -u user:password --data-binary @ohpanel-nspanel-pro-<version>.apk https://<panel>:8443/api/v1/ota */
interface OtaStatus {
  version: string
  version_code: number
  installed: number
  signer: string
  debuggable: boolean
  last: string | null
  last_at: number | null
}
const st = ref<OtaStatus | null>(null)
const stError = ref('')
async function load() {
  try { st.value = await getApi<OtaStatus>('/api/v1/ota/status'); stError.value = '' }
  catch (e) { stError.value = e instanceof Error ? e.message : String(e) }
}
onMounted(load)
const when = (ms: number) => new Date(ms).toLocaleString('en-GB', { day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
const lastState = computed(() => {
  const l = st.value?.last
  if (!l) return null
  return l === 'done' ? { dot: 'ok' as const, text: 'installed' } : l === 'installing' ? { dot: 'warn' as const, text: 'did not finish' }
    : { dot: 'err' as const, text: l }
})

// a newer version on GitHub; the browser remembers whether test builds are wanted, as the ESP32's page
const TEST_KEY = 'ohpanel.update.test'
const test = ref(false)
try { test.value = localStorage.getItem(TEST_KEY) === '1' } catch { /* no storage */ }
const found = ref<Release | null>(null)   // one that can be installed
const looking = ref(false)
const news = ref({ text: '', cls: '', url: '' })
async function check() {
  if (looking.value || busy.value || !st.value) return
  looking.value = true
  found.value = null
  news.value = { text: 'Looking…', cls: '', url: '' }
  const r = await latest(test.value)
  looking.value = false
  const running = st.value.version
  const kind = r?.channel === 'test' ? 'test build ' : ''
  if (!r) news.value = { text: 'GitHub could not be reached: the browser needs the internet.', cls: 'err', url: '' }
  else if (!newer(r.version, running)) {
    news.value = { text: `Up to date: this panel runs ${running}, the latest ${kind || 'release '}is ${r.version}.`, cls: 'ok', url: '' }
  } else if (!r.app) news.value = { text: `${r.version} has no app for the NSPanel Pro.`, cls: '', url: r.url }
  else if (st.value.signer !== RELEASE_SIGNER) {
    news.value = { text: `OHpanel ${kind}${r.version} is there, but this panel's OHpanel is a build of your own, signed with another key: Android takes no release over it. Make a backup, uninstall it and install the release.`, cls: '', url: r.url }
  } else {
    found.value = r
    news.value = { text: `OHpanel ${kind}${r.version} is there (this panel runs ${running}).`, cls: 'ok', url: r.url }
  }
}
function setTest() {
  try { localStorage.setItem(TEST_KEY, test.value ? '1' : '0') } catch { /* no storage */ }
}
const fromGithub = ref(false)   // which card the running update belongs to
const got = ref<number | null>(null)   // the download, in percent; the upload and the install as an APK's of one's own
async function installFound() {
  const r = found.value
  if (!r || busy.value || !confirm(`Install OHpanel ${r.version}? The app starts again with it.`)) return
  busy.value = fromGithub.value = true
  msg.value = { text: '', cls: '' }
  got.value = 0
  try {
    news.value = { ...news.value, text: `Downloading OHpanel ${r.version}…`, cls: '' }
    const apk = await download(r, (done, total) => { got.value = (done * 100) / total })
    got.value = null
    news.value = { ...news.value, text: 'Sending it to the panel…' }
    const problem = await update(apk, false)
    if (problem) throw new Error(problem)
    news.value = { ...news.value, text: `Sent: the panel installs ${r.version}; this page loads the new version by itself.`, cls: 'ok' }
  } catch (e) {
    got.value = null
    news.value = { ...news.value, text: e instanceof Error ? e.message : String(e), cls: 'err' }
    busy.value = false
  }
}

// sent, but Android did not install it: said on its card, the buttons back
watch(() => transfer.state, (s) => {
  if (s !== 'err' || !busy.value) return
  const why = { text: [transfer.what, transfer.how].filter(Boolean).join(': '), cls: 'err' }
  if (fromGithub.value) news.value = { ...news.value, ...why }
  else msg.value = why
  busy.value = false
  load()
})

const file = ref<File | null>(null)
const over = ref(false)
const downgrade = ref(false)
const msg = ref({ text: '', cls: '' })
const busy = ref(false)
function pick(ev: Event) { file.value = (ev.target as HTMLInputElement).files?.[0] ?? null; msg.value = { text: '', cls: '' } }
function drop(ev: DragEvent) { over.value = false; file.value = ev.dataTransfer?.files[0] ?? null; msg.value = { text: '', cls: '' } }
const fileOk = computed(() => !!file.value && /\.apk$/i.test(file.value.name))

// the transfer as the navbar shows it (transfer.ts): the upload's bytes, then the install, until the new version answers
async function install() {
  if (!file.value) return
  busy.value = true
  fromGithub.value = false
  msg.value = { text: '', cls: '' }
  const problem = await update(file.value, downgrade.value)
  if (problem) { msg.value = { text: problem, cls: 'err' }; busy.value = false }
  else msg.value = { text: 'Sent: the panel installs it; this page loads the new version by itself.', cls: 'ok' }
}
</script>

<template>
  <section>
    <div class="card">
      <h2>Firmware</h2>
      <p class="sub">OHpanel as it runs on the panel. An update comes as an APK of OHpanel, signed with the same key:
        the panel checks it, installs it and starts the app again; this page then loads the new version by itself.</p>
      <div v-if="stError && !updating" class="msg err">{{ stError }}</div>
      <div class="stats">
        <div class="stat"><b>{{ st ? `${st.version} (build ${st.version_code})${st.debuggable ? ' · debug build' : ''}` : '–' }}</b><span>Running</span></div>
        <div class="stat"><b>{{ st ? when(st.installed) : '–' }}</b><span>Installed</span></div>
        <div class="stat"><b :title="st?.signer"><code>{{ st ? st.signer.slice(0, 16) + '…' : '–' }}</code></b><span>Signed by</span></div>
        <div v-if="lastState" class="stat"><b><DotText :state="lastState.dot" :text="lastState.text" /><template
          v-if="st?.last_at"> · {{ when(st.last_at) }}</template></b><span>Last update</span></div>
      </div>
    </div>

    <div class="card">
      <h2>Updates<DocLink path="docs/install-nspanel-pro.md#updates" /></h2>
      <p class="sub">Looks for a newer OHpanel on GitHub. The browser fetches it and hands it to the panel: the browser
        needs the internet, the panel does not.</p>
      <label class="check"><input v-model="test" type="checkbox" role="switch" :disabled="busy || looking" @change="setTest"> Test builds too
        <span class="sub">(the next version before its release, less tried)</span></label>
      <div v-if="news.text" class="msg news" :class="news.cls" role="status">{{ news.text }}
        <a v-if="news.url" :href="news.url" target="_blank" rel="noopener">What is new</a></div>
      <template v-if="got !== null">
        <progress :value="got" max="100"></progress>
        <div class="phase"><b>Downloading {{ Math.floor(got) }} %</b></div>
      </template>
      <template v-else-if="fromGithub && (busy || transfer.shown)">
        <progress :value="transfer.pct" max="100"></progress>
        <div class="phase" :class="transfer.state"><b>{{ transfer.what }}</b> <span>{{ transfer.how }}</span></div>
      </template>
      <div class="actions">
        <button class="b sec" type="button" :disabled="busy || looking || !st" @click="check">Check for updates</button>
        <button v-if="found" class="b" type="button" :disabled="busy" @click="installFound">Install {{ found.version }}</button>
      </div>
    </div>

    <div class="card">
      <h2>Update from a file<DocLink path="android/README.md#update" /></h2>
      <p class="sub">The APK of a release (ohpanel-nspanel-pro-&lt;version&gt;.apk). One signed with another key is refused: it would not install over
        this app. Also from a script: <code>curl -u user:password --data-binary @ohpanel-nspanel-pro-&lt;version&gt;.apk https://&lt;panel&gt;:8443/api/v1/ota</code></p>
      <label class="drop" :class="{ over, ok: fileOk, bad: file && !fileOk }" @dragover.prevent="over = true"
        @dragleave="over = false" @drop.prevent="drop">
        <input type="file" accept=".apk,application/vnd.android.package-archive" hidden @change="pick">
        <span class="dropicon" aria-hidden="true"></span>
        <span class="droptext"><b>{{ file ? file.name : 'The APK' }}</b><small>{{ file
          ? (fileOk ? `${(file.size / 1048576).toFixed(1)} MB` : 'not an .apk') : '.apk: choose or drop it here' }}</small></span>
      </label>
      <label class="check older"><input v-model="downgrade" type="checkbox" role="switch" :disabled="busy"> Allow an older version</label>
      <div class="actions">
        <button class="b" type="button" :disabled="!fileOk || busy" @click="install">Install</button>
      </div>
      <!-- as the ESP32 page's: the bar below, its words on top in the navbar -->
      <template v-if="!fromGithub && (busy || transfer.shown)">
        <progress :value="transfer.pct" max="100"></progress>
        <div class="phase" :class="transfer.state"><b>{{ transfer.what }}</b> <span>{{ transfer.how }}</span></div>
      </template>
      <div class="msg" :class="msg.cls">{{ msg.text }}</div>
    </div>
  </section>
</template>

<style scoped>
section { display: grid; gap: 1rem }
.drop { margin: .75rem 0 0 }
.drop b { font-weight: 600 }
.older { margin: 1rem 0 1.1rem }
.news { margin-top: .75rem }
.news a { color: var(--accent) }
.actions { margin-top: .9rem }
progress { margin-top: .9rem }
.phase { margin-top: .35rem; font-size: 13px; color: var(--dim) }
.phase b { color: var(--fg); font-weight: 600 }
.phase.ok b { color: var(--ok) }
.phase.err b { color: var(--err) }
</style>
