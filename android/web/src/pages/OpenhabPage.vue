<script setup lang="ts">
import DocLink from '@/components/DocLink.vue'
import { computed, onMounted, reactive, ref } from 'vue'
import { getApi, postJson } from '@/api'

/* Settings → openHAB, as the ESP32 page's: openHAB in the network (mDNS, each server checked, "Use these settings"),
   the address, no login or an API token, for https the certificate check (the public CAs, a CA of one's own or a
   self-signed certificate, none) and the host name check; Test connection, and after it https offered where openHAB
   answers so too. The panel (OpenhabConfig.kt, Openhab.kt) does the looking: openHAB allows no requests from a page of
   another origin. */

interface Config { url: string; has_token: boolean; tls: string; ca: string; check_name: boolean; ca_info?: string }
interface Discovery {
  found: boolean; host?: string; port?: number; version?: string; public?: boolean; importable?: boolean
  self_signed?: boolean; name_ok?: boolean; names?: string[]; subject?: string; valid_to?: string; pem?: string; fingerprint?: string
}
interface Server { name: string; hostname: string; address: string; http: number; https: number; tls?: Discovery | null; http_ok: boolean; version: string }

// ---- the form
const scheme = ref('http://')
const host = ref('')
const anon = ref(false)
const token = ref('')
const tokenShown = ref(false)
const tls = ref('bundle')
const ca = ref('')
const caInfo = ref('')
const checkName = ref(true)
const TOKEN = reactive({ stored: false, revoked: false })
const msg = ref({ text: '', cls: '' })
const testing = ref(false)
const savedUrl = ref('')

const url = computed(() => (host.value.trim() ? scheme.value + host.value.trim() : ''))
const https = computed(() => scheme.value === 'https://')
const editingToken = computed(() => !TOKEN.stored || TOKEN.revoked)

