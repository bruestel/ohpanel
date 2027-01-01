<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { apiUrl, getApi, postJson } from '@/api'
import ItemField from '@/components/ItemField.vue'
import WakeModelDialog from '@/components/WakeModelDialog.vue'
import WakeTraining from '@/components/WakeTraining.vue'

/* Settings → Voice: the voice assistant (VoiceAssistant.kt) -- the NSPanel Pro's own, the ESP32 has none. Its
   provider (VoiceProvider.kt; so far one: ohpanel-voice, one's own voice server -- speech recognition, the model,
   openHAB, speech), the connection and pairing, the answer's volume, the wake word, the timers' sound, the glow. The
   voice, character and room are the voice server's (its Settings → Panels). */
interface Config { provider: string; server: string; room: string; volume: number; context: string; voice: string; speaker: string; voices: string; persona: string; server_ca: string; server_ca_sha256?: string; server_ca_subject?: string; tls_verify: string;
  wake_word: string; wake_word_effective?: string; wake_sensitivity: string; glow_effect: string; glow_color: string; glow_state_colors: boolean; glow_darken: string; glow_thinking_color: string; glow_speaking_color: string
  timer_sound: string; timer_volume: number; timer_rising: boolean; show_text: boolean; show_transcript: boolean; say_item: string; show_status: boolean; heard_tone: string; wait_tone: string; tone_volume: number; timer_ring_max: number }
interface WakeModel { id: string; wake_word: string; cutoff: number; built_in: boolean }
interface Detection { at: number; word: string; score: number; cutoff: number; outcome?: string; text?: string }
interface WakeState { model: string; last_word?: string; listening: boolean; detections: number; last_detection: number; peak: number; error?: string; history?: Detection[] }
interface Provider { id: string; title: string }
const OWN = 'ohpanel-voice'
interface Health { ok: boolean; model?: string; items?: number; error?: string; untrusted?: boolean; token?: string }

const providers = ref<Provider[]>([])
const wakeModels = ref<WakeModel[]>([])
// the wake words chosen (stored as a comma list), several at once
const MAX_WORDS = 3
const WORD_NOTES: Record<string, string> = {
  hey_openhab: 'English speakers; misses about one in five at Normal',
}
// (a model no longer there not among them: saved, the list is what the panel has)
const words = computed(() => (draft.value?.wake_word ?? '').split(',').map((w) => w.trim())
  .filter((w) => w && wakeModels.value.some((m) => m.id === w)))
function toggleWord(id: string) {
  if (!draft.value) return
  const w = words.value
  draft.value.wake_word = (w.includes(id) ? w.filter((x) => x !== id) : [...w, id].slice(0, MAX_WORDS)).join(',')
}
const wake = ref<WakeState | null>(null)
let wakePoll = 0
// what the wake word listening does, every second while the page is open
async function followWake() {
  clearTimeout(wakePoll)
  try { wake.value = await getApi<WakeState>('/api/v1/voice/wake/state') } catch { /* next time */ }
  wakePoll = window.setTimeout(followWake, 1000)
}
onMounted(followWake)
/* The last detections (WakeWord.kt, kept across restarts): what came of each -- nothing said or nothing understood
   after the word is most likely a false wake */
const OUTCOMES: Record<string, string> = {
  nothing: 'nothing said',
  not_understood: 'nothing understood',
  cancelled: 'listening given up',
  busy: 'assistant busy',
  not_set_up: 'no voice server set up',
  mic_busy: 'microphone busy',
  mic_failed: 'microphone failed',
  unreachable: 'voice server not reachable',
  failed: 'failed',
  unknown: 'not known (the app restarted)',
}
const FALSE_LIKELY = ['nothing', 'not_understood']
const showHistory = ref(false)
const cutoffs = computed(() => wakeModels.value.filter((m) => words.value.includes(m.id))
  .map((m) => m.wake_word + ' ' + wakeCutoff(m.cutoff, draft.value?.wake_sensitivity ?? 'normal').toFixed(2)).join(', '))
// the cutoff at a sensitivity, as WakeWord.cutoff() does it
function wakeCutoff(c: number, sens: string) {
  if (sens === 'low') return c + (1 - c) / 2
  if (sens === 'high') return Math.max(0.5, c - Math.max(0.05, (1 - c) * 2))
  return c
}
const history = computed(() => wake.value?.history ?? [])
function when(ms: number) {
  const d = new Date(ms)
  const time = d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })
  return d.toDateString() === new Date().toDateString() ? time : d.toLocaleDateString([], { day: '2-digit', month: '2-digit' }) + ' ' + time
}
const saved = ref<Config | null>(null)
const draft = ref<Config | null>(null)
const msg = ref({ text: '', cls: '' })
function discardConnection() {
  if (!draft.value || !saved.value) return
  for (const k of CONNECTION) (draft.value as Record<string, unknown>)[k] = saved.value[k]
}
const busy = ref(false)
const health = ref<Health | null>(null)
/* Pairing (VoiceToken.kt): a request the voice server's web interface approves -- the code shown here, the panel
   waiting for it (10 minutes); followed every second while it waits */
