<script setup lang="ts">
import DocLink from '@/components/DocLink.vue'
import { computed, nextTick, reactive, ref } from 'vue'
import { editSound, panel, type PanelCfg } from '@/panel'
import {
  LEVEL_NAMES, MAX_MELODIES, MELODIES, MELODY_NAME, NOTE_TONES, TONES, VOLUMES, type VolumeKey,
  isToneName, melodyMeta, parseMelody, playMelody, playTone, playing, stopMelody, uniqueMelodyName,
} from '@/melody'
import ItemField from '@/components/ItemField.vue'
import MelodyStrip from '@/components/MelodyStrip.vue'

/* The ESP32 page's Sound tile (showSoundInputs, melodiesEditor, openMelodyGallery): display.sound -- the tone of a
   touch and of each notification's level, their volumes (each kept in step with an item, if one is given), the item
   that plays a tone, melodies of one's own. ▶ plays on the panel, before it is saved. */
const so = computed<PanelCfg>(() => panel.cfg?.display?.sound ?? {})
const own = computed<Record<string, string>>(() => so.value.melodies ?? {})
const names = computed(() => Object.keys(own.value))
const msg = ref({ text: '', cls: '' })

// ---- the volumes: a slider (shown as it moves, set as it is let go), an item it may be kept in step with
function volumeOf(key: VolumeKey): number {
  const raw = so.value[key]
  const v = raw && typeof raw === 'object' ? raw.value : raw
  return Number.isInteger(v) ? v : VOLUMES[key].dflt
}
function itemOf(key: VolumeKey): string {
  const raw = so.value[key]
  return raw && typeof raw === 'object' ? raw.item ?? '' : ''
}
const live = reactive<Record<string, number | null>>({ touch_volume: null, notification_volume: null })
const shown = (key: VolumeKey) => live[key] ?? volumeOf(key)
function setVolume(key: VolumeKey, v: number, item = itemOf(key)) {
  const it = item.trim()
  live[key] = null
  editSound((x) => {
    if (it) x[key] = { value: v, item: it }
    else if (v === VOLUMES[key].dflt) delete x[key]
    else x[key] = v
  })
}

// ---- the tones: a default first ("" left out of the configuration) and "none" for silence; the own melodies below
type Opt = [string, string]
function toneOptions(dflt?: string): Opt[] {
  if (!dflt) return TONES
  const name = TONES.find(([v]) => v === dflt)?.[1] ?? dflt
  return ([['', name + ' (default)'], ['none', 'none']] as Opt[]).concat(TONES.filter(([v]) => v && v !== dflt))
}
const LEVELS: [string, string][] = [['info', 'Notification: info'], ['warning', 'Notification: warning'], ['alert', 'Notification: alert']]
function setTouch(v: string) { editSound((x) => { if (v) x.touch = v; else delete x.touch }) }
function setLevel(level: string, v: string) {
  editSound((x) => {
    x.notifications = { ...x.notifications }
    if (v) x.notifications[level] = v
    else delete x.notifications[level]
  })
}
/* plays a tone on the panel at its volume (an off one at the default) */
function tryTone(value: string, dflt: string | undefined, key: VolumeKey) {
  const t = value || dflt
  if (!t || t === 'none') return
  playTone(own.value[t] ?? t, shown(key) || VOLUMES[key].dflt)
    .catch((e) => { msg.value = { text: 'Playing the tone failed: ' + (e instanceof Error ? e.message : String(e)), cls: 'err' } })
}

// ---- the play item
const playItem = computed(() => so.value.play?.item ?? '')
function setPlayItem(v: string) { editSound((x) => { if (v.trim()) x.play = { item: v.trim() }; else delete x.play }) }

