<script setup lang="ts">
import DocLink from '@/components/DocLink.vue'
import { computed, ref, watch } from 'vue'
import { postJson, useAndroid, useInfo, withHost, type AdbState, type BackButton, type SetupState } from '@/api'
import DotText from '@/components/DotText.vue'
import InstallApp from '@/components/InstallApp.vue'
import SetupDialog from '@/components/SetupDialog.vue'
import RelayModesCard from '@/components/RelayModesCard.vue'

/* Settings → Android: ADB over the network (kept by the app and set again at every start,
   so with OHpanel as the Home App the way in stays open) and the apps to start. */
const { android, reload } = useAndroid(5000)
const adb = computed(() => android.value?.adb ?? null)
const busy = ref(false)
const msg = ref<{ text: string; cls: string }>({ text: '', cls: '' })

// the port field follows the panel until edited
const port = ref('')
const portTouched = ref(false)
watch(adb, (a) => { if (a && !portTouched.value) port.value = String(a.port) }, { immediate: true })

async function sendAdb(body: { enabled?: boolean; port?: number }, done: string) {
  busy.value = true
  try {
    const r = await postJson<{ adb: AdbState }>('/api/v1/android/adb', body)
    if (android.value) android.value.adb = r.adb
    portTouched.value = false
    port.value = String(r.adb.port)
    msg.value = { text: done, cls: 'ok' }
    reload()
  } catch (e) {
    msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    busy.value = false
  }
}

async function toggle(ev: Event) {
  const box = ev.target as HTMLInputElement
  const on = box.checked
  await sendAdb({ enabled: on }, on ? 'ADB is on, also after a restart.' : 'ADB is off, also after a restart.')
  box.checked = adb.value?.wanted ?? false   // as the panel has it, also when it refused
}

function savePort() {
  const p = Number(String(port.value).trim() || NaN)   // (a number once typed: type="number")
  if (!Number.isInteger(p)) { msg.value = { text: 'Port: a number', cls: 'err' }; return }
  sendAdb({ port: p }, adb.value?.tcp_port ? `ADB now listens on port ${p}.` : `Port ${p} is used when ADB is switched on.`)
}

// apps: started on the panel's screen
const appMsg = ref<{ text: string; cls: string }>({ text: '', cls: '' })
const starting = ref<string | null>(null)
async function launch(pkg: string, label: string, running = false) {
  starting.value = pkg
  try {
    await postJson('/api/v1/android/launch', { package: pkg })
    appMsg.value = { text: running ? `${label} is in front.` : `${label} started.`, cls: 'ok' }
    window.setTimeout(reload, 1500)
  } catch (e) {
    appMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    starting.value = null
  }
}
// all of them: on this firmware eWeLink, Termux and F-Droid are system apps too
const apps = computed(() => android.value?.apps ?? [])
// shown: OHpanel, the eWeLink app and apps installed besides; the firmware's other system apps behind a switch (kept
// in this browser)
const SHOWN = new Set(['net.bruestel.ohpanel', 'com.eWeLinkControlPanel'])
const ALL_KEY = 'ohpanel.apps.all'
const allApps = ref((() => { try { return localStorage.getItem(ALL_KEY) === '1' } catch { return false } })())
watch(allApps, (v) => { try { localStorage.setItem(ALL_KEY, v ? '1' : '0') } catch { /* private window */ } })
const shownApps = computed(() => (allApps.value ? apps.value : apps.value.filter((a) => SHOWN.has(a.package) || !a.system)))
const hiddenCount = computed(() => apps.value.length - apps.value.filter((a) => SHOWN.has(a.package) || !a.system).length)

const EWELINK = 'com.eWeLinkControlPanel'
async function stop(pkg: string, label: string, warning: string | null) {
  if (warning && !confirm(warning)) return
  starting.value = pkg
  try {
    await postJson('/api/v1/android/stop', { package: pkg })
    appMsg.value = { text: `${label} stopped.`, cls: 'ok' }
    window.setTimeout(reload, 1000)
  } catch (e) {
    appMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    starting.value = null
  }
}

