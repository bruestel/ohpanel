<script setup lang="ts">
import DocLink from '@/components/DocLink.vue'
import { updating } from '@/transfer'
import { computed, onMounted } from 'vue'
import { LANGUAGES, editDisplay, editHome, editScreen, loadPanelIfClean, panel } from '@/panel'
import { useInfo } from '@/api'
import ItemField from '@/components/ItemField.vue'
import SoundCard from '@/components/SoundCard.vue'

/* The ESP32 page's Panel page: what the panel shows and how. So far its Display card, with the language. A change
   is saved from the navbar's bar (App.vue), as there. */
onMounted(() => { loadPanelIfClean() })

// the screen (display.screen): driven by OHpanel as the ESP32's, or by the eWeLink app (its own settings under ewelink)
interface EwelinkScreen { brightness: number; auto_brightness: boolean; wake_on_approach: boolean; off_after: number }
/* a number of display.screen, as the ESP32's: plain, or {"value", "item"} with an item (a Dimmer or Number) kept in
   step with it -- what openHAB says wins, a change here is sent to the item */
type Linked = number | { value: number; item: string }
type LinkedKey = 'brightness' | 'idle_brightness' | 'idle_after'
interface Screen {
  control: 'ohpanel' | 'ewelink'; proximity: boolean; light: boolean
  brightness: Linked; auto_brightness: boolean; brightness_dark: number; brightness_bright: number
  idle_brightness: Linked; idle_after: Linked
  // off at night by the clock, or while a Switch item is ON
  night?: { from: string; to: string } | { item: string } | null
  wake_on_approach: boolean; ewelink?: EwelinkScreen
}
const screen = computed(() => panel.cfg?.display?.screen as Screen | undefined)
const NEVER = 2147483
const OFF_AFTER: [number, string][] = [[15, '15 s'], [30, '30 s'], [60, '1 min'], [120, '2 min'], [300, '5 min'],
  [600, '10 min'], [1800, '30 min'], [NEVER, 'never']]
// the ESP32's steps
const IDLE_AFTER: [number, string][] = [[0, 'never'], [15, '15 s'], [30, '30 s'], [60, '1 min (default)'],
  [120, '2 min'], [300, '5 min'], [600, '10 min']]
function editEwelink(key: keyof EwelinkScreen, value: unknown) {
  if (screen.value?.ewelink) editScreen('ewelink', { ...screen.value.ewelink, [key]: value })
}
function num(key: LinkedKey): number {
  const raw = screen.value?.[key]
  return typeof raw === 'object' && raw ? raw.value : raw ?? 0
}
function itemOf(key: LinkedKey): string {
  const raw = screen.value?.[key]
  return typeof raw === 'object' && raw ? raw.item ?? '' : ''
}
/* stored plain without an item, as {"value", "item"} with one */
function setNum(key: LinkedKey, value: number, item = itemOf(key)) {
  const it = item.trim()
  editScreen(key, it ? { value, item: it } : value)
}
// an idle time an item set that is none of the steps stays choosable
const idleSteps = computed(() => {
  const v = num('idle_after')
  return IDLE_AFTER.some(([s]) => s === v) ? IDLE_AFTER : IDLE_AFTER.concat([[v, `${v} s`]])
})

const nightMode = computed(() => {
  const n = screen.value?.night
  return !n ? '' : 'item' in n ? 'item' : 'time'
})
const nightTimes = computed(() => {
  const n = screen.value?.night
  return n && 'from' in n ? n : null
})
const nightItem = computed(() => {
  const n = screen.value?.night
  return n && 'item' in n ? n.item : ''
})
function setNight(mode: string) {
  editScreen('night', mode === 'time' ? { from: '23:00', to: '06:00' } : mode === 'item' ? { item: '' } : null)
}
function editNight(key: 'from' | 'to', value: string) {
  if (nightTimes.value) editScreen('night', { ...nightTimes.value, [key]: value })
}

/* The relays on home (home.relay_style, the NSPanel Pro's own: it has no buttons to switch them): how they show, and
   each one's name and icon (home.relays[i].label / icon, the ESP32's entries) */