// ---- own melodies: what is open, a new one's name to type, the undo
const ui = reactive({ open: '' as string, focus: '' as string, undo: null as null | { name: string; rtttl: string; index: number; refs: { touch: boolean; levels: string[] }; back: string[] } })
const cardMsg = reactive<Record<string, string>>({})
const nameMsg = ref('')
const melodyVolume = () => shown('notification_volume') || VOLUMES.notification_volume.dflt
const taken = (name: string, self?: string) => isToneName(name) || (name !== self && Object.hasOwn(own.value, name))
const nameError = (name: string, self: string) => !MELODY_NAME.test(name)
  ? 'A name has 1 to 24 of a-z, 0-9, - and _, first a letter.'
  : taken(name, self) ? 'A tone or another melody has this name.' : ''
const usedBy = (name: string) => [so.value.touch === name ? 'Touch' : null]
  .concat(Object.keys(LEVEL_NAMES).map((l) => (so.value.notifications ?? {})[l] === name ? LEVEL_NAMES[l] : null))
  .filter(Boolean) as string[]
/* a melody renamed (to) or removed (to: ''): the tones that named it follow */
function follow(x: PanelCfg, from: string, to: string) {
  if (x.touch === from) { if (to) x.touch = to; else delete x.touch }
  x.notifications = { ...x.notifications }
  for (const l of Object.keys(x.notifications))
    if (x.notifications[l] === from) { if (to) x.notifications[l] = to; else delete x.notifications[l] }
}
function setMelody(name: string, rtttl: string) { editSound((x) => { x.melodies = { ...x.melodies, [name]: rtttl } }) }
function rename(from: string, to: string) {   // in its place
  editSound((x) => {
    const m: Record<string, string> = {}
    for (const [k, v] of Object.entries(x.melodies ?? {})) m[k === from ? to : k] = v as string
    x.melodies = m
    follow(x, from, to)
  })
}
function add(base: string, rtttl: string) {
  const name = uniqueMelodyName(base, (n) => taken(n))
  ui.open = name
  ui.undo = null
  setMelody(name, rtttl)
  if (!rtttl) {   // a new one: its name to type
    nextTick(() => {
      const input = document.querySelector<HTMLInputElement>('.msect .mcard.open .medit input[type=text]')
      input?.focus()
      input?.select()
    })
  }
}
function remove(name: string) {
  const refs = { touch: so.value.touch === name, levels: Object.keys(LEVEL_NAMES).filter((l) => (so.value.notifications ?? {})[l] === name) }
  const back = [refs.touch ? 'Touch goes back to none' : null]
    .concat(refs.levels.map((l) => LEVEL_NAMES[l] + ' goes back to ' + NOTE_TONES[l])).filter(Boolean) as string[]
  ui.undo = { name, rtttl: own.value[name], index: names.value.indexOf(name), refs, back }
  if (ui.open === name) ui.open = ''
  if (playing.key === name) stopMelody()
  editSound((x) => { const m = { ...x.melodies }; delete m[name]; x.melodies = m; follow(x, name, '') })
}
function undo() {
  const u = ui.undo
  ui.undo = null
  if (!u) return
  editSound((x) => {
    const entries = Object.entries(x.melodies ?? {}) as [string, string][]
    if (entries.length >= MAX_MELODIES) return
    // its name, or another if that one is taken meanwhile: the tones that named it follow it, not the other
    const name = uniqueMelodyName(u.name, (n) => isToneName(n) || entries.some(([k]) => k === n))
    entries.splice(Math.min(u.index, entries.length), 0, [name, u.rtttl])
    x.melodies = Object.fromEntries(entries)
    if (u.refs.touch) x.touch = name
    if (u.refs.levels.length) x.notifications = { ...x.notifications }
    for (const l of u.refs.levels) x.notifications[l] = name
  })
}
const undoShown = computed(() => ui.undo && names.value.length < MAX_MELODIES ? ui.undo : null)
function toggle(name: string) { ui.open = ui.open === name ? '' : name; nameMsg.value = '' }
function typedName(name: string, ev: Event) {
  const to = (ev.target as HTMLInputElement).value.trim()
  nameMsg.value = to === name ? '' : nameError(to, name)
}
function changedName(name: string, ev: Event) {
  const to = (ev.target as HTMLInputElement).value.trim()
  if (to === name || nameError(to, name)) return
  ui.open = to
  rename(name, to)
}
async function play(key: string, rtttl: string) {
  cardMsg[key] = await playMelody(key, rtttl, melodyVolume())
}
function status(name: string) {
  const p = parseMelody(own.value[name])
  return p.error !== undefined ? { err: true, text: '✗ ' + p.error, at: p.at, len: p.len } : { err: false, text: '✓ ' + melodyMeta(p) }
}
function showError(at: number | undefined, len: number | undefined) {
  const text = document.querySelector<HTMLTextAreaElement>('.msect .mcard.open textarea')
  if (!text || at === undefined) return
  text.focus()
  text.setSelectionRange(at, at + (len ?? 0))
}

