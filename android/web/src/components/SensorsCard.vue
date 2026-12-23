<script setup lang="ts">
import DocLink from '@/components/DocLink.vue'
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { getApi } from '@/api'
import { updating } from '@/transfer'
import DotText from '@/components/DotText.vue'

/* What the panel senses (PanelSensors.kt; the screen's state it tells too is for the Screen settings), followed as the
   panel tells a change:
   GET /api/v1/sensors?after=<version> answers at the next one (up to 25 s). */
interface SensorState {
  near: boolean | null; lux: number | null; screen_on: boolean; brightness_pct: number | null
  auto_brightness: boolean; off_after_s: number | null; version: number
}

const st = ref<SensorState | null>(null)
const error = ref('')
let alive = true

async function follow() {
  while (alive) {
    try {
      const after = st.value ? `?after=${st.value.version}` : ''
      st.value = await getApi<SensorState>(`/api/v1/sensors${after}`)
      error.value = ''
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      await new Promise((r) => setTimeout(r, 3000))
    }
  }
}
onMounted(follow)
onBeforeUnmount(() => { alive = false })

</script>

<template>
  <div v-if="st && (st.near !== null || st.lux !== null)" class="card">
    <h2>Sensors<DocLink path="docs/nspanel-pro-gen2.md#proximity-and-light" /></h2>
    <p class="sub">What the panel senses, as it changes. The proximity sensor tells someone close to the screen; the
      panel has no motion sensor.</p>
    <div class="stats">
      <div v-if="st.near !== null" class="stat">
        <b><DotText :state="st.near ? 'ok' : ''" :text="st.near ? 'near' : 'far'" /></b><span>Proximity</span>
      </div>
      <div v-if="st.lux !== null" class="stat"><b>~{{ st.lux }} lx</b><span>Light</span></div>
    </div>
    <p v-if="error && !updating" class="msg err">{{ error }}</p>
  </div>
</template>
