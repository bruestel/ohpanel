<script setup lang="ts">
import { updating } from '@/transfer'
import { computed, onMounted } from 'vue'
import { LANGUAGES, editDisplay, editScreen, loadPanelIfClean, panel } from '@/panel'

/* The ESP32 page's Panel page: what the panel shows and how. So far its Display card, with the language. A change
   is saved from the navbar's bar (App.vue), as there. */
onMounted(() => { loadPanelIfClean() })

// the screen (display.screen): driven by OHpanel as the ESP32's, or by the eWeLink app (its own settings under ewelink)
interface EwelinkScreen { brightness: number; auto_brightness: boolean; wake_on_approach: boolean; off_after: number }
interface Screen {
  control: 'ohpanel' | 'ewelink'; proximity: boolean; light: boolean
  brightness: number; auto_brightness: boolean; brightness_dark: number; brightness_bright: number
  idle_brightness: number; idle_after: number; night?: { from: string; to: string } | null
  wake_on_approach: boolean; ewelink?: EwelinkScreen
}
const screen = computed(() => panel.cfg?.display?.screen as Screen | undefined)
const NEVER = 2147483
const OFF_AFTER: [number, string][] = [[15, '15 s'], [30, '30 s'], [60, '1 min'], [120, '2 min'], [300, '5 min'],
  [600, '10 min'], [1800, '30 min'], [NEVER, 'never']]
// the ESP32's steps
const IDLE_AFTER: [number, string][] = [[0, 'never'], [15, 'after 15 s'], [30, 'after 30 s'], [60, 'after 1 min (default)'],
  [120, 'after 2 min'], [300, 'after 5 min'], [600, 'after 10 min']]
function editEwelink(key: keyof EwelinkScreen, value: unknown) {
  if (screen.value?.ewelink) editScreen('ewelink', { ...screen.value.ewelink, [key]: value })
}
function setNight(on: boolean) { editScreen('night', on ? { from: '23:00', to: '06:00' } : null) }
function editNight(key: 'from' | 'to', value: string) {
  if (screen.value?.night) editScreen('night', { ...screen.value.night, [key]: value })
}

const language = computed({
  get: () => (panel.cfg?.display?.language as string | undefined) ?? 'en',
  set: (v: string) => editDisplay('language', v, 'en'),
})
</script>

<template>
  <section>
    <div class="card">
      <h2>Display</h2>
      <p class="sub">How the panel's screen looks. The language was taken from the eWeLink app's at OHpanel's first
        start; it is OHpanel's own since, a change in the eWeLink app leaves it.</p>
      <p v-if="panel.loadError && !updating" class="msg err">Could not load the panel's settings: {{ panel.loadError }}</p>
      <div class="screen wide">
        <label>Language<select v-model="language" :disabled="!panel.cfg">
          <option v-for="[code, name] in LANGUAGES" :key="code" :value="code">{{ name }}</option>
        </select></label>
      </div>
    </div>

    <div v-if="screen" class="card">
      <h2>Screen</h2>
      <p class="sub">How bright the screen is and when it dims and goes off.</p>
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
            <input type="range" min="1" max="100" :value="screen.brightness" aria-label="Brightness in use"
              @input="editScreen('brightness', +($event.target as HTMLInputElement).value)">
            <output>{{ screen.brightness }} %</output>
          </div>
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
            <input type="range" min="0" max="100" :value="screen.idle_brightness" aria-label="Dimmed brightness"
              @input="editScreen('idle_brightness', +($event.target as HTMLInputElement).value)">
            <output>{{ screen.idle_brightness === 0 ? 'off' : screen.idle_brightness + ' %' }}</output>
          </div>
        </div>
        <label>Dim after inactivity<select :value="screen.idle_after"
          @change="editScreen('idle_after', +($event.target as HTMLSelectElement).value)">
          <option v-for="[v, t] in IDLE_AFTER" :key="v" :value="v">{{ t }}</option>
        </select></label>
        <div class="scrow">
          <label>At night<select :value="screen.night ? 'time' : ''"
            @change="setNight(($event.target as HTMLSelectElement).value === 'time')">
            <option value="">not off at night</option>
            <option value="time">off at night, from .. to</option>
          </select></label>
          <div v-if="screen.night" class="night">
            <input type="time" :value="screen.night.from" aria-label="from"
              @change="editNight('from', ($event.target as HTMLInputElement).value)"> to
            <input type="time" :value="screen.night.to" aria-label="to"
              @change="editNight('to', ($event.target as HTMLInputElement).value)">
          </div>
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
  </section>
</template>

<style scoped>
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