// ---- the examples: ▶ to hear one on the panel, Use to take it
const gallery = ref<HTMLDialogElement | null>(null)
const galleryMsg = ref('')
let galleryUse: (k: number) => void = () => {}
function openGallery(use: (k: number) => void) {
  galleryUse = use
  galleryMsg.value = ''
  gallery.value?.showModal()
}
function closedGallery() { if (playing.key.startsWith('ex:')) stopMelody() }
function useExample(k: number) { gallery.value?.close(); galleryUse(k) }
async function playExample(k: number) { galleryMsg.value = await playMelody('ex:' + k, MELODIES[k][2], melodyVolume()) }
function insertExample(name: string) {
  openGallery((k) => {
    const ex = MELODIES[k][2]
    const base = ex.split(':')[0]
    // a name not chosen yet ("melody", "melody-2") takes the example's
    const to = /^melody(-\d+)?$/.test(name) && !taken(base, name) ? base : name
    ui.open = to
    editSound((x) => {
      const m: Record<string, string> = {}
      for (const [kk, v] of Object.entries(x.melodies ?? {})) m[kk === name ? to : kk] = kk === name ? ex : v as string
      x.melodies = m
      if (to !== name) follow(x, name, to)
    })
  })
}
const exampleParsed = MELODIES.map(([, , r]) => parseMelody(r))
const playLabel = (key: string, what: string) => (playing.key === key ? 'Stop ' : 'Play ') + what + (playing.key === key ? '' : ' on the panel')
const playStyle = (key: string) => ({ '--p': playing.key === key ? (playing.f * 100).toFixed(1) + '%' : '0%' })
</script>

