<script setup lang="ts">
import DocLink from '@/components/DocLink.vue'
import { computed, onMounted, ref } from 'vue'
import { getApi, postJson, type PowerOn, type RelayModes } from '@/api'

/* Settings → Android: how the eWeLink app drives the relays, set here (RelayModes.kt): written where it keeps them,
   it restarted to take them. Edited here, set by Save. */
const saved = ref<RelayModes | null>(null)
const draft = ref<RelayModes | null>(null)
const busy = ref(false)
const msg = ref({ text: '', cls: '' })
const missing = ref(false)

async function load() {
  try {
    saved.value = await getApi<RelayModes>('/api/v1/relays/modes')
    draft.value = JSON.parse(JSON.stringify(saved.value))
  } catch {
    missing.value = true   // no relays (Gen1) or no answer: the card stays away
  }
}
onMounted(load)

const strip = (m: RelayModes | null) => m && JSON.stringify({ interlock: m.interlock, relays: m.relays.map(({ thermostat: _t, ...r }) => r) })
const dirty = computed(() => strip(draft.value) !== strip(saved.value))
const POWER: [PowerOn, string][] = [['off', 'off'], ['on', 'on'], ['stay', 'as before']]

async function save() {
  if (!draft.value) return
  busy.value = true
  msg.value = { text: 'Setting it; the eWeLink app restarts…', cls: '' }
  try {
    saved.value = await postJson<RelayModes>('/api/v1/relays/modes', draft.value)
    draft.value = JSON.parse(JSON.stringify(saved.value))
    msg.value = { text: 'Saved: the eWeLink app drives them so now.', cls: 'ok' }
  } catch (e) {
    msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    busy.value = false
  }
}
function discard() { if (saved.value) draft.value = JSON.parse(JSON.stringify(saved.value)); msg.value = { text: '', cls: '' } }
</script>

<template>
  <div v-if="!missing && draft" class="card">
    <h2>Relays<DocLink path="docs/nspanel-pro-gen2.md#the-relays" /></h2>
    <p class="sub">How the eWeLink app drives the relays: it switches them, so its rules hold however they are switched
      (here, at the panel, in its app, by Matter or Home Assistant). Set here they are written where it keeps them and
      it restarts to take them (Zigbee, Matter and the relay rules pause for a few seconds); its phone app may show
      them only after its next report.</p>
    <form @submit.prevent="save">
      <label class="check"><input v-model="draft.interlock" type="checkbox" role="switch" :disabled="busy">
        Interlock: only one relay on at a time</label>
      <p v-if="draft.interlock" class="sub note">With the interlock the eWeLink app allows no pulse and switches them off
        after a power cut.</p>
      <div v-for="(r, i) in draft.relays" :key="i" class="relay">
        <h3 class="screenh">Relay {{ i + 1 }}</h3>
        <p v-if="r.thermostat" class="sub note">Driven by the eWeLink thermostat "{{ r.thermostat }}" (set in the
          eWeLink app).</p>
        <div class="row3">
          <label class="check"><input v-model="r.pulse" type="checkbox" role="switch" :disabled="busy || draft.interlock">
            Pulse: off again after</label>
          <label class="ms">Milliseconds<input v-model.number="r.pulse_ms" type="number" min="100" max="3600000" step="100"
            :disabled="busy || !r.pulse || draft.interlock"></label>
          <label>After a power cut<select v-model="r.power_on" :disabled="busy || draft.interlock">
            <option v-for="[v, t] in POWER" :key="v" :value="v">{{ t }}</option></select></label>
        </div>
        <label class="check"><input v-model="r.separated" type="checkbox" role="switch" :disabled="busy">
          Separated from its switch on the eWeLink app's screen</label>
      </div>
      <div class="actions">
        <button class="b" type="submit" :disabled="busy || !dirty">Save</button>
        <button v-if="dirty" class="b sec" type="button" :disabled="busy" @click="discard">Discard</button>
        <span class="msg" :class="msg.cls">{{ msg.text }}</span>
      </div>
    </form>
  </div>
</template>

<style scoped>
form { display: block }
.relay { margin-top: .4rem }
.row3 { display: grid; grid-template-columns: repeat(auto-fill, minmax(12rem, 1fr)); gap: .5rem 1.25rem; align-items: end; margin: .3rem 0 .5rem }
.check { margin: .3rem 0 }
.note { margin: .2rem 0 .4rem }
.actions { margin-top: 1rem }
.screenh { margin: 1.1rem 0 .2rem; font-size: 14px }
</style>