interface Pairing { token: string; code?: string; left?: number }
const pairing = ref<Pairing | null>(null)
const pairBusy = ref(false)
const pairError = ref('')
let pairPoll = 0
const token = computed(() => pairing.value?.token ?? health.value?.token ?? 'none')
async function followPairing() {
  clearTimeout(pairPoll)
  const was = pairing.value?.token
  try { pairing.value = await getApi<Pairing>('/api/v1/voice/register') } catch { /* next time */ }
  if (pairing.value?.token === 'pending') pairPoll = window.setTimeout(followPairing, 1000)
  else if (was === 'pending' && pairing.value?.token === 'ok') check()
}
async function pair() {
  pairBusy.value = true
  pairError.value = ''
  try {
    pairing.value = await postJson<Pairing>('/api/v1/voice/register', {})
    if (pairing.value.token === 'pending') followPairing()
    else if (pairing.value.token === 'ok') check()
  } catch (e) {
    pairError.value = String((e as Error).message ?? e)
  } finally {
    pairBusy.value = false
  }
}
async function cancelPairing() {
  clearTimeout(pairPoll)
  const r = await fetch(apiUrl('/api/v1/voice/register'), { method: 'DELETE' }).catch(() => null)
  pairing.value = r?.ok ? await r.json() : { token: 'none' }
}
function mmss(s: number) { return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}` }
// the voice server's settings page, where this panel's voice, character and room are set (Settings → Panels)
const serverUi = computed(() => (saved.value?.server ?? '').replace(/\/+$/, '') + '/#settings')
// the provider chosen and set up as saved: the panel listens (the wake word, this page)
const ready = computed(() => !!saved.value?.provider && (saved.value.provider !== OWN || !!saved.value.server))

/* Saving: each card with its own Save, as the other settings pages (a card's changes only: another card's stay
   unsaved). The connection -- provider, address, its certificate -- with "Connect". */
type Key = keyof Config
const CONNECTION: Key[] = ['provider', 'server', 'tls_verify', 'server_ca']
const CARD: Record<string, Key[]> = {
  answers: ['volume', 'show_text', 'show_transcript', 'say_item', 'show_status', 'heard_tone', 'wait_tone', 'tone_volume'],
  wake: ['wake_word', 'wake_sensitivity'],
  timers: ['timer_sound', 'timer_volume', 'timer_rising', 'timer_ring_max'],
  screen: ['glow_effect', 'glow_color', 'glow_state_colors', 'glow_darken', 'glow_thinking_color', 'glow_speaking_color'],
}
const same = (a: unknown, b: unknown) => String(a ?? '').trim().toLowerCase() === String(b ?? '').trim().toLowerCase()
const connDirty = computed(() => !!draft.value && !!saved.value && CONNECTION.some((k) => !same(draft.value![k], saved.value![k])))
const dirty = (card: string) => !!draft.value && !!saved.value && CARD[card].some((k) => !same(draft.value![k], saved.value![k]))
const status = ref<Record<string, { text: string; cls: string }>>({})
const savingCard = ref('')
/* [keys] from the draft, the rest as saved: stored; the draft keeps what else is changed */
async function store(keys: Key[]): Promise<Config> {
  const sent = { ...saved.value! }
  for (const k of keys) (sent as Record<string, unknown>)[k] = draft.value![k]
  const got = await postJson<Config>('/api/v1/voice/config', sent)
  saved.value = got
  for (const k of keys) (draft.value as Record<string, unknown>)[k] = got[k]
  return got
}
async function saveCard(card: string) {
  if (!draft.value || !saved.value) return
  savingCard.value = card
  status.value[card] = { text: '', cls: '' }
  try {
    await store(CARD[card])
    status.value[card] = { text: 'Saved.', cls: 'ok' }
  } catch (e) {
    status.value[card] = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    savingCard.value = ''
  }
}
function discardCard(card: string) {
  if (!draft.value || !saved.value) return
  for (const k of CARD[card]) (draft.value as Record<string, unknown>)[k] = saved.value[k]
  status.value[card] = { text: '', cls: '' }
  if (card === 'wake') gone()
}
/* a wake word chosen that is no longer there (removed, one's own deleted): the words the panel listens for in its
   place (the default when none is left), to be saved */
function gone() {
  const s = saved.value, d = draft.value
  if (!s || !d || s.wake_word_effective === undefined || s.wake_word_effective === s.wake_word) return
  const missing = s.wake_word.split(',').map((w) => w.trim()).filter((w) => w && !wakeModels.value.some((m) => m.id === w))
  if (!missing.length) return
  d.wake_word = s.wake_word_effective
  status.value.wake = { text: `${missing.join(', ')} is no longer on the panel: it listens for ` +
    (wakeModels.value.filter((m) => words.value.includes(m.id)).map((m) => m.wake_word).join(', ') || 'nothing') + ' instead. Save to keep it so.', cls: 'warn' }
}
// a change after "Saved.": the note goes
watch(draft, () => { for (const c of Object.keys(CARD)) if (dirty(c) && status.value[c]?.cls === 'ok') status.value[c] = { text: '', cls: '' } }, { deep: true })

// ---- wake words of one's own (WakeWord.addOwn): its .json and .tflite as ESPHome's microWakeWord has them
const ownMsg = ref({ text: '', cls: '' })
const deleting = ref('')   // asked once: "Delete?" again deletes
const wakeDlg = ref<InstanceType<typeof WakeModelDialog> | null>(null)
function ownAdded(models: WakeModel[], id: string) {
  wakeModels.value = models
  const m = models.find((x) => x.id === id)
  ownMsg.value = { text: `“${m?.wake_word ?? id}” added: switch it on above and save.`, cls: 'ok' }
}
async function deleteOwn(id: string) {
  if (deleting.value !== id) { deleting.value = id; return }
  deleting.value = ''
  const r = await fetch(apiUrl('/api/v1/voice/wake/models/' + encodeURIComponent(id)), { method: 'DELETE' }).catch(() => null)
  const data = await r?.json().catch(() => null)
  if (!r?.ok) { ownMsg.value = { text: data?.error ?? 'Could not be deleted.', cls: 'err' }; return }
  wakeModels.value = data
  // chosen, it is no longer: as the panel has it now
  const cfg = await getApi<Config>('/api/v1/voice/config').catch(() => null)
  if (cfg && saved.value && draft.value) {
    saved.value.wake_word = cfg.wake_word
    // (the only one chosen: the default the panel put in its place)
    draft.value.wake_word = words.value.filter((w) => w !== id).join(',') || cfg.wake_word
  }
  ownMsg.value = { text: 'Deleted.', cls: 'ok' }
}
const ownModels = computed(() => wakeModels.value.filter((m) => !m.built_in))

// ---- the timers' sound (VoiceTimers.kt, TimerSounds.kt)
const timerSounds = ref<{ id: string; name: string }[]>([])
const timerMsg = ref({ text: '', cls: '' })
async function previewTimer() {
  if (!draft.value) return
  try {
    await postJson('/api/v1/voice/timer-sounds/preview', { sound: draft.value.timer_sound, volume: draft.value.timer_volume })
    timerMsg.value = { text: 'Played on the panel.', cls: 'ok' }
  } catch (e) {
    timerMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}

const loadError = ref('')
async function load() {
  timerSounds.value = await getApi<{ id: string; name: string }[]>('/api/v1/voice/timer-sounds').catch(() => [])
  providers.value = await getApi<Provider[]>('/api/v1/voice/providers').catch(() => [])
  wakeModels.value = await getApi<WakeModel[]>('/api/v1/voice/wake/models').catch(() => [])
  try {
    saved.value = await getApi<Config>('/api/v1/voice/config')
    loadError.value = ''
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : String(e)
    return
  }
  draft.value = { ...saved.value }
  gone()
  check()
}
async function check() {
  health.value = null
  if (!ready.value) return
  health.value = await getApi<Health>('/api/v1/voice/health').catch((e) => ({ ok: false, error: String(e.message ?? e) }))
  followPairing()
}
onMounted(load)

/* Connect: the connection saved (the cards' changes stay unsaved), then checked */
async function save() {
  if (!draft.value) return
  busy.value = true
  try {
    const changed = draft.value.server.trim() !== saved.value?.server || draft.value.provider !== saved.value?.provider ||
      draft.value.server_ca !== saved.value?.server_ca
    const got = await store(CONNECTION)
    msg.value = ready.value ? { text: 'Saved: the voice assistant is ready.', cls: 'ok' }
      : { text: got.provider ? 'Saved, but not set up yet: the voice server\'s address is missing.' : 'Saved: the voice assistant is off.', cls: got.provider ? 'err' : 'ok' }
    if (changed) check()
  } catch (e) {
    msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    busy.value = false
  }
}

// the sentence to listen to: one's own, kept in this browser (VoiceAssistant.SAMPLE when empty)
const SAMPLE = 'The living room light is on now.'
const sampleText = ref((() => { try { return localStorage.getItem('ohpanel.voice.sample') ?? SAMPLE } catch { return SAMPLE } })())
watch(sampleText, (t) => { try { localStorage.setItem('ohpanel.voice.sample', t) } catch { /* not kept */ } })
const previewMsg = ref({ text: '', cls: '' })
async function playTone(tone: string) {
  try { await postJson('/api/v1/voice/tone-preview', { tone, volume: draft.value?.tone_volume }) } catch (e) {
    previewMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}
async function preview() {
  if (!draft.value) return
  previewMsg.value = { text: 'The panel speaks…', cls: '' }
  try {
    const r = await postJson<{ voice: string }>('/api/v1/voice/preview', { text: sampleText.value })
    previewMsg.value = { text: 'Spoken on the panel' + (r.voice ? ' by ' + r.voice : '') + '.', cls: 'ok' }
  } catch (e) {
    previewMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}

// ---- https: pairing with the voice server's own CA (its fingerprint confirmed), the address switched to https
interface ServerCa { pem: string; sha256: string; subject: string; not_after: number }
const offered = ref<ServerCa | null>(null)
const pairMsg = ref({ text: '', cls: '' })
async function showCa() {
  if (!saved.value) return
  pairMsg.value = { text: 'Reading its certificate…', cls: '' }
  try {
    offered.value = await postJson<ServerCa>('/api/v1/voice/server-ca', { server: saved.value.server })
    pairMsg.value = { text: '', cls: '' }
  } catch (e) {
    pairMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}
async function trustCa() {
  if (!draft.value || !offered.value) return
  draft.value.server_ca = offered.value.pem
  offered.value = null
  await save()
}
// the certificate authority set by hand: pasted, or a file (PEM, or DER made PEM here)
const pasting = ref(false)
async function importCa(ev: Event) {
  const file = (ev.target as HTMLInputElement).files?.[0]
  if (!file || !draft.value) return
  const bytes = new Uint8Array(await file.arrayBuffer())
  const text = new TextDecoder().decode(bytes)
  draft.value.server_ca = text.includes('BEGIN CERTIFICATE') ? text.trim()
    : '-----BEGIN CERTIFICATE-----\n' + (btoa(String.fromCharCode(...bytes)).match(/.{1,64}/g) ?? []).join('\n') + '\n-----END CERTIFICATE-----'
  ;(ev.target as HTMLInputElement).value = ''
}

// the voice server's own settings page: its https address
// the certificate check in a few words, for the folded section's title
const tlsSummary = computed(() => {
  const d = draft.value
  if (!d) return ''
  const how = { full: 'authority and name checked', chain: 'authority checked', none: 'not checked' }[d.tls_verify] ?? d.tls_verify
  return how + (d.tls_verify !== 'none' && d.server_ca ? ' · own authority' : '')
})
const serverPage = computed(() => {
  const s = saved.value?.server ?? ''
  try { return `${new URL(s).origin}/` } catch { return '' }
})

onBeforeUnmount(() => { clearTimeout(wakePoll); clearTimeout(pairPoll) })

// ---- the glow on the panel's screen while the assistant is busy (VoiceGlow.kt)
const GLOW_COLORS = [
  { color: '#E64A19', name: 'Orange' }, { color: '#2979FF', name: 'Blue' }, { color: '#00BFA5', name: 'Teal' },
  { color: '#7C4DFF', name: 'Violet' }, { color: '#FF4081', name: 'Pink' }, { color: '#FFFFFF', name: 'White' },
]
const GLOW_EFFECTS = [
  { id: 'bottom', name: 'Light from the bottom edge', hint: 'A soft light rising from the bottom edge, with the voice.' },
  { id: 'edges', name: 'Glow from the edges', hint: 'All four edges glow, with the voice.' },
  { id: 'rainbow', name: 'Rainbow edge', hint: 'The edges glow in the colors of the rainbow.' },
  { id: 'dots', name: 'Four dots', hint: 'Four dots at the bottom that bounce with the voice.' },
  { id: 'bars', name: 'Equalizer bars', hint: 'Bars at the bottom that move with the voice.' },
  { id: 'ripples', name: 'Ripples', hint: 'Rings spreading from the middle.' },
  { id: 'orb', name: 'Ball of light', hint: 'A ball of light in the middle of the screen.' },
  { id: 'aurora', name: 'Aurora', hint: 'Northern lights at the top of the screen.' },
  { id: 'genie', name: 'The genie', hint: 'A cloud of smoke with a face: listens, thinks, answers. Best with the Genie character.' },
]
const effectHint = computed(() => GLOW_EFFECTS.find((e) => e.id === draft.value?.glow_effect)?.hint ?? '')
type ColorKey = 'glow_color' | 'glow_thinking_color' | 'glow_speaking_color'
const sameColor = (a: unknown, b: string) => String(a ?? '').toUpperCase() === b.toUpperCase()
const colorSlots = computed<{ key: ColorKey; label: string }[]>(() =>
  draft.value?.glow_state_colors && draft.value.glow_effect !== 'genie'
    ? [{ key: 'glow_color', label: 'Listening' }, { key: 'glow_thinking_color', label: 'Thinking' }, { key: 'glow_speaking_color', label: 'Answering' }]
    : [{ key: 'glow_color', label: 'Color' }])
function setColor(key: ColorKey, c: string) { if (draft.value) draft.value[key] = c.toUpperCase() }
const glowMsg = ref({ text: '', cls: '' })
async function previewGlow() {
  if (!draft.value) return
  try {
    const d = draft.value
    await postJson('/api/v1/voice/glow/preview', { glow_effect: d.glow_effect, glow_color: d.glow_color,
      glow_state_colors: d.glow_state_colors, glow_darken: d.glow_darken,
      glow_thinking_color: d.glow_thinking_color, glow_speaking_color: d.glow_speaking_color })
    glowMsg.value = { text: 'Shown on the panel for a few seconds: listening, thinking, speaking.', cls: 'ok' }
  } catch (e) {
    glowMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}
const clock = (t: number) => new Date(t * 1000).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })
</script>

<template>
  <section>
    <div v-if="!draft && loadError" class="card">
      <h2>Voice assistant</h2>
      <div class="msg err">{{ loadError }}</div>
      <div class="actions"><button class="b sec" type="button" @click="load">Try again</button></div>
    </div>
    <form v-if="draft" class="cards" @submit.prevent="connDirty && save()">
      <div class="card">
        <h2>Voice assistant</h2>
        <p class="sub">The panel listens when it hears its wake word: what is said goes to the provider chosen, its
          answer is spoken by the panel, and when the answer asks back, the panel listens again. The NSPanel Pro's
          own.</p>
        <div class="fields">
        <label>Provider<select v-model="draft.provider">
          <option value="">Off</option>
          <option v-for="p in providers" :key="p.id" :value="p.id">{{ p.title }}</option>
        </select></label>
        <p v-if="draft.provider === OWN" class="hint">Speech recognition, the model, openHAB and speech on a machine of
          your own (ohpanel-voice).</p>
        <label v-if="draft.provider === OWN">Voice server<input v-model="draft.server" type="text" placeholder="https://voice.local:8443"
          autocomplete="off" spellcheck="false" autocapitalize="off"></label>
        <div v-if="connDirty" class="actions">
          <button class="b" type="submit" :disabled="busy">{{ draft.provider ? (draft.provider === saved?.provider ? 'Connect' : 'Use it') : 'Switch off' }}</button>
          <button class="b sec" type="button" :disabled="busy" @click="discardConnection">Discard</button>
          <span v-if="msg.cls === 'err' && msg.text" class="msg err">{{ msg.text }}</span>
          <span v-else class="hint">{{ draft.provider === OWN && !draft.server.trim() ? 'Enter the voice server\'s address.' : 'Not in use until then.' }}</span>
        </div>
        <p v-else-if="msg.text" class="msg" :class="msg.cls">{{ msg.text }}</p>
        <p v-if="health && draft.provider && draft.provider === saved?.provider" class="msg" :class="health.ok ? 'ok' : 'err'">{{ health.ok
          ? `Reachable: ${health.model}, ${health.items} items it can switch.`
          : `Not reachable from the panel: ${health.error}` }}</p>
        <template v-if="draft.provider === OWN && saved?.provider === OWN">
          <div v-if="token === 'pending' && pairing?.code" class="pair">
            <p>Approve this panel in the voice server's web interface (Settings → Panels), code</p>
            <p class="code">{{ pairing.code }}</p>
            <div class="actions">
              <button class="b sec" type="button" @click="cancelPairing">Cancel</button>
              <span class="hint">Waiting for it{{ pairing.left !== undefined ? ` – ${mmss(pairing.left)} left` : '' }}.</span>
            </div>
          </div>
          <div v-else-if="health?.ok && token !== 'ok'" class="pair">
            <p>{{ token === 'revoked' ? 'The voice server no longer knows this panel.'
              : token === 'rejected' ? 'The voice server rejected this panel.'
              : token === 'expired' ? 'Nobody approved the request in time.'
              : 'This panel is not paired with the voice server yet.' }}
              Pairing asks the voice server to let it in: approve it there with the code shown here.</p>
            <div class="actions">
              <button class="b" type="button" :disabled="pairBusy" @click="pair">{{ token === 'none' ? 'Pair' : 'Ask again' }}</button>
              <span v-if="pairError" class="msg err">{{ pairError }}</span>
            </div>
          </div>
          <div v-if="health?.untrusted && !offered" class="actions">
            <button class="b" type="button" @click="showCa">Pair with the voice server</button>
            <span class="hint">Its certificate comes from its own authority: confirm it once.</span>
          </div>
          <div v-if="offered" class="pair">
            <p>The voice server's certificate authority:</p>
            <p class="ca-name">{{ offered.subject }}</p>
            <p>SHA-256 fingerprint</p>
            <code class="fp">{{ offered.sha256 }}</code>
            <p class="hint">Compare it with the fingerprint under Certificates on the voice server's settings page. Trust it only when
              they are the same.</p>
            <div class="actions">
              <button class="b" type="button" @click="trustCa">They match: trust it</button>
              <button class="b sec" type="button" @click="offered = null">Cancel</button>
            </div>
          </div>
          <details class="more">
            <summary>Certificate: {{ tlsSummary }}</summary>
            <div class="tls">
            <label>Check its certificate<select v-model="draft.tls_verify">
              <option value="full">Its authority and its name (the address)</option>
              <option value="chain">Its authority only, not its name</option>
              <option value="none">Accept any certificate</option>
            </select></label>
            <p v-if="draft.tls_verify === 'none'" class="msg err">Encrypted, but not checked: anyone in your network could pose as the
              voice server and hear what is said.</p>
            <p v-else-if="draft.tls_verify === 'chain'" class="hint">For a certificate whose name does not match the address
              (another name, another IP): the authority is still checked.</p>
            <div v-if="draft.tls_verify !== 'none'" class="ca">
              <p class="hint">Trusted besides the usual authorities (Let's Encrypt and the like):</p>
              <p v-if="saved?.server_ca_sha256 && draft.server_ca === saved.server_ca">
                <span class="ca-name">{{ saved.server_ca_subject }}</span><br>
                <code class="fp small">SHA-256 {{ saved.server_ca_sha256 }}</code></p>
              <p v-else-if="draft.server_ca" class="hint">A certificate authority set here: used once you connect.</p>
              <p v-else class="hint">No authority of its own.</p>
              <div class="actions">
                <button class="b sec" type="button" :disabled="!saved?.server" @click="showCa">Read it from the server</button>
                <label class="b sec file">Import a file<input type="file" accept=".pem,.crt,.cer,.der" @change="importCa"></label>
                <button class="b sec" type="button" @click="pasting = !pasting">Paste</button>
                <button v-if="draft.server_ca" class="b sec" type="button" @click="draft.server_ca = ''">Remove</button>
                <span class="msg" :class="pairMsg.cls">{{ pairMsg.text }}</span>
              </div>
              <textarea v-if="pasting" v-model="draft.server_ca" rows="6" spellcheck="false"
                placeholder="-----BEGIN CERTIFICATE-----"></textarea>
              <p class="hint">Your own CA on the panels (Security) can go on the voice server too: then it is the same one.</p>
            </div>
            </div>
          </details>
          <p v-if="serverPage" class="hint"><a :href="serverPage" target="_blank" rel="noopener">The voice server's settings ↗</a>
            (items it may switch, rules, password, certificates, usage)</p>
        </template>
        </div>
      </div>

      <template v-if="draft.provider">
      <div class="card">
        <h2>Speech and text</h2>
        <p class="sub">How loud the panel speaks, and what it shows as text on its screen.</p>
        <div class="fields">
        <p v-if="draft.provider === OWN" class="hint">Voice, character and room are set on the voice server: its web
          interface, <a :href="serverUi" target="_blank" rel="noopener">Settings → Panels</a>.</p>
        <label>Volume of the voice<div class="slider"><input v-model.number="draft.volume" type="range" min="0" max="100"
          aria-label="Volume"><output>{{ draft.volume === 0 ? 'off' : draft.volume + ' %' }}</output></div></label>
        <div class="row">
          <label>Tone when understood<div class="tone"><select v-model="draft.heard_tone">
            <option value="short">Short</option>
            <option value="genie">Genie: a spell's sparkle</option>
            <option value="off">Off</option>
          </select><button class="b sec" type="button" :disabled="draft.heard_tone === 'off'" title="Play it on the panel"
            @click="playTone(draft.heard_tone)">▶</button></div></label>
          <label>Tone while waiting<div class="tone"><select v-model="draft.wait_tone">
            <option value="off">Off</option>
            <option value="quiet">Quiet tick</option>
            <option value="breath">Breathing lamp</option>
            <option value="sparkle">Sparkle</option>
            <option value="musicbox">Music box</option>
          </select><button class="b sec" type="button" :disabled="draft.wait_tone === 'off'" title="Play it on the panel"
            @click="playTone(draft.wait_tone)">▶</button></div></label>
        </div>
        <label>Volume of these tones<div class="slider"><input v-model.number="draft.tone_volume" type="range" min="0" max="100"
          aria-label="Volume of the tones"><output>{{ draft.tone_volume === 0 ? 'off' : draft.tone_volume + ' %' }}</output></div></label>
        <p class="hint">Understood: two short rising notes as soon as the server has the words, before its answer.
          Waiting: from 1.5 s on, until the answer comes.</p>
        <div class="listen">
          <label>Sentence to listen to<input v-model="sampleText" type="text" maxlength="300" :placeholder="SAMPLE"
            @keydown.enter.prevent="preview"></label>
          <button class="b sec" type="button" :disabled="!ready" @click="preview">▶ Listen</button>
        </div>
        <p class="msg listen-msg" :class="previewMsg.cls">{{ previewMsg.text }}</p>
        <label class="check"><input v-model="draft.show_status" type="checkbox"> Show what it is doing ("Listening …", "One moment …")</label>
        <label class="check"><input v-model="draft.show_transcript" type="checkbox"> Show what was understood</label>
        <label class="check"><input v-model="draft.show_text" type="checkbox"> Show the answers</label>
        <label>Speak what an item says<ItemField v-model="draft.say_item" types="String" placeholder="openHAB String item (optional)" /></label>
        <p class="hint">Whenever it holds a text, the panel says it in its voice, with the animation, then sets the item
          to NULL. E.g. a rule: <code>Panel_Say.postUpdate("The washing machine is done.")</code></p>
        <div class="actions">
          <button class="b" type="button" :disabled="!dirty('answers') || savingCard === 'answers'" @click="saveCard('answers')">Save</button>
          <button v-if="dirty('answers')" class="b sec" type="button" @click="discardCard('answers')">Discard</button>
          <span class="msg" :class="status.answers?.cls">{{ status.answers?.text }}</span>
        </div>
        </div>
      </div>

      <div class="card">
        <h2>Wake word</h2>
        <p class="sub">Heard on the panel alone: nothing leaves it until the word is said.</p>
        <div class="fields">
        <fieldset class="words">
          <legend>Wake words <span class="hint">({{ MAX_WORDS }} at most)</span></legend>
          <label v-for="m in wakeModels" :key="m.id" class="check">
            <input type="checkbox" :checked="words.includes(m.id)" :disabled="!words.includes(m.id) && words.length >= MAX_WORDS"
              @change="toggleWord(m.id)"> {{ m.wake_word }}{{ m.built_in ? '' : ' (your own)' }}
            <span v-if="WORD_NOTES[m.id]" class="hint">– {{ WORD_NOTES[m.id] }}</span>
          </label>
        </fieldset>
        <details class="more own">
          <summary>Wake words of your own ({{ ownModels.length }})</summary>
          <p class="hint">A microWakeWord model as ESPHome uses it, its .json and its .tflite: switched on above once it is
            here, as the built-in ones.</p>
          <div v-for="m in ownModels" :key="m.id" class="ownrow">
            <span class="name">{{ m.wake_word }} <span class="hint">{{ m.id }} · cutoff {{ m.cutoff.toFixed(2) }}</span></span>
            <button class="b sec" type="button" @click="deleteOwn(m.id)" @blur="deleting = ''">{{ deleting === m.id ? 'Really delete?' : 'Delete' }}</button>
          </div>
          <div class="actions">
            <button class="b sec" type="button" @click="wakeDlg?.open()">Add…</button>
            <span class="msg" :class="ownMsg.cls">{{ ownMsg.text }}</span>
          </div>
        </details>
        <label v-if="words.length" class="sens">How readily it wakes<select v-model="draft.wake_sensitivity">
          <option value="low">Reluctantly: only a clear word, fewest false wakes</option>
          <option value="normal">Normal (recommended)</option>
          <option value="high">Readily: also a mumbled word, more false wakes</option>
        </select></label>
        <p v-if="words.length" class="hint">Wakes when the model is surer than
          {{ cutoffs }}
          (0 to 1; the score in “Recent wakes” below).</p>
        <p class="hint">{{ words.length === 0 ? 'Off: the panel does not listen.'
          : 'The panel listens all the time.' + (words.length > 1 ? ' Each word adds its own false wakes.' : '') }}</p>
        <p v-if="wake?.model && wake.model === saved?.wake_word" class="msg" :class="wake.error ? 'err' : 'ok'">
          {{ wake.error ? 'Wake word: ' + wake.error : (wake.listening ? 'Listening for the wake word' : 'Wake word paused while the assistant has the microphone') }}
          · heard {{ wake.detections }}×{{ wake.last_detection ? ', last ' + (wake.last_word ? '“' + wake.last_word + '” ' : '') + 'at ' + clock(wake.last_detection) : '' }}
          <span v-if="wake.listening" class="lvl" title="how sure the model is (the last seconds' highest)"><i :style="{ width: (wake.peak * 100) + '%' }"></i></span>
        </p>
        <div v-if="history.length" class="history">
          <button class="link" type="button" :aria-expanded="showHistory" @click="showHistory = !showHistory">
            {{ showHistory ? '▾' : '▸' }} Recent wakes ({{ history.length }})
            <span v-if="history.filter((d) => FALSE_LIKELY.includes(d.outcome ?? '')).length" class="hint">
              · {{ history.filter((d) => FALSE_LIKELY.includes(d.outcome ?? '')).length }} probably false</span>
          </button>
          <template v-if="showHistory">
            <p class="hint">The last {{ history.length }}, newest first; kept across restarts. Nothing said or understood after the word:
              most likely a false wake. The score is how sure the model was; it wakes above the cutoff.</p>
            <div class="table">
              <table>
                <thead><tr><th>Time</th><th>Word</th><th>Score</th><th>What followed</th></tr></thead>
                <tbody>
                  <tr v-for="d in history" :key="d.at" :class="{ false: FALSE_LIKELY.includes(d.outcome ?? '') }">
                    <td class="num">{{ when(d.at) }}</td>
                    <td>{{ d.word }}</td>
                    <td class="num" :title="'cutoff ' + d.cutoff.toFixed(2)">{{ d.score.toFixed(2) }} <span class="dim">/ {{ d.cutoff.toFixed(2) }}</span></td>
                    <td>{{ d.outcome === 'heard' ? '“' + d.text + '”' : d.outcome ? OUTCOMES[d.outcome] ?? d.outcome : '…' }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </template>
        </div>
        <div class="actions">
          <button class="b" type="button" :disabled="!dirty('wake') || savingCard === 'wake'" @click="saveCard('wake')">Save</button>
          <button v-if="dirty('wake')" class="b sec" type="button" @click="discardCard('wake')">Discard</button>
          <span class="msg" :class="status.wake?.cls">{{ status.wake?.text }}</span>
        </div>
        </div>
      </div>

      <div v-if="draft.provider === OWN" class="card">
        <h2>Timers</h2>
        <p class="sub">“Set a timer for 10 minutes”: the panel counts down at the top and rings when it is due. Stop it
          on the screen, or say the wake word, then “stop”, “5 more minutes”, or nothing at all.</p>
        <div class="fields">
        <div class="row">
          <label>Sound<select v-model="draft.timer_sound">
            <option v-for="t in timerSounds" :key="t.id" :value="t.id">{{ t.name }}</option>
          </select></label>
          <label>Volume<div class="slider"><input v-model.number="draft.timer_volume" type="range" min="0" max="100"
            aria-label="Timer volume"><output>{{ draft.timer_volume === 0 ? 'off' : draft.timer_volume + ' %' }}</output></div></label>
        </div>
        <label class="check"><input v-model="draft.timer_rising" type="checkbox"> Start softly, louder each round</label>
        <label class="ringmax">Stop ringing after<select v-model.number="draft.timer_ring_max">
          <option v-for="m in [1, 2, 5, 10, 15, 30]" :key="m" :value="m">{{ m }} minute{{ m === 1 ? '' : 's' }}</option>
        </select></label>
        <div class="actions">
          <button class="b" type="button" :disabled="!dirty('timers') || savingCard === 'timers'" @click="saveCard('timers')">Save</button>
          <button v-if="dirty('timers')" class="b sec" type="button" @click="discardCard('timers')">Discard</button>
          <button class="b sec push" type="button" @click="previewTimer">▶ Listen</button>
        </div>
        <p class="msg card-msg" :class="status.timers?.text ? status.timers.cls : timerMsg.cls">{{ status.timers?.text || timerMsg.text }}</p>
        </div>
      </div>

      <div class="card">
        <h2>On the screen</h2>
        <p class="sub">What the panel shows while the assistant listens, thinks and answers, over whatever app is in
          front.</p>
        <div class="fields">
        <label class="effect">Effect<select v-model="draft.glow_effect">
          <option v-for="e in GLOW_EFFECTS" :key="e.id" :value="e.id">{{ e.name }}</option>
        </select></label>
        <p class="hint effect-hint">{{ effectHint }}</p>

        <div v-if="draft.glow_effect === 'rainbow'" class="colors"><p class="hint">The rainbow brings its own colors.</p></div>
        <div v-else class="colors">
          <div v-if="draft.glow_effect !== 'genie'" class="seg" role="radiogroup" aria-label="Colors">
            <button type="button" role="radio" :aria-checked="!draft.glow_state_colors" :class="{ on: !draft.glow_state_colors }"
              @click="draft.glow_state_colors = false">One color</button>
            <button type="button" role="radio" :aria-checked="draft.glow_state_colors" :class="{ on: draft.glow_state_colors }"
              @click="draft.glow_state_colors = true">A color per state</button>
          </div>
          <div v-for="slot in colorSlots" :key="slot.key" class="color-row">
            <span class="color-label">{{ slot.label }}</span>
            <div class="swatches">
              <button v-for="c in GLOW_COLORS" :key="c.color" type="button" class="swatch" :title="c.name" :aria-label="slot.label + ': ' + c.name"
                :class="{ on: sameColor(draft[slot.key], c.color) }" :style="{ background: c.color }"
                @click="setColor(slot.key, c.color)"></button>
              <label class="swatch custom" :class="{ on: !GLOW_COLORS.some((c) => sameColor(draft![slot.key], c.color)) }"
                :style="GLOW_COLORS.some((c) => sameColor(draft![slot.key], c.color)) ? {} : { background: String(draft[slot.key]) }"
                :title="slot.label + ': another color'">
                <input :value="String(draft[slot.key]).toLowerCase()" @input="setColor(slot.key, ($event.target as HTMLInputElement).value)"
                  type="color" :aria-label="slot.label + ': another color'">
              </label>
            </div>
          </div>
          <p v-if="draft.glow_effect === 'genie'" class="hint">The genie listens, thinks, answers and is glad or puzzled, in
            this color.</p>
          <p class="hint">Red a moment when something failed.</p>
        </div>

        <label class="sens">Darken the screen behind it<select v-model="draft.glow_darken">
          <option value="auto">Automatic (recommended)</option>
          <option value="light">Lightly</option>
          <option value="strong">Strongly</option>
          <option value="off">Not at all</option>
        </select></label>
        <p class="hint">So the effect stands out over what is on the screen.{{ draft.glow_darken === 'auto'
          ? ' Automatic: strongly behind the genie, lightly behind the others.' : '' }}</p>

        <div class="actions">
          <button class="b" type="button" :disabled="!dirty('screen') || savingCard === 'screen'" @click="saveCard('screen')">Save</button>
          <button v-if="dirty('screen')" class="b sec" type="button" @click="discardCard('screen')">Discard</button>
          <button class="b sec push" type="button" @click="previewGlow">▶ Show on the panel</button>
        </div>
        <p class="msg card-msg" :class="status.screen?.text ? status.screen.cls : glowMsg.cls">{{ status.screen?.text || glowMsg.text }}</p>
        </div>
      </div>

      <WakeTraining :models="wakeModels" :chosen="words" />
      </template>

    </form>

    <WakeModelDialog ref="wakeDlg" :models="wakeModels" @done="ownAdded" />
  </section>
</template>

<style scoped>
section { display: grid; gap: 1rem }
form.cards { display: grid; gap: 1rem }
.fields, form:not(.cards) { display: grid; gap: .8rem }
details.more { border-top: 1px solid var(--line); padding-top: .6rem }
details.more > summary { cursor: pointer; color: var(--dim); font-size: 13px; margin-bottom: .2rem }
details.more[open] > summary { margin-bottom: .7rem }
details.more > * + * { margin-top: .8rem }
details.fold > summary { cursor: pointer; list-style: none; display: flex; align-items: baseline; gap: .5rem }
details.fold > summary::-webkit-details-marker { display: none }
details.fold > summary::after { content: '▸'; color: var(--dim); font-size: 12px }
details.fold[open] > summary::after { content: '▾' }
details.fold > summary h2 { margin: 0; font-size: 15px; font-weight: 600 }
details.fold[open] > summary { margin-bottom: .4rem }
.card > h2 { display: flex; align-items: baseline; gap: .6rem; flex-wrap: wrap }
.row { display: grid; grid-template-columns: repeat(auto-fill, minmax(14rem, 1fr)); gap: .8rem 1.25rem; align-items: end }
.slider { display: flex; align-items: center; gap: .6rem; min-height: 2.1rem }
.slider input { flex: 1; min-width: 0; accent-color: var(--theme) }
.slider output { flex: none; min-width: 3rem; text-align: right; font-size: 13px; color: var(--fg) }
textarea { width: 100%; box-sizing: border-box }
.count { justify-self: end; font-size: 12px }
.hint { margin: -.4rem 0 0; font-size: 13px; color: var(--dim) }
.lvl { display: inline-block; width: 6rem; height: .5rem; margin-left: .5rem; border-radius: 3px; background: var(--surface2); vertical-align: middle }
.lvl i { display: block; height: 100%; border-radius: 3px; background: var(--theme) }
h3 { margin: 1rem 0 .4rem; font-size: 14px; font-weight: normal; color: var(--dim) }
.swatches { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.swatch { width: 28px; height: 28px; border-radius: 50%; border: 2px solid var(--line); padding: 0; cursor: pointer; }
.swatch.on { outline: 2px solid var(--fg); outline-offset: 2px; }
.pair { display: grid; gap: 6px; padding: 12px 14px; border: 1px solid var(--line); border-radius: 8px; }
.pair p { margin: 0; }
.effect { max-width: 24rem }
.ringmax { max-width: 18rem }
.tone { display: flex; gap: .5rem; align-items: center }
.tone select { flex: 1; min-width: 0 }
.words { display: grid; gap: .45rem; margin: 0; padding: .8rem; border: 1px solid var(--line); border-radius: 8px }
.words legend { padding: 0 .3rem; font-size: 13px; color: var(--dim) }
.words .hint { margin: 0 0 0 .1rem; font-size: 12px }
.sens { max-width: 18rem }
.history { display: grid; gap: .5rem }
.history .link { justify-self: start; padding: 0; border: 0; background: none; color: var(--theme); font: inherit; font-size: 13px; cursor: pointer }
.history .link .hint { margin: 0; color: var(--warn) }
.history > .hint { margin: 0 }
.table { overflow-x: auto; border: 1px solid var(--line); border-radius: 8px }
.table table { width: 100%; border-collapse: collapse; font-size: 13px }
.table th { text-align: left; font-weight: 500; color: var(--dim); background: var(--surface2) }
.table th, .table td { padding: .35rem .6rem; border-bottom: 1px solid var(--line); vertical-align: top }
.table tr:last-child td { border-bottom: 0 }
.table td.num { white-space: nowrap; font-variant-numeric: tabular-nums }
.table .dim { color: var(--dim) }
.table tr.false td:last-child { color: var(--warn) }
.effect-hint { margin-top: -.4rem }
.colors { display: grid; gap: .6rem; padding: .8rem; border: 1px solid var(--line); border-radius: 8px }
.colors .hint { margin: 0 }
.seg { display: inline-flex; justify-self: start; border: 1px solid var(--line); border-radius: 8px; overflow: hidden }
.seg button { padding: .4rem .9rem; border: 0; background: none; color: var(--dim); font: inherit; font-size: 13px; cursor: pointer }
.seg button + button { border-left: 1px solid var(--line) }
.seg button.on { background: var(--theme); color: #fff }
.color-row { display: flex; align-items: center; gap: .8rem; flex-wrap: wrap }
.color-label { width: 5.5rem; color: var(--dim); font-size: 13px }
.swatch.custom { position: relative; display: inline-block; box-sizing: border-box; overflow: hidden;
  background: conic-gradient(hsl(0 85% 60%), hsl(60 85% 60%), hsl(120 70% 50%), hsl(180 80% 50%), hsl(240 85% 65%), hsl(300 80% 60%), hsl(360 85% 60%)) border-box }
/* the rainbow over the whole circle, its border too (else repeated there: a square inside); the browser's own color field there to be clicked, never seen */
.swatch.custom input { position: absolute; inset: 0; width: 100%; height: 100%; margin: 0; padding: 0; border: 0;
  opacity: 0 !important; -webkit-appearance: none; appearance: none; background: none; cursor: pointer }
.push { margin-left: auto }
.card-msg { min-height: 1.3em; margin: -.4rem 0 0 }
.listen { display: flex; gap: .6rem; align-items: flex-end }
.listen label { flex: 1; min-width: 0 }
.listen-msg { min-height: 1.3em; margin: -.4rem 0 0; overflow-wrap: anywhere }
.pair .code { font-size: 40px; font-weight: 700; letter-spacing: 0.25em; font-variant-numeric: tabular-nums; }
.ca-name { font-weight: 600; }
.fp { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12.5px; word-break: break-all; }
.fp.small { font-size: 11px; }
button.link { background: none; border: 0; padding: 0 0 0 6px; color: var(--accent); cursor: pointer; font: inherit; text-decoration: underline; }
.tls { display: grid; gap: 8px; padding: 12px 14px; border: 1px solid var(--line); border-radius: 8px; }
.tls .ca { display: grid; gap: 6px; }
.tls p { margin: 0; }
.tls textarea { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12px; }
label.b.file { position: relative; overflow: hidden; cursor: pointer; display: inline-flex; align-items: center; margin: 0; }
label.b.file input { position: absolute; inset: 0; opacity: 0; cursor: pointer; }
details.own .hint { margin: 0 }
details.own .actions { margin-top: .9rem }
.ownrow { display: flex; align-items: center; justify-content: space-between; gap: .8rem; padding: .45rem .8rem;
  border: 1px solid var(--line); border-radius: 8px }
.ownrow + .ownrow { margin-top: .5rem }
.ownrow .name { display: flex; align-items: baseline; gap: .5rem; flex-wrap: wrap }
</style>