<template>
  <div class="card">
    <h2>Sound<DocLink path="docs/panel-config.md#display" /></h2>
    <p class="sub">The speaker: a tone for each touch that does something and one for each level of
      notification (by default info rising, warning falling, alert alarm), an item that plays a tone or a
      melody, and melodies of your own. Each
      volume can be kept in step with an openHAB item, to mute the panel at night, for example. ▶ plays a tone on
      the panel, before it is saved.</p>
    <div class="screen">
      <label>Touch
        <div class="sctone">
          <select :value="so.touch ?? ''" @change="setTouch(($event.target as HTMLSelectElement).value)">
            <option v-for="[v, t] in toneOptions()" :key="v" :value="v">{{ t }}</option>
            <optgroup v-if="names.length" label="Own melodies"><option v-for="n in names" :key="n" :value="n">{{ n }}</option></optgroup>
          </select>
          <button type="button" class="b sec" aria-label="Play touch on the panel" @click="tryTone(so.touch ?? '', undefined, 'touch_volume')">▶</button>
        </div>
      </label>
      <template v-for="key in (['touch_volume', 'notification_volume'] as VolumeKey[])" :key="key">
        <template v-if="key === 'notification_volume'">
          <label v-for="[level, label] in LEVELS" :key="level">{{ label }}
            <div class="sctone">
              <select :value="(so.notifications ?? {})[level] ?? ''" @change="setLevel(level, ($event.target as HTMLSelectElement).value)">
                <option v-for="[v, t] in toneOptions(NOTE_TONES[level])" :key="v" :value="v">{{ t }}</option>
                <optgroup v-if="names.length" label="Own melodies"><option v-for="n in names" :key="n" :value="n">{{ n }}</option></optgroup>
              </select>
              <button type="button" class="b sec" :aria-label="'Play ' + label.toLowerCase() + ' on the panel'"
                @click="tryTone((so.notifications ?? {})[level] ?? '', NOTE_TONES[level], 'notification_volume')">▶</button>
            </div>
          </label>
        </template>
        <div class="scrow">
          <label>{{ VOLUMES[key].label }}
            <div class="slider">
              <input type="range" min="0" max="100" :value="shown(key)" :aria-label="VOLUMES[key].label"
                @input="live[key] = +($event.target as HTMLInputElement).value"
                @change="setVolume(key, +($event.target as HTMLInputElement).value)">
              <output>{{ shown(key) === 0 ? 'off' : shown(key) + ' %' }}</output>
            </div>
          </label>
          <div class="field scitem">{{ VOLUMES[key].label }} from openHAB (optional: a Dimmer or Number item, 0 to 100)
            <ItemField :model-value="itemOf(key)" types="Dimmer,Number" :placeholder="'e.g. ' + VOLUMES[key].example"
              @update:model-value="setVolume(key, volumeOf(key), $event)" />
          </div>
        </div>
      </template>
      <div class="field">Play a tone from an item
        <ItemField :model-value="playItem" types="String" placeholder="e.g. Panel_Sound" @update:model-value="setPlayItem" />
        <p class="sub">A String item. A state such as <code>ding-dong</code> plays that tone at the notification volume,
          <code>ding-dong|30</code> at 30 %; a melody of your own by its name (below) or one in RTTTL plays as
          well. The panel then sets the item to NULL.</p>
      </div>

      <div class="field msect">
        <div class="mhead">Own melodies<span>{{ names.length }} / {{ MAX_MELODIES }}</span></div>
        <div v-if="undoShown" class="mundo">
          <span>"{{ undoShown.name }}" removed.{{ undoShown.back.length ? ' ' + undoShown.back.join(', ') + '.' : '' }}</span>
          <button type="button" class="b sec" @click="undo">Undo</button>
        </div>
        <p v-if="!names.length" class="mempty">No melodies yet. A melody of your own can sound for a touch or a
          notification, or play from openHAB by its name: a doorbell, a timer that is done, the washing machine finished.</p>
        <div class="mlist">
          <div v-for="name in names" :key="name" class="mcard" :class="{ open: ui.open === name }">
            <div class="mrow">
              <button type="button" class="b sec mplay" :class="{ playing: playing.key === name }" :style="playStyle(name)"
                :aria-label="playLabel(name, name)" @click="play(name, own[name])">{{ playing.key === name ? '■' : '▶' }}</button>
              <button type="button" class="mname" :title="ui.open === name ? 'Close' : 'Edit'" @click="toggle(name)">{{ name }}</button>
              <span class="mmeta" :class="{ err: status(name).err }">{{ status(name).err ? status(name).text : melodyMeta(parseMelody(own[name])) }}</span>
              <span class="mchips"><span v-for="u in usedBy(name)" :key="u" class="chip">{{ u }}</span></span>
              <button type="button" class="b sec" :title="ui.open === name ? 'Close' : 'Edit ' + name"
                :aria-label="(ui.open === name ? 'Close ' : 'Edit ') + name" @click="toggle(name)">{{ ui.open === name ? 'Done' : '✎' }}</button>
              <button type="button" class="b sec" :title="'Remove ' + name" :aria-label="'Remove ' + name" @click="remove(name)">✕</button>
            </div>
            <MelodyStrip :parsed="parseMelody(own[name])" :play-key="name" />
            <div v-if="ui.open === name" class="medit">
              <div class="mline">
                <label class="field">Name<input type="text" :value="name" spellcheck="false" aria-label="The melody's name"
                  @input="typedName(name, $event)" @change="changedName(name, $event)"></label>
                <button type="button" class="b sec" @click="insertExample(name)">Insert example</button>
              </div>
              <p class="msg err">{{ nameMsg }}</p>
              <textarea rows="3" spellcheck="false" :value="own[name]" placeholder="name:d=4,o=6,b=120:8e,8d#,e,p,2c.7"
                :aria-label="'Melody ' + name + ' (RTTTL)'" @input="setMelody(name, ($event.target as HTMLTextAreaElement).value.trim())" />
              <p class="mstatus" :class="{ err: status(name).err }">{{ status(name).text }}
                <button v-if="status(name).at !== undefined" type="button" class="link" @click="showError(status(name).at, status(name).len)">Show</button></p>
              <p class="sub">RTTTL, the ringtones' notation: a name, then <code>d</code> a note's length (4: a quarter),
                <code>o</code> its octave and <code>b</code> quarters a minute, then the notes: <code>8c#7.</code> is a
                dotted eighth C sharp in octave 7, <code>p</code> a pause. On the play item: <code>{{ name }}|30</code>.</p>
            </div>
            <p class="msg err">{{ cardMsg[name] }}</p>
          </div>
        </div>
        <div class="mfoot">
          <button type="button" class="b" :disabled="names.length >= MAX_MELODIES" @click="add('melody', '')">＋ Add melody</button>
          <button type="button" class="b sec" :disabled="names.length >= MAX_MELODIES"
            @click="openGallery((k) => add(MELODIES[k][2].split(':')[0], MELODIES[k][2]))">Start from an example</button>
          <span v-if="names.length >= MAX_MELODIES" class="sub">At most {{ MAX_MELODIES }} melodies.</span>
        </div>
        <p class="sub">Each can be chosen for a touch or a notification above, and plays by its name on the play item
          (<code>doorbell|30</code>).</p>
      </div>
      <p class="msg" :class="msg.cls">{{ msg.text }}</p>
    </div>

    <dialog ref="gallery" class="icons mgallery" @close="closedGallery">
      <div class="mghead"><h2>Examples</h2>
        <button type="button" class="b sec" aria-label="Close" @click="gallery?.close()">✕</button></div>
      <p class="sub">All of them public domain. ▶ plays one on the panel, at the notification volume.</p>
      <div class="mglist">
        <div v-for="([title, by, rtttl], k) in MELODIES" :key="k" class="mgcard">
          <div class="mgrow">
            <button type="button" class="b sec mplay" :class="{ playing: playing.key === 'ex:' + k }" :style="playStyle('ex:' + k)"
              :aria-label="playLabel('ex:' + k, title)" @click="playExample(k)">{{ playing.key === 'ex:' + k ? '■' : '▶' }}</button>
            <div class="mgt"><b>{{ title }}</b><span>{{ by }} · {{ melodyMeta(exampleParsed[k]) }}</span></div>
            <button type="button" class="b" @click="useExample(k)">Use</button>
          </div>
          <MelodyStrip :parsed="parseMelody(rtttl)" :play-key="'ex:' + k" />
        </div>
      </div>
      <p class="msg err">{{ galleryMsg }}</p>
    </dialog>
  </div>
