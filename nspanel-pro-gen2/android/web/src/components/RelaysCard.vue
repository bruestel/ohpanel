<script setup lang="ts">
import DocLink from '@/components/DocLink.vue'
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { describeMode, getApi, type RelayModes } from '@/api'
import { updating } from '@/transfer'
import DotText from '@/components/DotText.vue'

/* The relays (Gen2) as they are, followed as the panel tells a change: GET /api/v1/relays?after=<version> answers at
   the next one (up to 25 s), whoever switched. Shown only: switched elsewhere (POST /api/v1/relays, later the panel's
   own screen and openHAB). */
interface RelayState { relays: boolean[]; version: number }

const st = ref<RelayState | null>(null)
const error = ref('')
let alive = true
// how the eWeLink app drives them (changed under Settings → Android)
const modes = ref<RelayModes | null>(null)
getApi<RelayModes>('/api/v1/relays/modes').then((m) => { modes.value = m }).catch(() => {})

async function follow() {
  while (alive) {
    try {
      const after = st.value ? `?after=${st.value.version}` : ''
      st.value = await getApi<RelayState>(`/api/v1/relays${after}`)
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
  <div v-if="st?.relays.length" class="card">
    <h2>Relays<DocLink path="docs/nspanel-pro-gen2.md#the-relays" /></h2>
    <p class="sub">The panel's relays as they are, however they were switched: at the panel, in the eWeLink app, by its
      rules, Matter or Home Assistant. A change shows at once.</p>
    <div class="stats">
      <div v-for="(on, i) in st.relays" :key="i" class="stat relay">
        <b><DotText :state="on ? 'ok' : ''" :text="on ? 'on' : 'off'" /></b>
        <span>Relay {{ i + 1 }}<small v-if="modes && describeMode(modes, i)" class="mode">{{ describeMode(modes, i) }}</small></span>
      </div>
    </div>
    <p v-if="error && !updating" class="msg err">{{ error }}</p>
  </div>
</template>

<style scoped>
.relay .mode { display: block; color: var(--dim); font-size: 12px }
</style>
