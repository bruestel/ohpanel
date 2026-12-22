<script setup lang="ts">
import DocLink from '@/components/DocLink.vue'
import { updating } from '@/transfer'
import { computed, watch } from 'vue'
import { daysLeft, fmtDay, useInfo, useServices, useTls, withHost } from '@/api'
import { dash, fmtMb, fmtTime, fmtUptime, sortV6 } from '@/format'
import { sample } from '@/sparks'
import DotText from '@/components/DotText.vue'
import LiveStat from '@/components/LiveStat.vue'
import SignalBars from '@/components/SignalBars.vue'
import RelaysCard from '@/components/RelaysCard.vue'
import SensorsCard from '@/components/SensorsCard.vue'

/* The ESP32 page's Status, its rows and how it writes them: device, network,
   and here the relays (when the panel has them), security and the services beside OHpanel.
   Fetched every 2 s while it is open. */
const { info, error } = useInfo(2000)
const { services } = useServices(5000)

// each answer adds a point to the live rows (CPU and free RAM)
watch(info, (i) => {
  if (!i) return
  if (i.cpu.load_pct != null) sample('cpu', i.cpu.load_pct)
  sample('ram', i.memory.available)
})

// as the ESP32 page's: not set up (no dot), online, offline with why
const ohState = computed(() => {
  const o = info.value?.openhab
  if (!o?.url) return { dot: '' as const, text: 'not set up' }
  return o.connected ? { dot: 'ok' as const, text: 'online' } : { dot: 'err' as const, text: 'offline' + (o.last_error ? ': ' + o.last_error : '') }
})

// as the ESP32's: how many of the subscribed items have a state yet, and how often the stream had to reconnect
const ohItems = computed(() => {
  const o = info.value?.openhab
  if (!o?.url) return '–'
  return o.received + ' of ' + o.subscribed + ' received' + (o.reconnects ? ' · ' + o.reconnects + ' reconnects' : '')
})

// how the panel talks to openHAB: the HTTP version, and over https the TLS version
const ohProtocol = computed(() => {
  const o = info.value?.openhab
  if (!o?.http) return ''
  return o.http + (o.tls?.protocol ? ' over ' + o.tls.protocol.replace('TLSv', 'TLS ') : '')
})

const STATE_TEXT: Record<string, string> = { connected: 'connected', disconnected: 'disconnected' }

const cpu = computed(() => {
  const c = info.value?.cpu
  if (!c) return dash
  const head = (c.mhz ? c.mhz + ' MHz · ' : '') + c.cores + ' cores'
  return c.cores_pct.length ? head + ' · ' + c.cores_pct.map((l) => l.toFixed(0) + ' %').join(' / ') : head
})
const ram = computed(() => {
  const m = info.value?.memory
  return m ? `${fmtMb(m.available)} of ${fmtMb(m.total)}` : dash
})
const netHint = computed(() => {
  const n = info.value?.net
  if (!n) return ' '
  return n.channel ? 'Channel ' + n.channel + (n.frequency_mhz ? ` (${(n.frequency_mhz / 1000).toFixed(1)} GHz)` : '') : ' '
})
const ip = computed(() => {
  const n = info.value?.net
  return n?.ip ? n.ip + (n.prefix ? '/' + n.prefix : '') : dash
})
const v6 = computed(() => sortV6(info.value?.net.ipv6 ?? []))
const gateways = computed(() => {
  const n = info.value?.net
  return n ? [n.gateway, n.gateway6 && n.gateway6 + ' (IPv6 router)'].filter((x): x is string => !!x) : []
})
const timeServers = computed(() =>
  (info.value?.net.time_servers ?? []).map(
    (t) => t.server + ' (' + ({ configured: 'set under Device', default: 'default' }[t.source] ?? t.source) + ')',
  ),
)
// the certificates from /api/v1/tls, as the page opens (they change seldom), as the ESP32 page has them
const { tls } = useTls()
const ca = computed(() => tls.value?.ca ?? null)
const srv = computed(() => tls.value?.server ?? null)
const srvDays = computed(() => (srv.value ? daysLeft(srv.value.valid_to) : 0))
const caText = computed(() => {
  const c = ca.value
  if (!c) return tls.value ? 'none yet' : dash
  const name = c.subject.replace(/^CN=/, '').replace(/,O=.*/, '')
  const fp = c.fingerprint
  return `${name} · ${c.own ? 'your own' : 'made by this panel'} · until ${fmtDay(c.valid_to)} · ${fp.slice(0, 5)} … ${fp.slice(-5)}`
})

