<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { getApi, postJson, useInfo } from '@/api'
import { TZ_GROUPS } from '@/timezones'

/* The ESP32 page's Device: the name, and the clock's timezone and time server. The
   fields take the panel's values once and are left alone while being edited. */
const { info, reload } = useInfo(5000)

const name = ref('')
const nameMsg = ref<{ text: string; cls: string }>({ text: '', cls: '' })
const tz = ref('')
const ntp = ref('')
const clockMsg = ref<{ text: string; cls: string }>({ text: '', cls: '' })
let nameTouched = false
let clockTouched = false

watch(info, (i) => {
  if (!i) return
  if (!nameTouched) name.value = i.device
  if (!clockTouched) {
    tz.value = i.time.tz_name
    ntp.value = i.time.ntp_server
  }
}, { immediate: true })

// a zone the list does not have (set elsewhere) stays selectable, as on the ESP32 page
const known = computed(() => Object.values(TZ_GROUPS).flat())

async function saveName() {
  try {
    const r = await postJson<{ name: string }>('/api/v1/config/device', { name: name.value.trim() })
    nameTouched = false
    name.value = r.name
    nameMsg.value = { text: 'Saved: announced under the new name now.', cls: 'ok' }
    reload()
  } catch (e) {
    nameMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}

async function saveClock() {
  try {
    await postJson('/api/v1/config/clock', { tz_name: tz.value, ntp_server: ntp.value.trim() })
    clockTouched = false
    clockMsg.value = { text: 'Applied.', cls: 'ok' }
    reload()
  } catch (e) {
    clockMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  }
}

// how the panel hangs (Orientation.kt): only where its screen is not square
type Orientation = 'landscape' | 'portrait'
const orientation = ref<{ orientation: Orientation; supported: boolean } | null>(null)
const turning = ref(false)
const turnMsg = ref<{ text: string; cls: string }>({ text: '', cls: '' })
onMounted(async () => {
  try { orientation.value = await getApi('/api/v1/orientation') } catch { /* the card stays away */ }
})
async function turn(to: Orientation) {
  if (!orientation.value || orientation.value.orientation === to) return
  turning.value = true
  turnMsg.value = { text: 'Turning…', cls: '' }
  try {
    await postJson('/api/v1/orientation', { orientation: to })
    orientation.value.orientation = to
    turnMsg.value = { text: 'Turned.', cls: 'ok' }
  } catch (e) {
    turnMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    turning.value = false
  }
}
</script>

<template>
  <section>
    <div class="card">
      <h2>Device name</h2>
      <p class="sub">The name the panel is announced under in the network (mDNS: {{ (info?.device ?? 'name') + '.local' }}),
        and the https certificate's. Leave empty for the default name. The network hostname, what the router shows, is
        set by the panel's firmware ("{{ info?.hostname ?? 'smart' }}") and stays so.</p>
      <form @submit.prevent="saveName">
        <label>Name<input v-model="name" type="text" autocomplete="off" spellcheck="false" autocapitalize="off"
          @input="nameTouched = true"></label>
        <div class="actions"><button class="b" type="submit">Save</button><span class="msg" :class="nameMsg.cls">{{ nameMsg.text }}</span></div>
      </form>
    </div>
    <div v-if="orientation?.supported" class="card">
      <h2>Orientation</h2>
      <p class="sub">How the panel hangs on the wall. The screen turns at once and stays so after a restart. It is the
        same setting as the eWeLink app's screen direction; the pages have a layout of their own for each.</p>
      <div class="turns" role="group" aria-label="Orientation">
        <button v-for="o in (['landscape', 'portrait'] as const)" :key="o" type="button" class="turn"
          :class="{ on: orientation.orientation === o }" :aria-pressed="orientation.orientation === o"
          :disabled="turning" @click="turn(o)">
          <i :class="o" aria-hidden="true" /><b>{{ o === 'landscape' ? 'Landscape' : 'Portrait' }}</b>
        </button>
      </div>
      <span class="msg" :class="turnMsg.cls" role="status">{{ turnMsg.text }}</span>
    </div>
    <div class="card">
      <h2>Time</h2>
      <p class="sub">The timezone sets how the panel and this page show the time. Android sets the clock from a
        time server once a day and after a restart, so a server entered here is asked from then on. Without one it asks
        pool.ntp.org (not Android's built-in one, a server in China). Android takes one server only: one entered here
        takes pool.ntp.org's place.</p>
      <form @submit.prevent="saveClock">
        <div class="row">
          <label>Timezone
            <select v-model="tz" @change="clockTouched = true">
              <option v-if="tz && !known.includes(tz)" :value="tz">{{ tz.replace(/_/g, ' ') }}</option>
              <optgroup v-for="(zones, group) in TZ_GROUPS" :key="group" :label="group">
                <option v-for="z in zones" :key="z" :value="z">{{ z.replace(/_/g, ' ') }}</option>
              </optgroup>
            </select>
          </label>
          <label>Time server<input v-model="ntp" type="text" placeholder="pool.ntp.org"
            autocomplete="off" spellcheck="false" autocapitalize="off" @input="clockTouched = true"></label>
        </div>
        <div class="actions"><button class="b" type="submit">Apply</button><span class="msg" :class="clockMsg.cls">{{ clockMsg.text }}</span></div>
      </form>
    </div>
  </section>
</template>

<style scoped>
section { display: grid; gap: 1rem }
.turns { display: grid; grid-template-columns: 1fr 1fr; gap: .6rem; max-width: 26rem; margin: .2rem 0 .4rem }
.turn { display: flex; flex-direction: column; align-items: center; justify-content: flex-end; gap: .6rem;
  min-height: 6.5rem; padding: .9rem; font: inherit; color: inherit; cursor: pointer; background: none;
  border: 1px solid var(--line); border-radius: .7rem }
.turn:hover:not(:disabled) { border-color: var(--theme) }
.turn.on { border-color: var(--theme); box-shadow: inset 0 0 0 1px var(--theme) }
.turn b { font-weight: 600; font-size: 14px }
.turn.on b { color: var(--theme) }
.turn i { display: block; border: 2px solid var(--dim); border-radius: .3rem }
.turn.on i { border-color: var(--theme) }
.turn i.landscape { width: 3.4rem; height: 1.9rem }
.turn i.portrait { width: 1.9rem; height: 3.4rem }
</style>
