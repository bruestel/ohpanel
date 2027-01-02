<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { apiUrl, getApi, postJson } from '@/api'

/* Recordings to train a wake word with (WakeTraining.kt): one person at a time, led through by the panel's screen; heard,
   checked against a wake word on the panel, downloaded and deleted here. */
interface WakeModel { id: string; wake_word: string; cutoff: number; built_in: boolean }
interface Clip { file: string; kind: 'word' | 'similar'; text: string; metres: number; side: string; style: string; ms: number; snr: number; problem: string | null }
interface Session { id: string; person: string; word: string; panel: string; at: number; total: number; clips: Clip[] }
interface View { id: string; person: string; word: string; index: number; total: number; phase: string; seconds: number; why: string | null; take?: string; text?: string }
interface Scores { model: string; cutoff: number; scores: Record<string, number> }
const props = defineProps<{ models: WakeModel[]; chosen: string[] }>()
const API = '/api/v1/voice/wake/training'

const view = ref<View | null>(null)
const sessions = ref<Session[]>([])
const msg = ref({ text: '', cls: '' })
const fail = (e: unknown) => { msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' } }
/* why the last one broke off (the microphone, say) */
const broke = ref<string | null>(null)
/* the panel's, as the texts it leads with */
const language = ref('')
let timer = 0
let gone = false
async function load() {
  clearTimeout(timer)
  try {
    const a = await getApi<{ language: string; view: View | null; error: string | null; sessions: Session[] }>(API)
    broke.value = a.error
    language.value = a.language
    if (view.value && !a.view) msg.value = a.error ? { text: `Broken off: ${a.error}`, cls: 'err' } : { text: 'Ended: what was recorded is below.', cls: 'ok' }
    // recorded again under the same name: what a model made of the old one is no longer true
    if (view.value) delete scores.value[view.value.id]
    view.value = a.view; sessions.value = a.sessions
  } catch { /* next time */ }
  if (!gone) timer = window.setTimeout(load, view.value ? 1000 : 5000)
}
onMounted(load)
onBeforeUnmount(() => { gone = true; clearTimeout(timer); player?.pause() })

// ---- a new one
const person = ref('')
const word = ref('')
const similar = ref('')
const typed = ref(false)
watch(() => [props.models, props.chosen], () => {
  if (!word.value) word.value = (props.models.find((m) => !m.built_in) ?? props.models.find((m) => props.chosen.includes(m.id)))?.wake_word ?? ''
}, { immediate: true })
/* in the panel's language: "Hey you", a name to call, a greeting */
const CALLS: Record<string, { you: string; name: string; hello: string }> = {
  en: { you: 'you', name: 'Jenny', hello: 'Hello' }, de: { you: 'du', name: 'Leni', hello: 'Hallo' },
  fr: { you: 'toi', name: 'Eugénie', hello: 'Bonjour' }, es: { you: 'tú', name: 'Eugenia', hello: 'Hola' },
  it: { you: 'tu', name: 'Eugenia', hello: 'Ciao' }, nl: { you: 'jij', name: 'Jenny', hello: 'Hallo' },
  pt: { you: 'tu', name: 'Eugénia', hello: 'Olá' }, pl: { you: 'ty', name: 'Gienia', hello: 'Cześć' },
  da: { you: 'dig', name: 'Jenny', hello: 'Hej' }, sv: { you: 'du', name: 'Jenny', hello: 'Hej' },
  nb: { you: 'du', name: 'Jenny', hello: 'Hei' }, fi: { you: 'sinä', name: 'Jenni', hello: 'Hei' },
  bg: { you: 'ти', name: 'Жени', hello: 'Здравей' }, cs: { you: 'ty', name: 'Jana', hello: 'Ahoj' },
  el: { you: 'εσύ', name: 'Τζένη', hello: 'Γεια' }, et: { you: 'sina', name: 'Jane', hello: 'Tere' },
  ga: { you: 'tusa', name: 'Sinéad', hello: 'Haigh' }, hr: { you: 'ti', name: 'Ženja', hello: 'Bok' },
  hu: { you: 'te', name: 'Zseni', hello: 'Szia' }, lt: { you: 'tu', name: 'Eugenija', hello: 'Labas' },
  lv: { you: 'tu', name: 'Jana', hello: 'Sveiki' }, mt: { you: 'int', name: 'Ġenn', hello: 'Bonġu' },
  ro: { you: 'tu', name: 'Eugenia', hello: 'Bună' }, sk: { you: 'ty', name: 'Jana', hello: 'Ahoj' },
  sl: { you: 'ti', name: 'Jana', hello: 'Živjo' }, uk: { you: 'ти', name: 'Женя', hello: 'Привіт' },
}
/* phrases with half of the word in them wake it wrongly the easiest; better ones that sound alike are the user's to find */
watch([word, language], ([w, l]) => {
  if (typed.value || !l) return
  const call = CALLS[l] ?? CALLS.en!
  const p = w.trim().split(/\s+/)
  const last = p[p.length - 1]
  const like = p.length > 1 ? [last, `Okay ${last}`, `${p[0]} ${call.name}`, `${p[0]} Google`, `${p[0]} ${call.you}`] : w.trim() ? ['Hey', 'Okay', call.hello] : []
  // "Okay Nabu": not the word itself among them
  similar.value = [...new Set(like)].filter((x) => x.toLowerCase() !== p.join(' ').toLowerCase()).join(', ')
}, { immediate: true })
const phrases = computed(() => similar.value.split(',').map((s) => s.trim()).filter(Boolean))
const problem = computed(() => phrases.value.length > 8 ? '8 similar phrases at most'
  : phrases.value.some((p) => p.toLowerCase() === word.value.trim().toLowerCase()) ? 'the wake word itself is among the similar phrases' : '')
const starting = ref(false)
async function start() {
  starting.value = true
  msg.value = { text: '', cls: '' }
  try {
    await postJson(API, { person: person.value.trim(), word: word.value.trim(), similar: phrases.value })
    await load()
    // broken off before it was seen here
    if (!view.value && broke.value) fail(new Error(`Broken off: ${broke.value}`))
  } catch (e) { fail(e) } finally { starting.value = false }
}
/* one of those kept, replaced once the new one is good */
const card = ref<HTMLElement | null>(null)
async function again(s: Session, c: Clip) {
  starting.value = true
  msg.value = { text: '', cls: '' }
  player?.pause(); playing.value = ''
  try {
    await postJson(`${API}/${s.id}/${c.file}/again`, {})
    await load()
    if (!view.value && broke.value) fail(new Error(`Broken off: ${broke.value}`))
  } catch (e) { fail(e) } finally { starting.value = false }
  // how it goes is said at the top
  card.value?.scrollIntoView({ behavior: 'smooth' })
}
async function tell(what: string) { try { await postJson(API + '/do', { do: what }); await load() } catch (e) { fail(e) } }

const SIDES: Record<string, string> = { front: 'in front', left: 'from the left', right: 'from the right', away: 'back to the panel' }
const PROBLEMS: Record<string, string> = { nothing: 'nothing heard', loud: 'too loud', quiet: 'too quiet', short: 'too short', long: 'too long' }
function name(c: Clip) {
  return c.kind === 'word' ? `${c.metres} m, ${SIDES[c.side]}, ${c.style === 'fast' ? 'quickly' : c.style === 'quiet' ? 'quietly' : c.style === 'loud' ? 'loudly' : 'normal'}`
    : `not to wake it: “${c.text}”`
}
const PHASES: Record<string, string> = { start: 'waits for “Start” to be touched on the panel', move: 'moves to the next spot', ready: 'the tone comes', listen: 'speaks',
  good: 'recorded', again: 'once more', paused: 'paused', done: 'done' }

// ---- those kept
const open = ref('')
let player: HTMLAudioElement | null = null
const playing = ref('')
function play(s: Session, c: Clip) {
  const key = s.id + c.file
  player?.pause()
  if (playing.value === key) { playing.value = ''; return }
  playing.value = key
  player = new Audio(apiUrl(`${API}/${s.id}/${c.file}`))
  const over = () => { if (playing.value === key) playing.value = '' }
  player.onended = over
  player.onerror = () => { over(); msg.value = { text: 'It could not be played.', cls: 'err' } }
  player.play().catch(over)
}
const deleting = ref('')
async function remove(id: string, file?: string) {
  const key = id + (file ?? '')
  if (deleting.value !== key) { deleting.value = key; return }
  deleting.value = ''
  try {
    const r = await fetch(apiUrl(`${API}/${id}${file ? '/' + file : ''}`), { method: 'DELETE' })
    if (!r.ok) throw new Error(((await r.json().catch(() => ({}))) as { error?: string }).error ?? `HTTP ${r.status}`)
    await load()
  } catch (e) { fail(e) }
}

// ---- would the panel have woken? A wake word's model asked for each
const same = (a: string, b: string) => a.trim().toLowerCase() === b.trim().toLowerCase()
const model = ref<Record<string, string>>({})
const modelOf = (s: Session) => model.value[s.id] ?? props.models.filter((m) => same(m.wake_word, s.word)).sort((a, b) => +a.built_in - +b.built_in)[0]?.id ?? ''
const scores = ref<Record<string, Scores>>({})
const checking = ref('')
async function check(s: Session) {
  checking.value = s.id
  try {
    const m = modelOf(s)
    const r = await getApi<Omit<Scores, 'model'>>(`${API}/${s.id}/scores?model=${encodeURIComponent(m)}`)
    scores.value = { ...scores.value, [s.id]: { ...r, model: m } }
    open.value = s.id
  } catch (e) { fail(e) } finally { checking.value = '' }
}
function result(s: Session, c: Clip) {
  const r = scores.value[s.id]
  const v = r?.scores[c.file]
  if (!r || v === undefined) return null
  const woke = v > r.cutoff
  return { v, good: woke === (c.kind === 'word'), text: woke ? 'wakes' : 'does not wake' }
}
function sum(s: Session) {
  if (!scores.value[s.id]) return ''
  const r = s.clips.map((c) => ({ c, r: result(s, c) })).filter((x) => x.r)
  const w = r.filter((x) => x.c.kind === 'word'); const n = r.filter((x) => x.c.kind !== 'word')
  return `Woken by ${w.filter((x) => x.r!.good).length} of ${w.length}, wrongly by ${n.filter((x) => !x.r!.good).length} of ${n.length}.`
}
const day = (t: number) => new Date(t).toLocaleString('en-GB', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
</script>

<template>
  <div ref="card" class="card">
    <h2>Wake word recordings</h2>
    <p class="sub">To train a wake word with the voices and rooms it is for. The panel leads one person through it, on its screen and spoken: from 1 and 3 metres,
      in front and from both sides, normally, quietly, loudly and quickly; then phrases that are not to wake it. About 5 minutes each.</p>

    <template v-if="view">
      <div class="now" role="status">
        <b>{{ view.person }}: {{ PHASES[view.phase] ?? view.phase }}{{ view.why ? ` (${PROBLEMS[view.why] ?? view.why})` : '' }}</b>
        <span class="hint">{{ Math.min(view.index + 1, view.total) }} of {{ view.total }}</span>
      </div>
      <progress :value="view.index" :max="view.total"></progress>
      <div class="actions">
        <button v-if="view.phase === 'start' || view.phase === 'paused'" class="b" type="button" @click="tell('go')">{{ view.phase === 'start' ? 'Start' : 'Go on' }}</button>
        <button v-else-if="view.phase !== 'done'" class="b" type="button" @click="tell('pause')">Pause</button>
        <button v-if="view.index > 0" class="b sec" type="button" @click="tell('back')">Repeat the last one</button>
        <button class="b sec" type="button" @click="tell('cancel')">End</button>
      </div>
    </template>
    <form v-else class="fields" @submit.prevent="start">
      <div class="row">
        <label>Who speaks<input v-model="person" type="text" maxlength="40" placeholder="Name" autocomplete="off"></label>
        <label>Wake word<input v-model="word" type="text" maxlength="40" placeholder="Hey …" autocomplete="off"></label>
      </div>
      <label>Similar phrases, not to wake it<input v-model="similar" type="text" autocomplete="off" @input="typed = true"></label>
      <p class="hint">Up to 8, with commas. The closer they sound to the wake word, the more they help.</p>
      <div class="actions"><button class="b" type="submit" :disabled="starting || !person.trim() || !word.trim() || !!problem">Record on the panel</button>
        <span v-if="problem" class="msg err">{{ problem }}</span></div>
    </form>
    <p v-if="msg.text" class="msg" :class="msg.cls" role="status">{{ msg.text }}</p>

    <template v-if="sessions.length">
      <h3>Recorded</h3>
      <div v-for="s in sessions" :key="s.id" class="who">
        <div class="head">
          <button class="link" type="button" :aria-expanded="open === s.id" @click="open = open === s.id ? '' : s.id">{{ open === s.id ? '▾' : '▸' }} {{ s.person }}
            <span class="hint">“{{ s.word }}” · {{ s.clips.length }} of {{ s.total }} · {{ day(s.at) }}</span></button>
          <span class="keys">
            <a class="b sec" :href="apiUrl(`${API}.zip?id=${s.id}`)" download>Download</a>
            <button class="b sec" type="button" :disabled="view?.id === s.id" @click="remove(s.id)" @blur="deleting = ''">{{ deleting === s.id ? 'Really delete?' : 'Delete' }}</button>
          </span>
        </div>
        <template v-if="open === s.id">
          <div class="check">
            <label>Would it wake?<select :value="modelOf(s)" @change="model[s.id] = ($event.target as HTMLSelectElement).value">
              <option value="" disabled>Choose a wake word</option>
              <option v-for="m in models" :key="m.id" :value="m.id">{{ m.wake_word }}{{ m.built_in ? '' : ' (your own)' }}</option>
            </select></label>
            <button class="b sec" type="button" :disabled="!modelOf(s) || checking !== '' || view !== null" @click="check(s)">{{ checking === s.id ? 'Checking…' : 'Check' }}</button>
            <span class="hint">{{ sum(s) }}</span>
          </div>
          <div v-for="c in s.clips" :key="c.file" class="clip">
            <button class="play" type="button" :aria-label="playing === s.id + c.file ? 'Stop' : 'Play'" @click="play(s, c)">{{ playing === s.id + c.file ? '■' : '▶' }}</button>
            <span class="what">{{ name(c) }}<span class="hint"> · {{ (c.ms / 1000).toFixed(1) }} s{{ c.problem ? ` · ${PROBLEMS[c.problem] ?? c.problem}` : '' }}</span></span>
            <span v-if="result(s, c)" class="res" :class="result(s, c)!.good ? 'ok' : 'err'">{{ result(s, c)!.good ? '✓' : '✗' }} {{ result(s, c)!.text }} ({{ result(s, c)!.v.toFixed(2) }})</span>
            <button class="link del" type="button" :disabled="view !== null || starting" @click="again(s, c)">Record again</button>
            <button class="link del" type="button" @click="remove(s.id, c.file)" @blur="deleting = ''">{{ deleting === s.id + c.file ? 'Really?' : 'Delete' }}</button>
          </div>
        </template>
      </div>
      <div class="actions"><a class="b" :href="apiUrl(`${API}.zip`)" download>Download all (ZIP)</a></div>
    </template>
    <p class="hint">They stay on this panel until deleted here, are in no backup and sent nowhere. Without a password (Settings → Security) anyone in your
      network can hear them.</p>
  </div>
</template>

<style scoped>
.now { display: flex; justify-content: space-between; gap: 1rem; margin-top: .6rem }
progress { margin-top: .4rem }
h3 { margin: 1.1rem 0 .3rem; font-size: 14px }
.hint { color: var(--dim); font-size: 13px }
.who { border-top: 1px solid var(--line); padding: .5rem 0 }
.head, .check, .clip { display: flex; align-items: center; gap: .6rem; flex-wrap: wrap }
.head .link { flex: 1; min-width: 12rem; text-align: left }
.link { background: none; border: none; color: var(--fg); font: inherit; cursor: pointer; padding: .2rem 0 }
.keys { display: flex; gap: .5rem }
a.b { text-decoration: none }
.check { margin: .4rem 0; align-items: flex-end }
.clip { padding: .25rem 0; font-size: 14px }
.what { flex: 1; min-width: 10rem }
.play { width: 2rem; height: 2rem; border-radius: 50%; border: 1px solid var(--line); background: none; color: var(--theme); cursor: pointer }
.res { font-variant-numeric: tabular-nums; font-size: 13px }
.res.ok { color: var(--ok) }
.res.err { color: var(--err) }
.del { color: var(--dim); font-size: 13px }
</style>