async function load() {
  try {
    const o = await getApi<Config>('/api/v1/config/openhab')
    const m = /^(https?:\/\/)(.*)$/i.exec(o.url || '')
    scheme.value = m ? m[1].toLowerCase() : 'http://'
    host.value = m ? m[2] : (o.url || '')
    token.value = ''
    TOKEN.stored = o.has_token
    TOKEN.revoked = false
    // a configured openHAB without a token runs without login
    anon.value = !!o.url && !o.has_token
    checkName.value = o.check_name !== false
    tls.value = o.tls || 'bundle'
    ca.value = o.ca || ''
    caInfo.value = o.ca_info ? 'Stored: ' + o.ca_info : ''
    savedUrl.value = o.url || ''
  } catch (e) {
    msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}

// a pasted full address: the protocol into its own field
function onHostInput() {
  const m = /^(https?:\/\/)(.*)$/i.exec(host.value.trim())
  if (m) { scheme.value = m[1].toLowerCase(); host.value = m[2] }
}

/* Absent means "keep the stored token", so an untouched field does not wipe it; "no login" sends an empty one, which
   clears it, and so does a revoked token with nothing typed in its place. */
function form(): Record<string, unknown> {
  const data: Record<string, unknown> = { url: url.value, tls: tls.value, ca: ca.value.trim(), check_name: checkName.value }
  if (anon.value) data.token = ''
  else if (editingToken.value) data.token = token.value
  return data
}

async function save() {
  try {
    await postJson('/api/v1/config/openhab', form())
    msg.value = { text: 'Saved.', cls: 'ok' }
    await load()
  } catch (e) {
    msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}

async function test() {
  testing.value = true
  msg.value = { text: 'testing…', cls: '' }
  try {
    const r = await postJson<{ ok: boolean; error?: string; version: string; locale: string; timezone: string }>('/api/v1/openhab/test', form())
    msg.value = r.ok
      ? { text: `Connected: openHAB ${r.version}, locale ${r.locale}, time zone ${r.timezone}`, cls: 'ok' }
      : { text: r.error ?? 'failed', cls: 'err' }
  } catch (e) {
    msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
  testing.value = false
  offerHttps()   // and whether openHAB answers over https there too
}

// ---- openHAB in the network: looked for when the page opens, shown all at once
const SCAN = reactive({ servers: [] as Server[], busy: false, done: false })
const importIt = reactive<Record<string, boolean>>({})
async function scan(again = false) {
  if (SCAN.busy) return
  SCAN.busy = true
  try {
    const r = await getApi<{ servers: Server[] }>('/api/v1/openhab/scan' + (again ? '?refresh=1' : ''))
    SCAN.servers = r.servers || []
    SCAN.servers.forEach((sv) => { if (sv.tls?.importable) importIt[sv.address] = true })
  } catch {
    SCAN.servers = []
  }
  SCAN.busy = false
  SCAN.done = true
}
const savedHost = computed(() => savedUrl.value.replace(/^https?:\/\//, '').replace(/\/.*$/, ''))
function inUse(sv: Server) {
  return [sv.address + ':' + sv.http, sv.address + ':' + sv.https, sv.hostname + ':' + sv.http, sv.hostname + ':' + sv.https]
    .includes(savedHost.value)
}
const httpsOk = (sv: Server) => !!sv.tls?.found
const reachable = (sv: Server) => httpsOk(sv) || sv.http_ok
function details(sv: Server) {
  return [sv.version ? 'openHAB ' + sv.version : '', sv.hostname,
    [sv.http ? 'http ' + sv.http : '', sv.https ? 'https ' + sv.https : ''].filter(Boolean).join(', ')].filter(Boolean).join(' · ')
}
const short = (fp?: string) => (fp ? fp.slice(0, 8) + '...' + fp.slice(-5) : '')
function useServer(sv: Server) {
  const ok = httpsOk(sv)
  const port = ok ? sv.https : sv.http || sv.https
  const address = sv.address + (port === 443 ? '' : ':' + port)
  scheme.value = ok ? 'https://' : 'http://'
  host.value = address
  let note = ''
  const cert = sv.tls
  if (ok && cert?.public) {
    tls.value = 'bundle'
    checkName.value = true
  } else if (ok && cert?.importable && importIt[sv.address]) {
    tls.value = 'custom'
    ca.value = cert.pem ?? ''
    checkName.value = !!cert.name_ok
    caInfo.value = `Self-signed, issued for ${(cert.names || []).join(', ') || '?'}, valid until ${cert.valid_to || '?'}, SHA-256 ${short(cert.fingerprint)}`
    if (!cert.name_ok)
      note = ` The host name check is off: the certificate is issued for "${(cert.names || [])[0] || '?'}", not "${sv.address}".`
  }
  offer.value = null
  msg.value = { text: `Taken over: ${scheme.value}${address}.${note} Save to keep it.`, cls: 'ok' }
}

/* https offered: after Test connection (where the address has no CA of its own yet), the panel looks for openHAB over
   https on it (443, 8443, or the port given) and, where it answers, offers to switch: with a certificate of a public
   authority just the protocol, with a self-signed one also that certificate to trust (its fingerprint shown for
   comparing). "Not now" leaves that host alone until the page is opened again. */
const offer = ref<(Discovery & { address: string }) | null>(null)
const dismissed = new Set<string>()
async function offerHttps() {
  const h = host.value.trim()
  if (!h || dismissed.has(h) || (tls.value === 'custom' && ca.value.trim()) || (https.value && tls.value === 'bundle')) {
    offer.value = null
    return
  }
  let r: Discovery
  try { r = await postJson<Discovery>('/api/v1/openhab/discover', { url: url.value }) } catch { return }
  if (host.value.trim() !== h) return   // typed on meanwhile
  const address = r.found ? r.host + (r.port === 443 ? '' : ':' + r.port) : ''
  if (!r.found || (!r.public && !r.importable) || (https.value && h === address && !r.importable)) { offer.value = null; return }
  offer.value = { ...r, address }
}
function notNow() { dismissed.add(host.value.trim()); offer.value = null }
function takeOffer() {
  const r = offer.value
  if (!r) return
  scheme.value = 'https://'
  host.value = r.address
  if (r.public) {
    tls.value = 'bundle'
    checkName.value = true
  } else {
    tls.value = 'custom'
    ca.value = r.pem ?? ''
    checkName.value = !!r.name_ok
    caInfo.value = `${r.self_signed ? 'Self-signed' : 'Its CA'}, issued for ${(r.names || []).join(', ') || '?'}, valid until ${r.valid_to || '?'}, SHA-256 ${short(r.fingerprint)}`
  }
  msg.value = {
    text: `Taken over from openHAB on port ${r.port}.` + (r.public || r.name_ok ? '' : ` The host name check is off: the certificate is issued for "${(r.names || [])[0] || '?'}", not "${r.host}".`) + ' Save to keep it.',
    cls: 'ok',
  }
  offer.value = null
}

onMounted(async () => { await load(); scan() })
</script>

<template>
  <section>
    <div class="card">
      <h2>openHAB<DocLink path="docs/install-nspanel-pro.md#4-connect-openhab" /></h2>
      <p class="sub">The panel reads item states from openHAB and sends commands to it through the REST API.</p>

      <div class="offer">
        <b>openHAB in your network</b>
        <div v-if="SCAN.busy || !SCAN.done" class="busy"><i></i>Looking for openHAB in your network and at its certificates...</div>
        <template v-else-if="!SCAN.servers.length">
          <p class="dim" style="margin:.4rem 0 0">No openHAB found. openHAB announces itself by mDNS, which stays in its own
            network: one in another network (another VLAN) shows only where the router passes mDNS on. Enter its address
            below.</p>
          <button class="b sec" type="button" style="margin-top:.5rem" @click="scan(true)">Search again</button>
        </template>
        <template v-else>
          <div v-for="sv in SCAN.servers" :key="sv.address" class="srv">
            <div>
              <b>{{ sv.address }}</b><span v-if="inUse(sv)" class="tag">in use</span>
              <div class="dim">{{ details(sv) }}</div>
              <div v-if="!reachable(sv)" class="dim">The panel gets no answer from it: not reachable from the panel's
                network (a firewall between?).</div>
              <label v-if="sv.tls?.importable" class="check"><input v-model="importIt[sv.address]" type="checkbox" role="switch">
                Import its self-signed certificate (SHA-256 {{ short(sv.tls.fingerprint) }})</label>
            </div>
            <button class="b sec" type="button" :disabled="!reachable(sv)" @click="useServer(sv)">Use these settings</button>
          </div>
          <p class="dim" style="margin:.5rem 0 0">Found by mDNS. "Use these settings" fills in the form below, with https
            where the server has it; Save keeps them. <a href="#" @click.prevent="scan(true)">Search again</a></p>
        </template>
      </div>

      <form @submit.prevent="save">
        <label>Address<span class="urlrow"><select v-model="scheme" aria-label="Protocol">
          <option value="http://">http://</option><option value="https://">https://</option></select><input
          v-model="host" type="text" placeholder="openhab.local:8080" autocomplete="off" spellcheck="false"
          autocapitalize="off" @input="onHostInput"></span></label>

        <div v-if="offer" class="offer">
          <b>openHAB also answers over https, on port {{ offer.port }}</b>
          <p v-if="offer.public">Its certificate is checked by a public certificate authority, so https needs nothing else.
            The connection is then encrypted, and the token no longer goes over the network readable.</p>
          <template v-else>
            <p>Its certificate is <b>{{ offer.self_signed ? 'self-signed' : 'issued by its own CA' }}</b>, issued for
              <b>{{ (offer.names || []).join(', ') || '?' }}</b>, valid until {{ offer.valid_to || '?' }}. The panel can
              trust exactly this certificate: the connection is then encrypted, and the token no longer goes over the
              network readable.</p>
            <p class="fp">SHA-256&nbsp; {{ offer.fingerprint }}<br><span>Compare it with what your browser shows for
              https://{{ offer.address }} if you want to be sure it is your openHAB.</span></p>
          </template>
          <div class="actions">
            <button class="b" type="button" @click="takeOffer">{{ offer.public ? 'Use https' : 'Use https with this certificate' }}</button>
            <button class="b sec" type="button" @click="notNow">Not now</button>
          </div>
        </div>

        <label class="check"><input v-model="anon" type="checkbox" role="switch"> No login: openHAB allows access without
          one (its “implicit user role”, the default)</label>
        <div v-if="!anon" class="field">
          <label for="hToken">API token</label>
          <div v-if="!editingToken" class="urlrow">
            <span class="secret-box">●●●●●●●● stored</span>
            <button class="b sec" type="button" @click="TOKEN.revoked = true">Revoke</button>
          </div>
          <div v-else class="urlrow">
            <span class="pw" style="flex:1"><input id="hToken" v-model="token" :type="tokenShown ? 'text' : 'password'"
              autocomplete="new-password" :placeholder="TOKEN.stored ? 'new token (empty on Save: none)' : ''">
              <button class="eye" type="button" :aria-label="tokenShown ? 'Hide password' : 'Show password'"
                :aria-pressed="tokenShown" @click="tokenShown = !tokenShown"></button></span>
            <button v-if="TOKEN.stored" class="b sec" type="button" @click="TOKEN.revoked = false; token = ''">Cancel</button>
          </div>
          <p class="sub" style="margin:.35rem 0 0">An API token of a dedicated openHAB account with the <em>user</em> role
            (openHAB: profile &rarr; create new API token). Needed once openHAB's implicit user role is turned off.</p>
        </div>

        <div v-if="https">
          <label>Certificate check<select v-model="tls">
            <option value="bundle">Public certificate authorities (built in)</option>
            <option value="custom">My own CA or self-signed certificate</option>
            <option value="insecure">Do not check (insecure)</option>
          </select></label>
          <template v-if="tls === 'custom'">
            <label>CA certificate (PEM)<textarea v-model="ca" rows="6" spellcheck="false"
              placeholder="-----BEGIN CERTIFICATE-----&#10;...&#10;-----END CERTIFICATE-----"></textarea></label>
            <p class="sub" style="margin:.35rem 0 0">{{ caInfo }}</p>
          </template>
          <label v-if="tls !== 'insecure'" class="check" style="margin-top:.5rem"><input v-model="checkName" type="checkbox"
            role="switch"> The certificate must be issued for this address (host name check)</label>
          <p v-else class="msg err" style="margin:.35rem 0 0">Without a check, anyone in between can pose as openHAB and read
            the token.</p>
        </div>

        <div class="actions">
          <button class="b" type="submit">Save</button>
          <button class="b sec" type="button" :disabled="testing" @click="test">Test connection</button>
          <span class="msg" :class="msg.cls">{{ msg.text }}</span>
        </div>
      </form>
    </div>
  </section>
</template>

<style scoped>
section { display: grid; gap: 1rem }
textarea { width: 100%; box-sizing: border-box; font: 12px/1.4 ui-monospace, Menlo, monospace }
</style>
