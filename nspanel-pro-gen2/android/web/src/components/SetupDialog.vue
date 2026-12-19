<script setup lang="ts">
import { computed, ref } from 'vue'
import { postJson, useInfo, type PanelMode } from '@/api'

/* How OHpanel runs (PanelMode.kt): what a choice sets, asked before it is set. From the banner every page shows
   until chosen, and from Settings → Android. */
// the relays named only where the panel has them (not the first generation)
const { info } = useInfo(60000)
const relays = computed(() => (info.value?.panel?.relays ?? 0) > 0)
const emit = defineEmits<{ done: [mode: PanelMode] }>()

const dlg = ref<HTMLDialogElement | null>(null)
const mode = ref<PanelMode>('interface')
const busy = ref(false)
const msg = ref({ text: '', cls: '' })

function open(m: PanelMode) {
  mode.value = m
  msg.value = { text: '', cls: '' }
  dlg.value?.showModal()
}
defineExpose({ open })

async function apply() {
  busy.value = true
  msg.value = { text: mode.value === 'custom' ? '' : 'The eWeLink app restarts…', cls: '' }
  try {
    await postJson('/api/v1/android/mode', { mode: mode.value })
    dlg.value?.close()
    emit('done', mode.value)
  } catch (e) {
    msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <dialog ref="dlg" class="icons confirm" @cancel="busy && $event.preventDefault()">
    <template v-if="mode === 'interface'">
      <h2>OHpanel as the panel's interface</h2>
      <p>The panel shows OHpanel. The eWeLink app keeps running behind it, for Zigbee, Matter{{ relays ? ' and the relays' : '' }}.</p>
      <ul>
        <li><b>Home app</b>: OHpanel. The eWeLink app starts it after a start and on Home.</li>
        <li><b>Start screen</b>: the eWeLink app's moment after a start is black with OHpanel's logo.</li>
        <li><b>Back button</b>: OHpanel's, over other apps. The eWeLink app's is switched off.</li>
      </ul>
    </template>
    <template v-else-if="mode === 'custom'">
      <h2>Custom</h2>
      <p>Each part as you set it under Settings → Android: the Home app, the eWeLink app's start screen and the back
        button. They start as they are now; nothing changes until you change one.</p>
    </template>
    <template v-else>
      <h2>OHpanel beside eWeLink</h2>
      <p>The panel shows the eWeLink app, as before. OHpanel runs in the background: its web interface and API.</p>
      <ul>
        <li><b>Home app</b>: the eWeLink app itself.</li>
        <li><b>Start screen</b>: the eWeLink app's own.</li>
        <li><b>Back button</b>: the eWeLink app's own. OHpanel shows none.</li>
      </ul>
    </template>
    <p v-if="mode !== 'custom'" class="note">Setting it restarts the eWeLink app where something changes: Zigbee, Matter{{ relays ? ' and the relay rules' : '' }}
      pause for a few seconds. For each part set alone: Custom, under Settings → Android.</p>
    <span class="msg" :class="msg.cls">{{ msg.text }}</span>
    <div class="end">
      <button class="b sec" type="button" :disabled="busy" @click="dlg?.close()">Cancel</button>
      <button class="b" type="button" :disabled="busy" @click="apply">{{ busy ? 'Setting up…' : 'Set up' }}</button>
    </div>
  </dialog>
</template>

<style scoped>
.note { color: var(--dim) }
</style>