async function uninstall(pkg: string, label: string) {
  if (!confirm(`Uninstall ${label}? Its data on the panel is deleted with it.`)) return
  starting.value = pkg
  try {
    await postJson('/api/v1/android/uninstall', { package: pkg })
    appMsg.value = { text: `${label} uninstalled.`, cls: 'ok' }
    reload()
  } catch (e) {
    appMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    starting.value = null
  }
}

// how OHpanel runs: a choice asked in the dialog (what it sets), the parts below changed alone
const setup = computed(() => android.value?.setup ?? null)
const unset = computed(() => setup.value?.mode === 'unset')
const custom = computed(() => setup.value?.mode === 'custom')
const setupDlg = ref<InstanceType<typeof SetupDialog> | null>(null)
const modeMsg = ref<{ text: string; cls: string }>({ text: '', cls: '' })
function modeDone(m: string) {
  modeMsg.value = {
    text: m === 'interface' ? 'Set up: OHpanel is the panel\'s interface.' : m === 'beside' ? 'Set up: OHpanel runs beside eWeLink.' : 'Custom: set each part below.',
    cls: 'ok',
  }
  reload()
}

const backState = computed(() => {
  const s = setup.value
  if (!s) return null
  if (s.back === 'ohpanel') return s.ohpanel_back.running ? { dot: 'ok' as const, text: 'running' } : { dot: 'warn' as const, text: 'switched on, not running yet' }
  if (s.back === 'ewelink') return s.ewelink_back.shown === false ? { dot: 'warn' as const, text: 'set at the next start' } : { dot: 'ok' as const, text: 'shown' }
  return { dot: '' as const, text: 'none' }
})

// served by the panel (not a file of this page: bound, so the build does not look for it)
const PREVIEW = '/api/v1/android/start-screen.png'
const ssState = computed(() => {
  const s = android.value?.setup.start_screen
  if (!s?.enabled) return { dot: '' as const, text: 'off: the eWeLink app\'s own' }
  return s.active ? { dot: 'ok' as const, text: 'in use' } : { dot: 'warn' as const, text: 'switched on, not in use yet' }
})

// Custom: the Home app, the start screen and the back button edited here, set together by Save (one restart of the
// eWeLink app); each follows the panel until edited
const draft = ref<{ home: string; startScreen: boolean; back: BackButton }>({ home: '', startScreen: false, back: 'none' })
const touched = ref(false)
watch(android, (a) => {
  if (!a || touched.value) return
  draft.value = { home: a.home_app ?? '', startScreen: a.setup.start_screen.enabled, back: a.setup.back }
}, { immediate: true })
const dirty = computed(() => {
  const a = android.value
  if (!a) return false
  return draft.value.home !== (a.home_app ?? '') || draft.value.startScreen !== a.setup.start_screen.enabled ||
    draft.value.back !== a.setup.back
})
function edit() { touched.value = true }
function discard() { touched.value = false; if (android.value) draft.value = { home: android.value.home_app ?? '', startScreen: android.value.setup.start_screen.enabled, back: android.value.setup.back } }
const cBusy = ref(false)
const cMsg = ref<{ text: string; cls: string }>({ text: '', cls: '' })
async function saveCustom() {
  const a = android.value
  if (!a) return
  const body: { home?: string; start_screen?: boolean; back?: BackButton } = {}
  if (draft.value.home !== (a.home_app ?? '')) body.home = draft.value.home
  if (draft.value.startScreen !== a.setup.start_screen.enabled) body.start_screen = draft.value.startScreen
  if (draft.value.back !== a.setup.back) body.back = draft.value.back
  cBusy.value = true
  cMsg.value = { text: 'Setting it; the eWeLink app restarts where something of its changes…', cls: '' }
  try {
    const r = await postJson<{ setup: SetupState }>('/api/v1/android/custom', body)
    a.setup = r.setup
    touched.value = false
    cMsg.value = { text: 'Saved.', cls: 'ok' }
  } catch (e) {
    cMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    cBusy.value = false
    reload()
  }
}
// the relays named only where the panel has them (not the first generation)
const { info: panelInfo } = useInfo(60000)
const relays = computed(() => (panelInfo.value?.panel?.relays ?? 0) > 0)
</script>