const { info } = useInfo(10000)
const relayCount = computed(() => info.value?.panel?.relays ?? 0)
const RELAY_STYLES: [string, string, string][] = [
  ['label', 'Label and bar', 'as on the ESP32 NSPanel: the name, a bar under it lit while on; tap the name to switch'],
  ['pills', 'Pills', 'two round buttons with an icon, filled in the accent while on'],
  ['tiles', 'Tiles', 'two tiles as on a button page: icon, state and name, white while on'],
  ['switches', 'Switches', 'two rows with a switch at their end'],
  ['none', 'Nothing', 'no labels, no bars, no buttons: the relays are switched elsewhere (openHAB, the eWeLink app)'],
]
interface RelayEntry { label?: string; icon?: string; [k: string]: unknown }
const home = computed(() => (panel.cfg?.home ?? {}) as { relay_style?: string; relays?: (RelayEntry | null)[] })
const relayStyle = computed({
  get: () => home.value.relay_style ?? 'label',
  set: (v: string) => editHome('relay_style', v, 'label'),
})
function relayAt(i: number): RelayEntry { return home.value.relays?.[i] ?? {} }
function editRelay(i: number, key: 'label' | 'icon', value: string) {
  const list = [...(home.value.relays ?? [])]
  while (list.length <= i) list.push(null)
  const e: RelayEntry = { ...(list[i] ?? {}) }
  if (value.trim()) e[key] = value.trim()
  else delete e[key]
  list[i] = Object.keys(e).length ? e : null
  while (list.length && list[list.length - 1] === null) list.pop()
  editHome('relays', list.length ? list : undefined)
}
// the weather icons' pace (display.weather_animation): % of Meteocons' own, 15 by default, 0 still
const weatherPace = computed(() => {
  const v = (panel.cfg?.display?.weather_animation as number | undefined) ?? 15
  return v ? `${v} %` : 'still'
})
const language = computed({
  get: () => (panel.cfg?.display?.language as string | undefined) ?? 'en',
  set: (v: string) => editDisplay('language', v, 'en'),
})
</script>