// the Security card, as the ESP32 page's
const secure = location.protocol === 'https:'
const httpsUrl = computed(() => `https://${location.hostname}:${info.value?.https.port ?? 8443}${location.pathname}${location.hash}`)
// over the network: on a TCP port or by wireless debugging
const adbOpen = computed(() => {
  const list = services.value?.services
  if (!list) return null
  return list.some((s) => s.id.startsWith('adb') && s.running)
})
</script>

<template>
  <section>
    <p v-if="error && !updating" class="err-note">The panel does not answer: {{ error }}</p>

    <div class="card">
      <h2>Device</h2>
      <p class="sub">Running app and memory.</p>
      <div class="stats">
        <div class="stat"><b>{{ info ? `${info.version} (build ${info.version_code})` : dash }}</b><span>Version</span></div>
        <div class="stat"><b :title="info?.panel.uiid != null ? `eWeLink UIID ${info.panel.uiid}` : ''">{{ info?.panel.model ?? dash }}<small
          v-if="info?.panel.product_model" class="pm">{{ info.panel.product_model }}</small></b><span>Panel</span></div>
        <div class="stat"><b>{{ info?.system.firmware ?? dash }}</b><span>Panel firmware</span></div>
        <div class="stat"><b>{{ info?.system.ewelink ?? dash }}</b><span>eWeLink app</span></div>
        <div class="stat"><b>{{ info ? `${info.system.android} (API ${info.system.sdk})` : dash }}</b><span>Android</span></div>
        <div class="stat"><b>{{ info ? fmtUptime(info.uptime_s) : dash }}</b><span>Uptime</span></div>
        <div class="stat"><b>{{ info ? fmtUptime(info.app_uptime_s) : dash }}</b><span>App running for</span></div>
        <LiveStat label="CPU" :text="cpu" spark="cpu" />
        <LiveStat label="Free RAM" :text="ram" spark="ram" />
        <div class="stat"><b>{{ info ? fmtMb(info.memory.app_heap_used) + ' of ' + fmtMb(info.memory.app_heap_max) : dash }}</b><span>App memory</span></div>
        <div class="stat"><b>{{ !info ? dash : info.temperature_c != null ? info.temperature_c.toFixed(1) + ' °C' : 'no reading' }}</b><span>Temperature (SoC)</span></div>
      </div>
    </div>

    <RelaysCard />

    <SensorsCard />

    <div class="card">
      <h2>Network</h2>
      <p class="sub">{{ netHint }}</p>
      <div class="stats">
        <div class="stat">
          <b><DotText v-if="info" :state="info.net.state.startsWith('connected') ? 'ok' : 'err'" :text="STATE_TEXT[info.net.state] ?? info.net.state" /><template v-else>{{ dash }}</template></b>
          <span>State</span>
        </div>
        <div class="stat"><b>{{ info?.net.ssid || dash }}</b><span>WiFi</span></div>
        <div class="stat"><b>{{ ip }}</b><span>IP address</span></div>
        <div v-if="v6.length" class="stat"><b><template v-for="(a, i) in v6" :key="a"><br v-if="i">{{ a }}</template></b><span>IPv6 addresses</span></div>
        <div v-if="gateways.length" class="stat"><b><template v-for="(g, i) in gateways" :key="g"><br v-if="i">{{ g }}</template></b><span>Gateway</span></div>
        <div v-if="info?.net.dns.length" class="stat"><b><template v-for="(d, i) in info.net.dns" :key="d"><br v-if="i">{{ d }}</template></b><span>DNS servers</span></div>
        <div v-if="timeServers.length" class="stat"><b><template v-for="(t, i) in timeServers" :key="t"><br v-if="i">{{ t }}</template></b><span>Time servers</span></div>
        <div class="stat"><b><SignalBars :rssi="info?.net.rssi ?? null" /></b><span>Signal</span></div>
        <div class="stat"><b>{{ info ? fmtTime(info.time.epoch_ms, info.time.tz_name) : dash }}</b><span>Time</span></div>
      </div>
    </div>

    <div class="card">
      <h2>Security<DocLink path="docs/install-nspanel.md#a-server-certificate-of-your-own" /></h2>
      <p class="sub">How this page and the panel are protected; changed under <RouterLink to="/security">Security</RouterLink>.</p>
      <div class="stats">
        <div class="stat">
          <b><DotText :state="secure ? 'ok' : 'warn'" :text="secure ? 'encrypted (https)' : 'not encrypted (http)'" /><template
            v-if="!secure && info?.https.running"> · <a :href="httpsUrl">Use https</a></template></b>
          <span>This connection</span>
        </div>
        <div class="stat">
          <b><DotText v-if="info" :state="info.https.running ? 'ok' : 'warn'"
            :text="info.https.running ? `running on port ${info.https.port}` : 'not running'" /><template v-else>{{ dash }}</template></b>
          <span>HTTPS server</span>
        </div>
        <div class="stat"><b>{{ info ? (info.https.force ? 'redirected to https' : `open as well, on port ${info.https.http_port}`) : dash }}</b><span>Plain http</span></div>
        <div class="stat">
          <b><DotText v-if="srv" :state="srvDays < 0 ? 'err' : srvDays < 30 ? 'warn' : 'ok'"
            :text="`${srvDays < 0 ? 'expired' : 'until'} ${fmtDay(srv.valid_to)} · ${srv.own ? 'your own' : 'made by this panel'}`" /><template
            v-else>{{ tls ? 'none yet' : dash }}</template></b>
          <span>Server certificate</span>
        </div>
        <div v-if="srv?.names.length" class="stat">
          <b style="overflow-wrap:anywhere"><template v-for="(n, i) in srv.names" :key="n"><br v-if="i">{{ n }}</template></b>
          <span>Valid for</span>
        </div>
        <div class="stat">
          <b :title="ca ? `SHA-256 ${ca.fingerprint}` : ''">{{ caText }}</b>
          <span>Certificate authority</span>
        </div>
        <div class="stat">
          <b><DotText v-if="info" :state="info.auth.enabled ? 'ok' : 'warn'"
            :text="info.auth.enabled ? `on (user ${info.auth.user})` : 'off: anyone in the network can change the panel'" /><template v-else>{{ dash }}</template></b>
          <span>Password protection</span>
        </div>
        <div class="stat">
          <b><DotText v-if="adbOpen !== null" :state="adbOpen ? 'warn' : 'ok'"
            :text="adbOpen ? 'on: a root shell for anyone in the network' : 'off'" /><template v-else>{{ dash }}</template></b>
          <span>ADB</span>
        </div>
      </div>
    </div>

    <div class="card">
      <h2>openHAB<DocLink path="docs/install-nspanel-pro.md#4-connect-openhab" /></h2>
      <p class="sub">The openHAB the panel works with (set under Settings → openHAB), its event stream and items.</p>
      <div class="stats">
        <div class="stat"><b><DotText v-if="info" :state="ohState.dot" :text="ohState.text" /><template v-else>{{ dash }}</template></b><span>State</span></div>
        <div class="stat"><b>{{ info?.openhab.url || dash }}</b><span>Address</span></div>
        <div class="stat"><b>{{ info ? ohItems : dash }}</b><span>Items</span></div>
        <div v-if="info?.openhab.version" class="stat"><b>{{ info.openhab.version }}</b><span>Version</span></div>
        <div v-if="ohProtocol" class="stat"><b>{{ ohProtocol }}</b><span>Protocol</span></div>
      </div>
    </div>

    <div class="card">
      <h2>Services</h2>
      <p class="sub">What runs on the panel beside OHpanel, as far as this panel has it. ADB is switched under Settings → Android.</p>
      <div class="stats">
        <template v-if="services">
          <div v-for="s in services.services" :key="s.id" class="stat svc">
            <b>
              <DotText :state="s.running ? 'ok' : ''" :text="s.running ? 'running' : 'off'" />
              <a v-if="s.running && s.url" class="open" :href="withHost(s.url)" target="_blank" rel="noopener">Open</a>
            </b>
            <span>{{ s.name }}<small>{{ [s.port ? `port ${s.port}${s.local_only ? ', panel only' : ''}` : '', s.by].filter(Boolean).join(' · ') }}</small>
              <!-- how to connect (ADB), a line of its own -->
              <code v-if="s.running && s.hint" class="hint">{{ withHost(s.hint) }}</code></span>
          </div>
        </template>
        <div v-else class="stat"><b>{{ dash }}</b><span>Services</span></div>
      </div>
    </div>

  </section>
</template>

<style scoped>
section { display: grid; gap: 1rem }
.svc span small { display: block; color: var(--dim); font-size: 12px }
.svc span .hint { display: block; margin-top: .15rem; font-size: 12px; color: var(--fg) }
.svc b { display: flex; align-items: center; gap: .75rem; justify-content: flex-end; flex-wrap: wrap }
.svc .open { color: var(--theme); font-weight: 600; text-decoration: none }
.svc .open::after { content: ' ↗' }
.pm { display: block; color: var(--dim); font-size: 12px; font-weight: 400 }
</style>
