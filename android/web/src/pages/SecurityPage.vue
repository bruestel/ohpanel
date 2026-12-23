<script setup lang="ts">
import DocLink from '@/components/DocLink.vue'
import { computed, ref, watch } from 'vue'
import { fmtDay, postJson, reloadForLogin, useInfo, useTls } from '@/api'
import CertDialog from '@/components/CertDialog.vue'

/* Settings → Security, as the ESP32 page's: the password, and the HTTPS card -- the panel's CA or your own, your
   own server certificate, how to install the CA, "Always use https" and the names the server certificate covers. */
const { tls, error, reload } = useTls(30000)
const { info } = useInfo(5000)

type Msg = { text: string; cls: string }
const none: Msg = { text: '', cls: '' }

// the password protection, the ESP32 page's: a password that is set shows as set; Change opens the field for a
// new one, Remove marks it to go (protection with it) -- only Save does either. Without one the field is open.
const aUser = ref('admin')
const aEnabled = ref(false)
const aPass = ref('')
const aShow = ref(false)
const aTouched = ref(false)
const passMode = ref<'' | 'change' | 'remove'>('')   // '' as stored
const passSet = computed(() => info.value?.auth.has_password ?? false)
const mode = computed(() => (passSet.value ? passMode.value : 'change'))
watch(() => info.value?.auth, (a) => {
  if (a && !aTouched.value) { aUser.value = a.user || 'admin'; aEnabled.value = a.enabled }
}, { immediate: true })
const aMsg = ref<Msg>(none)
async function saveAuth() {
  const data: { user: string; enabled: boolean; password?: string } = { user: aUser.value.trim() || 'admin', enabled: aEnabled.value }
  if (aPass.value) data.password = aPass.value
  const removing = passSet.value && passMode.value === 'remove'
  if (removing) { data.password = ''; data.enabled = false }
  if (data.enabled && !passSet.value && !data.password) {
    aMsg.value = { text: 'Choose a password first: protection needs one.', cls: 'err' }
    return
  }
  const was = info.value?.auth
  try {
    await postJson('/api/v1/config/auth', data)
    passMode.value = ''
    aPass.value = ''
    if (removing) aEnabled.value = false
    aTouched.value = false
    // protection now on, a new password or user while it is: every later request in the background is refused (401)
    // and gets no login dialog -- the page loaded anew does (as the ESP32 page)
    const ask = data.enabled && (!was?.enabled || !!data.password || data.user !== was?.user)
    aMsg.value = { text: removing ? 'Saved: the password is removed, protection is off.'
      : ask ? 'Saved. The page loads anew: log in with ' + (data.password ? 'the new password.' : 'the password.')
      : data.password ? 'Saved, with the new password.' : 'Saved.', cls: 'ok' }
    if (ask) reloadForLogin(1500)
  } catch (e) {
    aMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}

// the state pill next to the title
const pill = computed(() => {
  if (error.value) return { cls: '', dot: 'warn', text: 'unknown: ' + error.value }
  if (!tls.value) return { cls: '', dot: '', text: ' ' }
  return tls.value.running
    ? { cls: 'ok', dot: 'ok', text: `running on port ${tls.value.port}` }
    : { cls: '', dot: 'warn', text: 'not running: the certificate is being made, or failed' }
})

// Always use https
const forceMsg = ref<Msg>(none)
async function setForce(ev: Event) {
  const box = ev.target as HTMLInputElement
  try {
    await postJson('/api/v1/tls', { force: box.checked })
    forceMsg.value = { text: box.checked ? 'Saved: http now opens the https page.' : 'Saved.', cls: 'ok' }
    reload()
  } catch (e) {
    box.checked = !box.checked
    forceMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}

// the CA box
const caName = computed(() => tls.value?.ca?.subject.replace(/^CN=/, '').replace(/,O=.*/, '') || 'none yet')
const fp = computed(() => tls.value?.ca?.fingerprint ?? '')
const fpShort = computed(() => (fp.value.length > 20 ? fp.value.slice(0, 11) + ' … ' + fp.value.slice(-5) : fp.value))
const copied = ref(false)
const fpEl = ref<HTMLElement | null>(null)
const fpFull = ref(false)
async function copyFp() {
  try {
    await navigator.clipboard.writeText(fp.value)
    copied.value = true
    window.setTimeout(() => (copied.value = false), 2000)
  } catch {
    // no clipboard over http: show it whole and selected
    fpFull.value = true
    window.setTimeout(() => fpEl.value && getSelection()?.selectAllChildren(fpEl.value), 0)
  }
}
const caMsg = ref<Msg>(none)
const certDlg = ref<InstanceType<typeof CertDialog> | null>(null)
const renewDlg = ref<HTMLDialogElement | null>(null)
function certDone(text: string) {
  caMsg.value = { text, cls: 'ok' }
  window.setTimeout(reload, 3000)
}
async function stopOwnServer() {
  try {
    await postJson('/api/v1/tls/server', { remove: true })
    caMsg.value = { text: 'The panel issues its certificate again. Reload in a moment.', cls: 'ok' }
    window.setTimeout(reload, 3000)
  } catch (e) {
    caMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}
async function renewKeys() {
  renewDlg.value?.close()
  try {
    await postJson('/api/v1/tls', { renew: true })
    caMsg.value = { text: 'New keys are being made: download the certificate again and install it on your devices.', cls: 'ok' }
    window.setTimeout(reload, 5000)
  } catch (e) {
    caMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}

// how to install it, per system (the ESP32 page's guide)
const GUIDES: Record<string, string[]> = {
  Windows: ['Download the certificate and open it.', 'Choose Install Certificate, then Current User.',
    'Choose Place all certificates in the following store, then Trusted Root Certification Authorities.',
    'Finish, then restart the browser (Edge and Chrome use this store).'],
  macOS: ['Download the certificate and open it: Keychain Access adds it to the login keychain.',
    'Open the certificate there, expand Trust and set When using this certificate to Always Trust.',
    'Close the window and confirm with your password.'],
  'iPhone/iPad': ['Open this page in Safari and download the certificate; allow the profile.',
    'Settings, General, VPN & Device Management: install the OHpanel profile.',
    'Settings, General, About, Certificate Trust Settings: turn on full trust for the OHpanel CA.'],
  Android: ['Download the certificate.',
    'Settings, Security (or Security & privacy, More security settings), Encryption & credentials.',
    'Install a certificate, CA certificate, Install anyway, then choose the downloaded file.'],
  Linux: ['Debian, Ubuntu: <code>sudo cp ohpanel-ca.crt /usr/local/share/ca-certificates/ && sudo update-ca-certificates</code>',
    'Fedora: <code>sudo cp ohpanel-ca.crt /etc/pki/ca-trust/source/anchors/ && sudo update-ca-trust</code>',
    'Chrome and Chromium keep their own list: <code>certutil -d sql:$HOME/.pki/nssdb -A -t "C,," -n "OHpanel CA" -i ohpanel-ca.crt</code>'],
  Firefox: ['Firefox has its own list on every system: Settings, Privacy & Security, Certificates, View Certificates.',
    'Authorities, Import: choose the downloaded file.',
    'Tick Trust this CA to identify websites and confirm.'],
}
function ownOs(): string {
  const ua = navigator.userAgent, pf = navigator.platform || ''
  return /iPhone|iPad/.test(ua) ? 'iPhone/iPad' : /Android/.test(ua) ? 'Android' : /Firefox/.test(ua) ? 'Firefox'
    : /Mac/.test(pf) ? 'macOS' : /Win/.test(pf) ? 'Windows' : 'Linux'
}
const os = ref(ownOs())

// the names the certificate covers: its own (grey), the ones added (removable), a field to add
const hosts = ref<string[]>([])
// (asked again every 30 s: names added or removed here and not saved yet stay)
watch(() => tls.value?.hosts, (h, had) => { if (hosts.value.join() === (had ?? []).join()) hosts.value = [...(h ?? [])] }, { immediate: true })
const saved = computed(() => tls.value?.hosts ?? [])
const dirty = computed(() => hosts.value.join() !== saved.value.join())
const fixedNames = computed(() =>
  (tls.value?.server?.names ?? []).filter((n) => !saved.value.some((h) => n === h || n.endsWith('.' + h))))
const adding = ref('')
const hostsMsg = ref<Msg>(none)
function addHost(text: string) {
  const add = text.split(/[\s,]+/).map((h) => h.trim().toLowerCase()).filter((h) => h && !hosts.value.includes(h))
  if (!add.length) return
  hosts.value.push(...add)
  hostsMsg.value = none
}
function onKey(ev: KeyboardEvent) {
  if (ev.key === 'Enter' || ev.key === ',' || ev.key === ' ') {
    ev.preventDefault()
    addHost(adding.value)
    adding.value = ''
  } else if (ev.key === 'Backspace' && !adding.value && hosts.value.length) {
    hosts.value.pop()
  }
}
function onBlur() {
  addHost(adding.value)
  adding.value = ''
}
async function saveHosts() {
  try {
    await postJson('/api/v1/tls', { hosts: hosts.value })
    hostsMsg.value = { text: tls.value?.ca?.own ? 'Saved. The server certificate is being issued anew.'
      : 'Saved. A new CA certificate is being made: install it again on your devices.', cls: 'ok' }
    window.setTimeout(reload, 5000)
  } catch (e) {
    hostsMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}
// the /64 of the panel's global IPv6 address, offered while it is not in the list
const prefix64 = computed(() => {
  const g = (info.value?.net.ipv6 ?? []).map((a) => a.split('/')[0]).find((a) => /^[23]/.test(a))
  if (!g) return ''
  const [head, tail = ''] = g.split('::')
  const h = head ? head.split(':') : [], t = tail ? tail.split(':') : []
  const all = g.includes('::') ? [...h, ...Array(8 - h.length - t.length).fill('0'), ...t] : h
  return all.slice(0, 4).map((x) => x.replace(/^0+(?=.)/, '')).join(':') + '::/64'
})
</script>

<template>
  <section>
    <div class="card">
      <h2>Password protection</h2>
      <p class="sub">Protects the web interface with HTTP basic auth.</p>
      <form @submit.prevent="saveAuth" @input="aTouched = true">
        <div class="row">
          <label>User<input v-model="aUser" type="text" autocomplete="username"></label>
          <div class="field">
            <label for="aPass">Password</label>
            <div v-if="mode === ''" class="urlrow">
              <span class="secret-box">●●●●●●●● set</span>
              <button class="b sec" type="button" @click="passMode = 'change'">Change</button>
              <button class="b sec" type="button" @click="passMode = 'remove'; aPass = ''">Remove</button>
            </div>
            <div v-else-if="mode === 'change'" class="urlrow">
              <span class="pw" style="flex:1"><input id="aPass" v-model="aPass" :type="aShow ? 'text' : 'password'"
                autocomplete="new-password" :placeholder="passSet ? 'new password (empty: keep it)' : 'choose a password'">
                <button class="eye" type="button" :aria-pressed="aShow ? 'true' : 'false'"
                  :aria-label="aShow ? 'Hide password' : 'Show password'" @click="aShow = !aShow"></button></span>
              <button v-if="passSet" class="b sec" type="button" @click="passMode = ''; aPass = ''">Cancel</button>
            </div>
            <div v-else class="urlrow">
              <span class="secret-box">removed on Save: protection off</span>
              <button class="b sec" type="button" @click="passMode = ''">Undo</button>
            </div>
          </div>
        </div>
        <label class="check"><input v-model="aEnabled" type="checkbox" role="switch"> Protection enabled</label>
        <div class="actions"><button class="b" type="submit">Save</button><span class="msg" :class="aMsg.cls">{{ aMsg.text }}</span></div>
      </form>
    </div>

    <div class="card">
      <div class="tlshead">
        <h2>HTTPS<DocLink path="docs/install-nspanel.md#a-server-certificate-of-your-own" /></h2>
        <span class="tlspill" :class="pill.cls"><span v-if="pill.dot" class="dot" :class="pill.dot" aria-hidden="true"></span>{{ pill.text }}</span>
      </div>
      <p class="sub">Encrypted access with a certificate from the panel's certificate authority (CA). Install the CA once
        on each device and the browser opens the panel without a warning. The CA vouches for local names and private
        addresses only, nothing on the internet.</p>
      <label class="check"><input type="checkbox" role="switch" :checked="tls?.force ?? false" :disabled="!tls"
        @change="setForce"> Always use https <span class="sub">(the page; the API stays on http as well, for scripts)</span></label>
      <span class="msg" :class="forceMsg.cls">{{ forceMsg.text }}</span>

      <div class="cabox">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12,1L3,5V11C3,16.55 6.84,21.74 12,23C17.16,21.74 21,16.55 21,11V5L12,1M10,17L6,13L7.41,11.59L10,14.17L16.59,7.58L18,9L10,17Z" /></svg>
        <div class="caname"><b>{{ caName }}</b><span class="catag" :class="{ own: tls?.ca?.own }">{{ tls?.ca?.own ? 'your own CA' : 'made by this panel' }}</span></div>
        <div class="cameta">
          <span>valid until {{ tls?.ca ? fmtDay(tls.ca.valid_to) : '' }}</span>
          <span>SHA-256 <code ref="fpEl" :title="fp">{{ fpFull ? fp : fpShort }}</code>
            <button class="linkbtn" type="button" @click="copyFp">{{ copied ? 'copied' : 'copy' }}</button></span>
        </div>
        <div class="actions">
          <a class="b" href="/api/v1/tls/ca.crt" download="ohpanel-ca.crt">Download certificate</a>
          <button class="b sec" type="button" :disabled="!tls" @click="certDlg?.open('ca')">Use your own CA…</button>
          <button class="b sec" type="button" :disabled="!tls" @click="certDlg?.open('server')">{{ tls?.server?.own ? 'Replace your server certificate…' : 'Use your own server certificate…' }}</button>
          <button v-if="tls?.server?.own" class="b sec quiet" type="button" @click="stopOwnServer">Stop using it</button>
          <button class="b sec quiet" type="button" :disabled="!tls" @click="renewDlg?.showModal()">Make new keys…</button>
        </div>
        <span class="msg" :class="caMsg.cls">{{ caMsg.text }}</span>
      </div>

      <h3 class="screenh">Install it on your devices</h3>
      <div class="ostabs" role="tablist">
        <button v-for="(_, name) in GUIDES" :key="name" class="b sec" type="button" role="tab"
          :aria-selected="name === os ? 'true' : 'false'" @click="os = name as string">{{ name }}</button>
      </div>
      <!-- the guides are this page's own text -->
      <ol class="osguide"><li v-for="(step, i) in GUIDES[os]" :key="i" v-html="step"></li></ol>
      <p class="sub">Compare the SHA-256 fingerprint above with what your device shows before you trust it.</p>

    </div>
    <div class="card">
      <h2>The panel's names</h2>
      <p class="sub">The names you open the panel under. Without a password it answers over http only to its address,
        to names of the home network (such as ohpanel.local) and to those added here. The https certificate covers them too.</p>
      <div class="namechips">
        <span v-for="n in fixedNames" :key="'f' + n" class="nc fixed">{{ n }}</span>
        <span v-for="h in hosts" :key="'h' + h" class="nc">{{ h }}<button type="button" :title="'Remove ' + h"
          @click="hosts = hosts.filter((x) => x !== h)">✕</button></span>
        <input v-model="adding" type="text" spellcheck="false" autocapitalize="off"
          placeholder="Add a name or an IPv6 prefix…" @keydown="onKey" @blur="onBlur">
      </div>
      <p class="sub">Grey ones come by themselves. Server certificate valid until
        {{ tls?.server ? fmtDay(tls.server.valid_to) : '' }}, issued anew whenever the address or a name changes, and
        30 days before its end. <button v-if="prefix64 && !hosts.includes(prefix64)" class="linkbtn" type="button"
          :title="prefix64" @click="addHost(prefix64)">Add the current IPv6 prefix</button></p>
      <p v-if="tls?.server?.own" class="sub">Your own server certificate is in use: the panel issues none. The grey
        names are the ones it was made for; those you add count over http only. Renew it before the date above, see the
        install guide.</p>
      <p v-if="tls?.ca?.own" class="sub">With your own CA: for https it has to allow the names
        you add (tools/make_ca.sh takes them when it makes the CA). Over http they count without that.</p>
      <div v-if="dirty" class="actions"><button class="b" type="button" @click="saveHosts">Save names</button>
        <button class="b sec" type="button" @click="hosts = [...saved]">Undo</button></div>
      <span class="msg" :class="hostsMsg.cls">{{ hostsMsg.text }}</span>
      <details class="raw"><summary>When do I need more names?</summary>
        <p class="sub">Do you reach the panel under another name as well, for example one you gave it in your router or
          your own DNS server (panel.myhome.example)? Add it here. It then counts with every name below it (such as
          kitchen.panel.myhome.example), over http and in the https certificate.</p>
        <p class="sub">Reaching it by a global IPv6 address? The CA vouches only for private addresses; add your network's
          prefix (such as 2001:db8:1:2::/64) and the certificate covers the panel's address in it. Only worth it if your
          provider keeps the prefix. A unique local address (fd…), which many routers hand out besides, is covered
          without that.</p>
        <p class="sub">Only if you use https: with the panel's own CA, saving a change makes a new CA certificate. Download it
          again and replace the old one on every device.</p>
      </details>
    </div>

    <CertDialog ref="certDlg" :srv-own="tls?.server?.own ?? false" @done="certDone" />
    <dialog ref="renewDlg" class="icons confirm" aria-labelledby="renewTitle">
      <h2 id="renewTitle">Make new keys</h2>
      <p>The panel makes a new CA of its own and a new server certificate.</p>
      <ul>
        <li>every device has to install the new CA certificate, the old one stops working</li>
        <li v-if="tls?.ca?.own">your own CA is dropped: the panel no longer uses it</li>
        <li v-if="tls?.server?.own">your own server certificate is dropped as well</li>
      </ul>
      <div class="end">
        <button class="b sec" type="button" @click="renewDlg?.close()">Cancel</button>
        <button class="b danger" type="button" @click="renewKeys">Make new keys</button>
      </div>
    </dialog>
  </section>
</template>

<style scoped>
section { display: grid; gap: 1rem }
.tlshead { display: flex; align-items: center; gap: .6rem; flex-wrap: wrap }
.tlshead h2 { flex: 1; margin: 0 }
.tlspill { display: inline-flex; align-items: center; gap: .4rem; font-size: 13px; padding: .15rem .65rem;
  border-radius: 999px; background: var(--surface2) }
.tlspill.ok { background: color-mix(in srgb, var(--ok) 15%, transparent) }
.linkbtn { border: none; background: none; padding: 0; font: inherit; font-size: 13px; color: var(--theme); cursor: pointer }
.linkbtn:hover { text-decoration: underline }
.cameta .linkbtn { margin-left: .4rem }
.cabox { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: .2rem 1rem; margin: .9rem 0 .4rem;
  padding: .9rem 1rem; border: 1px solid var(--line); border-radius: .8rem }
.cabox > svg { width: 40px; height: 40px; fill: var(--theme); grid-row: span 2 }
.caname { display: flex; flex-wrap: wrap; align-items: center; gap: .5rem; font-size: 15px; min-width: 0; overflow-wrap: anywhere }
.catag { font-size: 11px; line-height: 1.7; padding: 0 .55rem; border-radius: 999px; background: var(--surface2); color: var(--dim) }
.catag.own { background: color-mix(in srgb, var(--alt) 15%, transparent); color: var(--alt-shade) }
.cameta { display: flex; flex-wrap: wrap; gap: .2rem .9rem; align-items: center; font-size: 13px; color: var(--dim) }
.cameta code { font-size: 12px; color: var(--fg); overflow-wrap: anywhere }
.cabox .actions { grid-column: 1 / -1; margin-top: .6rem; align-items: center; flex-wrap: wrap }
.cabox > .msg { grid-column: 1 / -1 }
.cabox > .msg:empty { display: none }
button.b.sec.quiet { margin-left: auto; color: var(--dim); border-color: var(--line) }
button.b.sec.quiet:hover { color: var(--fg); background: var(--surface2) }
.screenh { margin: 1.1rem 0 .2rem; font-size: 14px }
.ostabs { display: flex; flex-wrap: wrap; gap: .35rem; margin: .3rem 0 .5rem }
.ostabs button[aria-selected="true"], .ostabs button[aria-selected="true"]:hover { background: var(--accent); color: #fff;
  border-color: var(--accent) }
.osguide { margin: .2rem 0 .4rem 1.2rem; padding: 0; display: grid; gap: .3rem; font-size: 14px }
.osguide :deep(code) { font-size: 12px; overflow-wrap: anywhere }
.namechips { display: flex; flex-wrap: wrap; gap: .35rem; align-items: center; padding: .35rem; margin: .3rem 0;
  border: 1px solid var(--line); border-radius: .6rem }
.namechips .nc { display: inline-flex; align-items: center; gap: .3rem; font: 12px/1.8 ui-monospace, monospace;
  padding: 0 .6rem; border-radius: 999px; background: var(--surface2); overflow-wrap: anywhere }
.namechips .nc.fixed { background: transparent; border: 1px solid var(--line); color: var(--dim) }
.namechips .nc button { border: none; background: none; padding: 0; color: var(--dim); cursor: pointer; font-size: 13px }
.namechips .nc button:hover { color: var(--err) }
.namechips input { flex: 1; width: auto; min-width: 12rem; border: none; background: none; height: auto; padding: .2rem;
  font-size: 13px; box-shadow: none }
.namechips input:focus { outline: none }
details.raw summary { cursor: pointer; color: var(--dim); font-size: 13px; margin: .6rem 0 .4rem }
</style>