<template>
  <section>
    <div class="card">
      <h2>Display<DocLink path="docs/panel-config.md#display" /></h2>
      <p class="sub">How the panel's screen looks. The language was taken from the eWeLink app's at OHpanel's first
        start; it is OHpanel's own since, a change in the eWeLink app leaves it.</p>
      <p v-if="panel.loadError && !updating" class="msg err">Could not load the panel's settings: {{ panel.loadError }}</p>
      <div class="screen wide">
        <label>Language<select v-model="language" :disabled="!panel.cfg">
          <option v-for="[code, name] in LANGUAGES" :key="code" :value="code">{{ name }}</option>
        </select></label>
      </div>
      <div class="screen wide">
        <label>Weather icons moving<div class="slider"><input type="range" min="0" max="100" step="5" :disabled="!panel.cfg"
          :value="(panel.cfg?.display?.weather_animation as number | undefined) ?? 15" aria-label="Weather icons' pace"
          @input="editDisplay('weather_animation', Number(($event.target as HTMLInputElement).value), 15)">
          <output>{{ weatherPace }}</output></div></label>
      </div>
      <p class="pace-hint">How fast the weather icons move, in % of Meteocons' own pace (15 % by default); 0: still. On home and the weather page; the White background keeps still pictures.</p>
    </div>

    <div v-if="relayCount > 0 && panel.cfg" class="card">
      <h2>Relays on home<DocLink path="docs/panel-config.md#home-screen" /></h2>
      <p class="sub">The panel has no buttons for its relays: home shows them to switch them by touch, as you choose.</p>
      <div class="styles">
        <label v-for="[id, title, hint] in RELAY_STYLES" :key="id" class="style" :class="{ on: relayStyle === id }">
          <input v-model="relayStyle" type="radio" name="relay_style" :value="id">
          <span class="look" :class="id" aria-hidden="true"><i></i><i></i></span>
          <b>{{ title }}</b><span class="hint">{{ hint }}</span>
        </label>
      </div>
      <div v-if="relayStyle !== 'none'" class="screen wide">
        <template v-for="i in relayCount" :key="i">
          <label>Relay {{ i }}: name<input class="relay-name" :value="relayAt(i - 1).label ?? ''" maxlength="24" :placeholder="String(i)"
            @change="editRelay(i - 1, 'label', ($event.target as HTMLInputElement).value)"></label>
          <label v-if="relayStyle !== 'label'">Relay {{ i }}: icon<input class="relay-name" :value="relayAt(i - 1).icon ?? ''" placeholder="power"
            @change="editRelay(i - 1, 'icon', ($event.target as HTMLInputElement).value)"></label>
        </template>
      </div>
    </div>
    <div v-if="screen" class="card">
      <h2>Screen<DocLink path="docs/panel-config.md#display" /></h2>
      <p class="sub">How bright it is in use and idle, and off at night: then a touch only wakes it. Each number
        can be kept in step with an openHAB item (a Dimmer or Number): a change there comes here, a change here
        goes there.</p>
      <label class="check"><input type="checkbox" role="switch" :checked="screen.control === 'ohpanel'"
        @change="editScreen('control', ($event.target as HTMLInputElement).checked ? 'ohpanel' : 'ewelink')">
        Driven by OHpanel</label>
      <p class="sub note">{{ screen.control === 'ohpanel'
        ? 'Bright while in use, dimmed after a while without a touch, off at night; a touch brings it back. The eWeLink app\'s own screen control is held still meanwhile (never off, no wake on approach); switched back, it stays so until set below.'
        : 'The eWeLink app drives it (its own menu changes the same settings). By default OHpanel drives it when it is the panel\'s interface.' }}</p>

      <div v-if="screen.control === 'ohpanel'" class="screen">
        <!-- first: it stays where it is as the sliders below change -->
        <label v-if="screen.light" class="check"><input type="checkbox" role="switch" :checked="screen.auto_brightness"
          @change="editScreen('auto_brightness', ($event.target as HTMLInputElement).checked)">
          By the ambient light (the light sensor)</label>
        <p v-if="screen.light && screen.auto_brightness" class="sub note">The brightness in use is chosen by itself
          between the two values below, by how bright it is around the panel: the first in the dark, the second in
          daylight, in between as the light lies between them. A change of the light is followed once it has held a few
          seconds.</p>
        <div v-if="!screen.auto_brightness || !screen.light" class="scrow">
          <span class="lbl">Brightness in use</span>
          <div class="slider">
            <input type="range" min="1" max="100" :value="num('brightness')" aria-label="Brightness in use"
              @input="setNum('brightness', +($event.target as HTMLInputElement).value)">
            <output>{{ num('brightness') }} %</output>
          </div>
          <ItemField :model-value="itemOf('brightness')" types="Dimmer,Number" placeholder="openHAB item (optional)"
            @update:model-value="setNum('brightness', num('brightness'), $event)" />
        </div>
        <template v-else>
          <div class="scrow">
            <span class="lbl">Brightness in use, in the dark</span>
            <div class="slider">
              <input type="range" min="1" max="100" :value="screen.brightness_dark" aria-label="Brightness in the dark"
                @input="editScreen('brightness_dark', +($event.target as HTMLInputElement).value)">
              <output>{{ screen.brightness_dark }} %</output>
            </div>
          </div>
          <div class="scrow">
            <span class="lbl">Brightness in use, by daylight</span>
            <div class="slider">
              <input type="range" min="1" max="100" :value="screen.brightness_bright" aria-label="Brightness by daylight"
                @input="editScreen('brightness_bright', +($event.target as HTMLInputElement).value)">
              <output>{{ screen.brightness_bright }} %</output>
            </div>
          </div>
        </template>
        <div class="scrow">
          <span class="lbl">Dimmed brightness</span>
          <div class="slider">
            <input type="range" min="0" max="100" :value="num('idle_brightness')" aria-label="Dimmed brightness"
              @input="setNum('idle_brightness', +($event.target as HTMLInputElement).value)">
            <output>{{ num('idle_brightness') === 0 ? 'off' : num('idle_brightness') + ' %' }}</output>
          </div>
          <ItemField :model-value="itemOf('idle_brightness')" types="Dimmer,Number" placeholder="openHAB item (optional)"
            @update:model-value="setNum('idle_brightness', num('idle_brightness'), $event)" />
        </div>
        <div class="scrow">
          <label>Dim after inactivity<select :value="num('idle_after')"
            @change="setNum('idle_after', +($event.target as HTMLSelectElement).value)">
            <option v-for="[v, t] in idleSteps" :key="v" :value="v">{{ t }}</option>
          </select></label>
          <ItemField :model-value="itemOf('idle_after')" types="Dimmer,Number" placeholder="openHAB item (optional)"
            @update:model-value="setNum('idle_after', num('idle_after'), $event)" />
        </div>
        <div class="scrow">
          <label>Night<select :value="nightMode"
            @change="setNight(($event.target as HTMLSelectElement).value)">
            <option value="">not off at night</option>
            <option value="time">off at night, from .. to</option>
            <option value="item">off while an openHAB Switch is ON</option>
          </select></label>
          <div v-if="nightTimes" class="night">
            <input type="time" :value="nightTimes.from" aria-label="from"
              @change="editNight('from', ($event.target as HTMLInputElement).value)"> to
            <input type="time" :value="nightTimes.to" aria-label="to"
              @change="editNight('to', ($event.target as HTMLInputElement).value)">
          </div>
          <ItemField v-else-if="nightMode === 'item'" :model-value="nightItem" types="Switch"
            placeholder="Switch item, e.g. Night" @update:model-value="editScreen('night', { item: $event.trim() })" />
        </div>
        <label v-if="screen.proximity" class="check"><input type="checkbox" role="switch" :checked="screen.wake_on_approach"
          @change="editScreen('wake_on_approach', ($event.target as HTMLInputElement).checked)">
          Someone coming close counts as a touch (the proximity sensor)</label>
      </div>

      <div v-else-if="screen.ewelink" class="screen">
        <div class="scrow">
          <span class="lbl">Brightness</span>
          <div class="slider">
            <input type="range" min="1" max="100" :value="screen.ewelink.brightness" :disabled="screen.ewelink.auto_brightness"
              aria-label="Brightness" @input="editEwelink('brightness', +($event.target as HTMLInputElement).value)">
            <output>{{ screen.ewelink.auto_brightness ? 'automatic' : screen.ewelink.brightness + ' %' }}</output>
          </div>
        </div>
        <label v-if="screen.light" class="check"><input type="checkbox" role="switch" :checked="screen.ewelink.auto_brightness"
          @change="editEwelink('auto_brightness', ($event.target as HTMLInputElement).checked)">
          Automatic, by the light sensor</label>
        <label v-if="screen.proximity" class="check"><input type="checkbox" role="switch" :checked="screen.ewelink.wake_on_approach"
          @change="editEwelink('wake_on_approach', ($event.target as HTMLInputElement).checked)">
          Wakes when someone comes close (the proximity sensor)</label>
        <label>Off without a touch<select :value="screen.ewelink.off_after"
          @change="editEwelink('off_after', +($event.target as HTMLSelectElement).value)">
          <option v-for="[v, t] in OFF_AFTER" :key="v" :value="v">{{ v === NEVER ? 'never' : 'after ' + t }}</option>
        </select></label>
      </div>
    </div>

    <SoundCard v-if="panel.cfg" />
  </section>