</template>

<style scoped>
/* the ESP32 page's */
.scrow { display: grid; gap: .35rem; min-width: 0 }
.slider { display: flex; align-items: center; gap: .6rem; min-height: 2.1rem; min-width: 0 }
.slider input { flex: 1; min-width: 0; accent-color: var(--theme) }
.slider output { flex: none; min-width: 3rem; text-align: right; font-size: 13px; color: var(--fg) }
.field { display: grid; gap: .3rem; font-size: 13px; color: var(--dim); min-width: 0 }
.field .sub { margin: 0 }
.scitem { min-width: 0 }
.sctone { display: flex; align-items: center; gap: .5rem; min-width: 0 }
.sctone select { flex: 1; min-width: 0 }
textarea { width: 100%; min-width: 0; box-sizing: border-box }
.msect { gap: .5rem; grid-template-columns: minmax(0, 1fr) }
.msect .mhead { display: flex; justify-content: space-between; align-items: baseline }
.msect .mhead span { font-size: 12px; color: var(--dim) }
.msect .mempty { margin: 0; font-size: 13px; color: var(--dim); line-height: 1.45 }
.msect .mlist { display: grid; gap: .45rem }
.msect .mcard { border: 1px solid var(--line); border-radius: .6rem; padding: .4rem .5rem .35rem; background: var(--surface);
  display: grid; gap: .3rem; min-width: 0 }