<template>
  <section>
    <div v-if="android?.home_app !== null" class="card">
      <h2>How OHpanel runs<DocLink path="android/README.md#how-ohpanel-runs" /></h2>
      <p class="sub">As the panel's interface, or beside the eWeLink app, which then stays the panel's interface: the
        choice sets the Home app, the eWeLink app's start screen and the back button, and sets them again at every
        start. With Custom each is set alone, below. <template v-if="unset">Not chosen yet: until then OHpanel changes
        nothing of the eWeLink app's.</template></p>
      <div class="modes">
        <button type="button" class="mode" :class="{ on: setup?.mode === 'interface' }" :disabled="!android"
          :aria-pressed="setup?.mode === 'interface'" @click="setupDlg?.open('interface')">
          <b>As the panel's interface</b><small>OHpanel is the Home app, the start screen in its look, its back button</small>
        </button>
        <button type="button" class="mode" :class="{ on: setup?.mode === 'beside' }" :disabled="!android"
          :aria-pressed="setup?.mode === 'beside'" @click="setupDlg?.open('beside')">
          <b>Beside eWeLink</b><small>The eWeLink app as it is: its Home app, start screen and back button</small>
        </button>
        <button type="button" class="mode" :class="{ on: custom }" :disabled="!android"
          :aria-pressed="custom" @click="setupDlg?.open('custom')">
          <b>Custom</b><small>The Home app, the start screen and the back button each set alone</small>
        </button>
      </div>
      <span class="msg" :class="modeMsg.cls">{{ modeMsg.text }}</span>
      <SetupDialog ref="setupDlg" @done="modeDone" />

      <!-- Custom: each part set alone. Each change restarts the eWeLink app where it changes something of its -->
      <div v-if="custom" class="parts">
        <form @submit.prevent="saveCustom">
          <h3 class="screenh">Home app</h3>
          <p class="sub">The app the eWeLink app shows after a start and on Home and Back, as chosen on the panel under
            its settings.</p>
          <div class="row">
            <label>Home app
              <select v-model="draft.home" :disabled="!android || cBusy" @change="edit">
                <option v-for="a in apps" :key="a.package" :value="a.package">{{ a.label }}{{ a.package === EWELINK ? ' (eWeLink, the default)' : '' }}</option>
              </select>
            </label>
          </div>
          <h3 class="screenh">The eWeLink app's start screen</h3>
          <p class="sub">After a start the eWeLink app shows its own screen for a moment, before it brings the Home app
            up. In OHpanel's look it is black with the logo where OHpanel's own screen has it, so the change is hardly
            seen.</p>
          <div class="ss">
            <img class="ss-preview" :src="PREVIEW" alt="The start screen in OHpanel's look" width="120" height="120">
            <div class="ss-side">
              <label class="check"><input v-model="draft.startScreen" type="checkbox" role="switch"
                :disabled="!android || cBusy" @change="edit"> In OHpanel's look</label>
              <div class="stats">
                <div class="stat">
                  <b><DotText v-if="android" :state="ssState.dot" :text="ssState.text" /><template v-else>–</template></b>
                  <span>State</span>
                </div>
              </div>
              <p class="sub">With it the eWeLink app's layout is its empty one (layout12) and the image is not blurred:
                OHpanel sets both again at its start, should they be changed in eWeLink. Switched off, the layout from
                before comes back.</p>
            </div>
          </div>
          <h3 class="screenh">Back button</h3>
          <p class="sub">The panel has no keys. One back button at a time, never two. OHpanel's shows at the screen's
            left edge while another app is in front, never over OHpanel itself: a tap goes back, a long press brings
            OHpanel up. The eWeLink app's (❯) is there always, also over OHpanel: Back, and Home on a long press.
            Switched on in the eWeLink app while another is chosen here, OHpanel switches it off again.</p>
          <div class="radios" role="radiogroup" aria-label="Back button">
            <label v-for="o in ([['ohpanel', 'OHpanel\'s'], ['ewelink', 'The eWeLink app\'s'], ['none', 'None']] as const)" :key="o[0]" class="check">
              <input v-model="draft.back" type="radio" name="back" :value="o[0]" :disabled="!android || cBusy" @change="edit"> {{ o[1] }}
            </label>
          </div>
          <div v-if="backState" class="bb-state"><DotText :state="backState.dot" :text="backState.text" /></div>
          <div class="actions save">
            <button class="b" type="submit" :disabled="!android || cBusy || !dirty">Save</button>
            <button v-if="dirty" class="b sec" type="button" :disabled="cBusy" @click="discard">Discard</button>
            <span class="msg" :class="cMsg.cls">{{ cMsg.text }}</span>
          </div>
          <p class="sub note">Save sets all three at once. The eWeLink app restarts where something of its changes:
            Zigbee, Matter{{ relays ? ' and the relay rules' : '' }} pause for a few seconds.</p>
        </form>
      </div>
    </div>

    <div class="card">
      <h2>Apps<DocLink path="docs/install-nspanel-pro.md#other-apps" /></h2>
      <p class="sub">The apps on the panel that can be started. Start (or Open, while it runs) brings one to the front on the panel's screen, Stop ends
        it (it starts again only when started, not at boot either). Not offered for OHpanel itself, the panel's own
        tool (测试工具) and Termux:Boot, which starts SSH and the MQTT broker at boot.</p>
      <div class="stats apps">
        <div v-for="a in shownApps" :key="a.component" class="stat app">
          <span class="who">
            <img :src="`/api/v1/android/icon/${a.package}.png?v=${a.version ?? ''}`" alt="" loading="lazy">
            <span>{{ a.label }}<em v-if="a.package === android?.home_app" class="tag">home app</em><small>{{ a.package }}{{ a.version ? ` · ${a.version}` : '' }}{{ a.system ? ' · system' : '' }}</small></span>
          </span>
          <b>
            <DotText :state="a.foreground ? 'ok' : a.running ? 'ok' : ''"
              :text="a.foreground ? 'in front' : a.running ? 'running' : 'not running'" />
            <button v-if="a.removable" class="b sec" type="button" :disabled="starting !== null"
              @click="uninstall(a.package, a.label)">Uninstall</button>
            <button v-if="!a.no_stop" class="b sec" type="button" :disabled="starting !== null || !a.running"
              @click="stop(a.package, a.label, a.stop_warning)">Stop</button>
            <button class="b sec" type="button" :disabled="starting !== null || a.foreground"
              @click="launch(a.package, a.label, a.running)">{{ starting === a.package ? '…' : a.running ? 'Open' : 'Start' }}</button>
          </b>
        </div>
        <div v-if="!android" class="stat"><b>–</b><span>Apps</span></div>
      </div>
      <!-- a view, not a setting: where the list goes on, as the ESP32 page's "+ Add a page" -->
      <button v-if="hiddenCount" class="more" type="button" :aria-expanded="allApps" @click="allApps = !allApps">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="allApps ? 'M7.41,15.41L12,10.83L16.59,15.41L18,14L12,8L6,14L7.41,15.41Z' : 'M8.59,16.58L13.17,12L8.59,7.41L10,6L16,12L10,18L8.59,16.58Z'" /></svg>
        {{ allApps ? 'Hide the system apps' : `${hiddenCount} more: the firmware's system apps` }}
      </button>
      <span class="msg" :class="appMsg.cls">{{ appMsg.text }}</span>
      <InstallApp @installed="reload" />
    </div>

    <div class="card">
      <h2>ADB<DocLink path="docs/nspanel-pro-gen2.md#adb" /></h2>
      <p class="sub">Android's debugging over the network, for installing apps and a shell. This firmware asks for no
        authorization: while it is on, anyone in the network has a root shell on the panel. It is off unless switched
        on here, and set so again at every start: on, it is there after a restart too; off, it also ends Android's
        wireless debugging (Developer options).</p>
      <form @submit.prevent="savePort">
        <label class="check">
          <input type="checkbox" :checked="adb?.wanted ?? false" :disabled="!adb || busy" @change="toggle">
          ADB over the network
        </label>
        <div class="row">
          <label>Port<input v-model="port" type="number" min="1024" max="65535" placeholder="5555"
            @input="portTouched = true"></label>
        </div>
        <div class="actions"><button class="b" type="submit" :disabled="busy">Save</button><span class="msg" :class="msg.cls">{{ msg.text }}</span></div>
        <div class="stats">
          <div class="stat">
            <b><DotText v-if="adb" :state="adb.network ? 'ok' : ''" :text="adb.network ? 'on' : 'off'" /><template v-else>–</template></b>
            <span>State</span>
          </div>
          <div v-if="adb?.tcp_port" class="stat"><b><code>adb connect {{ withHost('{host}') }}:{{ adb.tcp_port }}</code></b><span>Connect</span></div>
          <div v-if="adb?.wireless" class="stat">
            <b><DotText state="ok" text="on" /><code v-if="adb.wireless_port"> adb connect {{ withHost('{host}') }}:{{ adb.wireless_port }}</code></b>
            <span>Wireless debugging</span>
          </div>
        </div>
      </form>
    </div>

    <RelayModesCard />
  </section>
