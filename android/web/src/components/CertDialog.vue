<script setup lang="ts">
import { computed, ref } from 'vue'
import { postJson } from '@/api'

/* The ESP32 page's own-CA dialog, one for both: a CA the panel issues with (POST /tls/ca), or a server certificate
   used as it is (POST /tls/server). A certificate and its key, as files (chosen or dropped) or pasted. */
const props = defineProps<{ srvOwn: boolean }>()
const emit = defineEmits<{ done: [text: string] }>()

const dlg = ref<HTMLDialogElement | null>(null)
const kind = ref<'ca' | 'server'>('ca')
const mode = ref<'file' | 'paste'>('file')
const server = computed(() => kind.value === 'server')
const keep = computed(() => server.value && props.srvOwn)   // a renewal may leave the key on the panel

type Drop = { pem: string; state: '' | 'ok' | 'bad'; note: string }
const certFile = ref<Drop>({ pem: '', state: '', note: '' })
const keyFile = ref<Drop>({ pem: '', state: '', note: '' })
const certText = ref('')
const keyText = ref('')
const over = ref<'' | 'cert' | 'key'>('')
const msg = ref({ text: '', cls: '' })
const busy = ref(false)

const certNote = '.crt or .pem: choose or drop it here'
const keyNote = computed(() => (keep.value ? 'Leave it out to keep the key on the panel' : '.key or .pem, not encrypted: choose or drop it here'))

function open(k: 'ca' | 'server') {
  kind.value = k
  certFile.value = { pem: '', state: '', note: certNote }
  keyFile.value = { pem: '', state: '', note: keyNote.value }
  certText.value = keyText.value = ''
  msg.value = { text: '', cls: '' }
  dlg.value?.showModal()
}
defineExpose({ open })

const pems = computed(() => ({
  cert: mode.value === 'file' ? certFile.value.pem : certText.value,
  key: mode.value === 'file' ? keyFile.value.pem : keyText.value,
}))
const ready = computed(() => {
  const keyOk = /-----BEGIN [A-Z ]*PRIVATE KEY-----/.test(pems.value.key) || (!pems.value.key.trim() && keep.value)
  return /-----BEGIN CERTIFICATE-----/.test(pems.value.cert) && keyOk
})

async function take(file: File, what: 'cert' | 'key') {
  const text = await file.text()
  const ok = what === 'cert' ? /-----BEGIN CERTIFICATE-----/.test(text) : /-----BEGIN [A-Z ]*PRIVATE KEY-----/.test(text)
  const encrypted = /ENCRYPTED/.test(text)
  const d: Drop = {
    pem: ok && !encrypted ? text : '',
    state: ok && !encrypted ? 'ok' : 'bad',
    note: file.name + ': ' + (encrypted ? 'encrypted, the panel needs it unencrypted'
      : ok ? (what === 'cert' ? 'a certificate' : 'a private key') : 'not a PEM ' + (what === 'cert' ? 'certificate' : 'private key')),
  }
  if (what === 'cert') certFile.value = d
  else keyFile.value = d
}
function picked(ev: Event, what: 'cert' | 'key') {
  const f = (ev.target as HTMLInputElement).files?.[0]
  if (f) take(f, what)
}
function dropped(ev: DragEvent, what: 'cert' | 'key') {
  over.value = ''
  const f = ev.dataTransfer?.files[0]
  if (f) take(f, what)
}

async function go() {
  busy.value = true
  try {
    const body: { cert: string; key?: string } = { cert: pems.value.cert }
    if (pems.value.key.trim()) body.key = pems.value.key
    await postJson(server.value ? '/api/v1/tls/server' : '/api/v1/tls/ca', body)
    certFile.value.pem = keyFile.value.pem = certText.value = keyText.value = ''
    dlg.value?.close()
    emit('done', server.value ? 'Your server certificate is in use. Reload in a moment, under the name it was made for.'
      : 'Your CA is in use: download its certificate if your devices do not trust it yet. Reload in a moment.')
  } catch (e) {
    msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <dialog ref="dlg" class="icons confirm" aria-labelledby="caTitle">
    <h2 id="caTitle">{{ server ? 'Use your own server certificate' : 'Use your own CA' }}</h2>
    <p class="sub">{{ server
      ? 'The panel answers https with this certificate as it is, for example one from Let\'s Encrypt, and issues none itself.'
      : 'The panel issues its server certificate with your CA. Handy when your devices trust it already, or to share one CA between all your panels: upload the same one to each.' }}</p>
    <p v-if="!server" class="cahint">No CA yet? Make one on your computer: <code>tools/make_ca.sh "My home CA"</code><br>
      A certificate from Let's Encrypt is no CA: it goes under <b>Use your own server certificate</b>.</p>
    <div class="seg" role="tablist">
      <button type="button" role="tab" :aria-selected="mode === 'file' ? 'true' : 'false'" @click="mode = 'file'">Files</button>
      <button type="button" role="tab" :aria-selected="mode === 'paste' ? 'true' : 'false'" @click="mode = 'paste'">Paste PEM</button>
    </div>
    <div v-if="mode === 'file'" class="cafiles">
      <label class="drop" :class="[certFile.state, { over: over === 'cert' }]" @dragover.prevent="over = 'cert'"
        @dragleave="over = ''" @drop.prevent="dropped($event, 'cert')">
        <input type="file" accept=".crt,.pem,.cer" hidden @change="picked($event, 'cert')">
        <span class="dropicon" aria-hidden="true"></span>
        <span class="droptext"><b>{{ server ? 'Certificate with its chain (fullchain)' : 'CA certificate' }}</b><small>{{ certFile.note }}</small></span>
      </label>
      <label class="drop" :class="[keyFile.state, { over: over === 'key' }]" @dragover.prevent="over = 'key'"
        @dragleave="over = ''" @drop.prevent="dropped($event, 'key')">
        <input type="file" accept=".key,.pem" hidden @change="picked($event, 'key')">
        <span class="dropicon" aria-hidden="true"></span>
        <span class="droptext"><b>{{ keep ? 'Its private key, if it has a new one' : 'Its private key' }}</b><small>{{ keyFile.note }}</small></span>
      </label>
    </div>
    <div v-else class="cafiles">
      <label><span>{{ server ? 'Certificate with its chain (fullchain)' : 'CA certificate' }}</span>
        <textarea v-model="certText" rows="4" spellcheck="false" placeholder="-----BEGIN CERTIFICATE-----"></textarea></label>
      <label><span>{{ keep ? 'Its private key, if it has a new one' : 'Its private key' }}</span>
        <textarea v-model="keyText" rows="4" spellcheck="false" placeholder="-----BEGIN EC PRIVATE KEY-----"></textarea></label>
    </div>
    <p class="sub">{{ server ? 'It runs out: renew it in time, a script can do that (see the install guide).'
      : 'Devices that trust the current CA need the new one.' }} The key stays on the panel: it can not be downloaded
      again.</p>
    <span class="msg" :class="msg.cls">{{ msg.text }}</span>
    <div class="end">
      <button class="b sec" type="button" @click="dlg?.close()">Cancel</button>
      <button class="b" type="button" :disabled="!ready || busy" @click="go">{{ server ? 'Use this certificate' : 'Use this CA' }}</button>
    </div>
  </dialog>
</template>
