<script setup lang="ts">
import DocLink from '@/components/DocLink.vue'
import { computed, onMounted, ref } from 'vue'
import { getApi } from '@/api'
import { transfer, update, updating } from '@/transfer'
import DotText from '@/components/DotText.vue'

/* Settings → Firmware, as the ESP32 page's: the app running, and an update from an APK -- checked by the panel (this
   app's, signed with the same key, not older unless asked), installed, the app started again; this page then loads
   the new web interface by itself (a new build id). Also from a script:
   curl -u user:password --data-binary @app-release.apk https://<panel>:8443/api/v1/ota */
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
      <h2>Update<DocLink path="nspanel-pro-gen2/android/README.md#update" /></h2>
      <p class="sub">An APK of OHpanel (app-release.apk). One signed with another key is refused: it would not install over
        this app. Also from a script: <code>curl -u user:password --data-binary @app-release.apk https://&lt;panel&gt;:8443/api/v1/ota</code></p>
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
      <template v-if="busy || transfer.shown">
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
progress { margin-top: .9rem }
.phase { margin-top: .35rem; font-size: 13px; color: var(--dim) }
.phase b { color: var(--fg); font-weight: 600 }
.phase.ok b { color: var(--ok) }
.phase.err b { color: var(--err) }
</style>