</template>

<style scoped>
section { display: grid; gap: 1rem }
form .stats { margin-top: .25rem }
.apps { margin: .5rem 0 0 }
.more { display: flex; align-items: center; gap: .3rem; margin: .4rem 0 .2rem; padding: .3rem 0; background: none;
  border: none; color: var(--theme); font: 600 13px inherit; font-family: inherit; cursor: pointer }
.more svg { width: 1.1rem; height: 1.1rem; fill: currentColor }
.app { align-items: center }
.app .who { display: flex; align-items: center; gap: .75rem; min-width: 0; flex: 1 }
.app .who span { order: 0; flex: 1 }
.app .who img { width: 2rem; height: 2rem; flex: none }
.app .who small { display: block; color: var(--dim); font-size: 12px; overflow-wrap: anywhere }
.app b { display: flex; align-items: center; gap: .75rem; justify-content: flex-end; flex-wrap: wrap }
.tag { font-style: normal; font-size: 11px; margin-left: .5rem; padding: 0 .4rem; border-radius: .6rem;
  color: var(--theme); border: 1px solid var(--theme) }
.ss { display: flex; gap: 1rem; align-items: flex-start; margin-top: .5rem }
.ss-preview { width: 120px; height: 120px; border-radius: .6rem; border: 1px solid var(--line); flex: none; background: #000 }
.ss-side { flex: 1; min-width: 0 }
.ss-side .stats { margin: .2rem 0 .4rem }
@media (max-width: 520px) { .ss { flex-direction: column } }
.screenh { margin: 1.1rem 0 .2rem; font-size: 14px }
.parts { margin-top: .9rem; padding-top: .3rem; border-top: 1px solid var(--line) }
.parts .sub { margin: .1rem 0 .6rem }
.parts form { display: block }
.parts .row { margin-bottom: .2rem }
.save { margin-top: 1rem }
.parts .note { margin: .5rem 0 0 }
.modes { display: grid; grid-template-columns: 1fr 1fr 1fr; gap: .6rem; margin: .2rem 0 .4rem }
@media (max-width: 720px) { .modes { grid-template-columns: 1fr } }
.mode { text-align: left; font: inherit; color: inherit; cursor: pointer; padding: .7rem .85rem; border-radius: .7rem;
  border: 1px solid var(--line); background: none }
.mode:hover:not(:disabled) { border-color: var(--theme) }
.mode.on { border-color: var(--theme); box-shadow: inset 0 0 0 1px var(--theme) }
.mode b { display: block; font-weight: 600; font-size: 14px }
.mode.on b { color: var(--theme) }
.mode small { display: block; color: var(--dim); font-size: 12px; margin-top: .15rem }
.radios .check { margin: 0 }
.bb-state { font-size: 14px; color: var(--dim); margin-bottom: .2rem }
.bb-state :deep(.dot) { display: inline-block; margin-right: .4rem; vertical-align: .05em }
</style>
