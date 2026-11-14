<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { postJson, useInfo } from '@/api'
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
</style>