.msect .mcard.open { border-color: color-mix(in srgb, var(--theme) 55%, var(--line)) }
.msect .mrow { display: flex; align-items: center; gap: .45rem; min-width: 0 }
.msect .mrow .b { height: 1.9rem; padding: 0 .55rem; flex: none }
.msect .mname { flex: none; max-width: 40%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; border: none;
  background: none; padding: 0; font-family: inherit; font-size: 14px; font-weight: 600; line-height: 1.3; color: var(--fg);
  cursor: pointer; text-align: left }
.msect .mmeta { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 12px; color: var(--dim) }
.msect .mmeta.err { color: var(--err) }
.msect .mchips { display: flex; gap: .25rem; flex: none }
.msect .chip { font-size: 11px; line-height: 1.5; padding: 0 .45rem; border-radius: 999px; color: var(--theme);
  border: 1px solid color-mix(in srgb, var(--theme) 45%, transparent) }
.msect .msg:empty { display: none }
.msect .medit { display: grid; gap: .4rem; padding-top: .3rem }
.msect .mline { display: flex; align-items: flex-end; gap: .5rem }
.msect .mline .field { flex: 1; min-width: 0 }
.msect .mline .b { flex: none; white-space: nowrap }
.msect .mstatus { margin: 0; font-size: 12px; color: var(--ok) }
.msect .mstatus.err { color: var(--err) }
.msect .mfoot { display: flex; align-items: center; gap: .5rem; flex-wrap: wrap }
.msect .mundo { display: flex; align-items: center; justify-content: space-between; gap: .6rem; font-size: 13px; color: var(--fg);
  padding: .35rem .4rem .35rem .7rem; border-radius: .5rem; background: var(--surface2) }
.msect .mundo .b { height: 1.8rem; padding: 0 .6rem; flex: none }
button.link { border: none; background: none; padding: 0; font: inherit; color: var(--theme); text-decoration: underline; cursor: pointer }
button.b.sec.mplay { min-width: 2.2rem; background: linear-gradient(to right, color-mix(in srgb, var(--theme) 22%, transparent) var(--p, 0%),
  transparent var(--p, 0%)) }
dialog.mgallery { width: min(92vw, 34rem) }
.mgallery .mghead { display: flex; justify-content: space-between; align-items: center }
.mgallery h2 { margin: 0; font-size: 18px }
.mgallery .mglist { display: grid; gap: .45rem; margin-top: .6rem }
.mgallery .mgcard { border: 1px solid var(--line); border-radius: .6rem; padding: .45rem .55rem .35rem; display: grid; gap: .3rem }
.mgallery .mgrow { display: flex; align-items: center; gap: .6rem }
.mgallery .mgrow .b { height: 1.9rem; padding: 0 .7rem; flex: none }
.mgallery .mgt { flex: 1; min-width: 0; display: grid }
.mgallery .mgt b { font-size: 14px; color: var(--fg); font-weight: 600 }
.mgallery .mgt span { font-size: 12px; color: var(--dim) }
@media (max-width: 480px) { .msect .mchips { display: none } }
</style>