</template>

<style scoped>
.pace-hint { margin: -.3rem 0 0; font-size: 13px; color: var(--dim) }
.relay-name { display: block; width: 100%; box-sizing: border-box; margin-top: .3rem; padding: .6rem .7rem; border: 0;
  border-radius: 6px; background: var(--surface2); color: var(--fg); font: inherit }
.styles { display: grid; grid-template-columns: repeat(auto-fill, minmax(11rem, 1fr)); gap: .6rem; margin-bottom: .8rem }
.style { display: grid; gap: .3rem; padding: .7rem; border: 1px solid var(--line); border-radius: 10px; cursor: pointer }
.style.on { border-color: var(--theme); box-shadow: 0 0 0 1px var(--theme) }
.style input { position: absolute; opacity: 0; pointer-events: none }
.style .hint { font-size: 12px; color: var(--dim) }
.look { display: flex; gap: 6px; height: 26px; align-items: flex-end }
.look i { flex: 1; display: block }
.look.label i { height: 3px; background: var(--theme) } .look.label i + i { background: var(--line) }
.look.pills i { height: 22px; border-radius: 11px; background: var(--theme) } .look.pills i + i { background: var(--surface2) }
.look.tiles i { height: 26px; border-radius: 6px; background: #fff; border: 1px solid var(--line) } .look.tiles i + i { background: var(--surface2) }
.look.switches i { height: 22px; border-radius: 6px; background: var(--surface2); position: relative }
.look.switches i::after { content: ""; position: absolute; right: 4px; top: 5px; width: 20px; height: 12px; border-radius: 6px; background: var(--theme) }
.look.switches i + i::after { background: var(--line) }
.look.none i { height: 2px; background: repeating-linear-gradient(90deg, var(--line) 0 4px, transparent 4px 8px) }
section { display: grid; gap: 1rem }
.scrow { display: grid; gap: .35rem; min-width: 0 }
.lbl { font-size: 13px; color: var(--dim) }
.slider { display: flex; align-items: center; gap: .6rem; min-height: 2.1rem }
.slider input { flex: 1; min-width: 0; accent-color: var(--theme) }
.slider output { flex: none; min-width: 5rem; text-align: right; font-size: 13px; color: var(--fg) }
.check { margin: .1rem 0 }
.note { margin: .2rem 0 .3rem }
.night { display: flex; align-items: center; gap: .5rem; font-size: 13px; color: var(--dim) }
.night input { width: auto }
</style>
