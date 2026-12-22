<script setup lang="ts">
import { computed, ref } from 'vue'
import { postJson } from '@/api'

/* A wake word of one's own (POST /api/v1/voice/wake/models): a microWakeWord model as ESPHome has it, its .json and
   its .tflite, each chosen or dropped; looked at here first, checked on the panel before it is kept. */
interface WakeModel { id: string; wake_word: string; cutoff: number; built_in: boolean }
const props = defineProps<{ models: WakeModel[] }>()
const emit = defineEmits<{ done: [models: WakeModel[], id: string] }>()

const MAX = 1024 * 1024
const dlg = ref<HTMLDialogElement | null>(null)
type Drop = { state: '' | 'ok' | 'bad'; note: string }
const jsonNote = '.json: choose or drop it here'
const modelNote = '.tflite, 1 MB at most: choose or drop it here'
const jsonDrop = ref<Drop>({ state: '', note: jsonNote })
const modelDrop = ref<Drop>({ state: '', note: modelNote })
const json = ref('')
const model = ref<Uint8Array | null>(null)
const id = ref('')
const over = ref<'' | 'json' | 'model'>('')
const msg = ref({ text: '', cls: '' })
const busy = ref(false)

function open() {
  jsonDrop.value = { state: '', note: jsonNote }
  modelDrop.value = { state: '', note: modelNote }
  json.value = ''; model.value = null; id.value = ''
  msg.value = { text: '', cls: '' }
  dlg.value?.showModal()
}
defineExpose({ open })

const builtIn = computed(() => props.models.filter((m) => m.built_in).map((m) => m.id))
const idProblem = computed(() => !id.value ? 'a name is needed'
  : !/^[a-z0-9_]{1,40}$/.test(id.value) ? 'a to z, 0 to 9 and _ only'
  : builtIn.value.includes(id.value) ? 'a built-in wake word has this name' : '')
const replaces = computed(() => !idProblem.value && props.models.some((m) => !m.built_in && m.id === id.value))
const ready = computed(() => !!json.value && !!model.value && !idProblem.value)

async function take(file: File, what: 'json' | 'model') {
  if (what === 'json') {
    const text = await file.text()
    let word = ''
    let bad = ''
    try {
      const j = JSON.parse(text)
      if (typeof j?.micro?.probability_cutoff !== 'number') bad = 'no micro.probability_cutoff: not a microWakeWord description'
      word = typeof j?.wake_word === 'string' ? j.wake_word : ''
    } catch { bad = 'not JSON' }
    json.value = bad ? '' : text
    jsonDrop.value = { state: bad ? 'bad' : 'ok', note: file.name + ': ' + (bad || (word ? '“' + word + '”' : 'a wake word')) }
    if (!bad) id.value = file.name.replace(/\.json$/i, '').toLowerCase().replace(/[^a-z0-9_]/g, '_').slice(0, 40)
  } else {
    const bytes = new Uint8Array(await file.arrayBuffer())
    // a TensorFlow Lite model says so at bytes 4 to 8
    const tfl = bytes.length > 8 && String.fromCharCode(...bytes.subarray(4, 8)) === 'TFL3'
    const bad = bytes.length > MAX ? 'larger than 1 MB' : !tfl ? 'not a TensorFlow Lite model' : ''
    model.value = bad ? null : bytes
    modelDrop.value = { state: bad ? 'bad' : 'ok', note: file.name + ': ' + (bad || Math.round(bytes.length / 1024) + ' KB') }
  }
}
function picked(ev: Event, what: 'json' | 'model') {
  const input = ev.target as HTMLInputElement
  const f = input.files?.[0]
  input.value = ''
  if (f) take(f, what)
}
function dropped(ev: DragEvent, what: 'json' | 'model') {
  over.value = ''
  const f = ev.dataTransfer?.files[0]
  if (f) take(f, what)
}

async function go() {
  if (!model.value) return
  busy.value = true
  msg.value = { text: 'Checking it on the panel…', cls: '' }
  try {
    let bin = ''
    for (let i = 0; i < model.value.length; i += 0x8000) bin += String.fromCharCode(...model.value.subarray(i, i + 0x8000))
    const models = await postJson<WakeModel[]>('/api/v1/voice/wake/models', { id: id.value, json: json.value, tflite: btoa(bin) })
    dlg.value?.close()
    emit('done', models, id.value)
  } catch (e) {
    msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <dialog ref="dlg" class="icons confirm" aria-labelledby="wakeTitle">
    <h2 id="wakeTitle">Add a wake word of your own</h2>
    <p class="sub">A microWakeWord model as ESPHome uses it: its description (.json) and the model (.tflite), both.
      The panel checks them before it keeps them.</p>
    <div class="cafiles">
      <label class="drop" :class="[jsonDrop.state, { over: over === 'json' }]" @dragover.prevent="over = 'json'"
        @dragleave="over = ''" @drop.prevent="dropped($event, 'json')">
        <input type="file" accept=".json,application/json" hidden @change="picked($event, 'json')">
        <span class="dropicon" aria-hidden="true"></span>
        <span class="droptext"><b>Description</b><small>{{ jsonDrop.note }}</small></span>
      </label>
      <label class="drop" :class="[modelDrop.state, { over: over === 'model' }]" @dragover.prevent="over = 'model'"
        @dragleave="over = ''" @drop.prevent="dropped($event, 'model')">
        <input type="file" accept=".tflite" hidden @change="picked($event, 'model')">
        <span class="dropicon" aria-hidden="true"></span>
        <span class="droptext"><b>Model</b><small>{{ modelDrop.note }}</small></span>
      </label>
      <label><span>Name on the panel</span>
        <input v-model.trim="id" type="text" spellcheck="false" placeholder="hey_genie_v3"></label>
      <small v-if="id && idProblem" class="msg err">{{ idProblem }}</small>
      <small v-else-if="replaces" class="hint">Replaces your own wake word by this name.</small>
    </div>
    <span class="msg" :class="msg.cls">{{ msg.text }}</span>
    <div class="end">
      <button class="b sec" type="button" @click="dlg?.close()">Cancel</button>
      <button class="b" type="button" :disabled="!ready || busy" @click="go">Add</button>
    </div>
  </dialog>
</template>
