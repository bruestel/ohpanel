<script lang="ts">
import { getApi } from '@/api'

/* when the panel's item list was last asked for: it fetches openHAB's anew after 5 minutes, so asked every 4 while
   the page is used (the ESP32 page's warmItems) */
let itemsWarm = 0
export function warmItems() {
  if (Date.now() - itemsWarm < 4 * 60 * 1000) return
  itemsWarm = Date.now()
  getApi('/api/v1/openhab/items?q=&type=').catch(() => { itemsWarm = 0 })
}
</script>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref } from 'vue'

/* An openHAB item's name, as the ESP32 page's itemField: typed, or picked from openHAB's items that match what is
   typed (two letters on; name or label), offered by type -- `types`, comma-separated beginnings of item types
   ("Number" is Number:Temperature too); an item typed in by hand of another type is still taken. The matches float
   under the field (above it when there is more room there) and load on as the list is scrolled. */
interface Item { name: string; label: string; type: string }
interface Found { matches: number; items: Item[] }

const props = withDefaults(defineProps<{ modelValue: string; types?: string; placeholder?: string; disabled?: boolean }>(),
  { types: '', placeholder: '', disabled: false })
const emit = defineEmits<{ (e: 'update:modelValue', v: string): void }>()

const input = ref<HTMLInputElement | null>(null)
const pop = ref<HTMLDivElement | null>(null)
const list = ref<HTMLDivElement | null>(null)
const shown = ref<Item[]>([])
const status = ref('')
const busy = ref(false)
const focus = ref(-1)
const up = ref(false)
const maxHeight = ref('')
const all = ref(false)
let timer = 0
let seq = 0
let query = ''
let matches = 0
let offset = 0
let more = false
let loading = false

const typeList = computed(() => props.types.split(',').filter(Boolean))
const filterText = computed(() => all.value ? 'All item types' : 'Only ' + typeList.value.join(' and ') + ' items')
const filterSwitch = computed(() => all.value ? 'only ' + typeList.value.join(' and ') : 'show all types')
const open = computed(() => !!status.value || shown.value.length > 0)
const hint = computed(() => props.placeholder ||
  (props.types ? typeList.value.join(' or ') + ' item' : 'openHAB item') + ': type 2 letters of its name or label')

/* below the field, or above it when there is more room there; never taller than the room it has, under the bar */
function place() {
  if (!open.value || !input.value || !pop.value) return
  const r = input.value.getBoundingClientRect()
  const bar = document.querySelector('.navbar')
  const top = bar ? bar.getBoundingClientRect().bottom : 0
  const below = window.innerHeight - r.bottom - 12
  const above = r.top - top - 12
  maxHeight.value = ''
  up.value = pop.value.offsetHeight > below && above > below
  maxHeight.value = Math.max(72, up.value ? above : below) + 'px'
}
let following = false
function say(text: string, spin = false) {
  status.value = text
  busy.value = spin
  nextTick(() => {
    if (open.value !== following) {   // follows the page while open
      following = open.value
      if (following) { window.addEventListener('scroll', place, true); window.addEventListener('resize', place) }
      else { window.removeEventListener('scroll', place, true); window.removeEventListener('resize', place) }
    }
    place()
  })
}
onBeforeUnmount(() => { window.removeEventListener('scroll', place, true); window.removeEventListener('resize', place) })

function close() { clearTimeout(timer); seq++; shown.value = []; focus.value = -1; say('') }
function take(i: Item) { emit('update:modelValue', i.name); close() }
function mark(k: number) {
  focus.value = Math.max(-1, Math.min(shown.value.length - 1, k))
  nextTick(() => { if (focus.value >= 0) list.value?.children[focus.value]?.scrollIntoView({ block: 'nearest' }) })
}
function count() {
  const exact = props.modelValue.trim() !== '' && shown.value.length === 0 && matches > 0
  say(!matches ? `No item matches “${query}”.`
    : exact ? ''
    : matches === 1 ? '1 item' : matches + ' items' + (more ? '. Scroll for more, or type more' : ''))
}
const page = (q: string, from: number, refresh: boolean) =>
  getApi<Found>('/api/v1/openhab/items?q=' + encodeURIComponent(q) + '&type=' + encodeURIComponent(all.value ? '' : props.types) +
    '&offset=' + from + (refresh ? '&refresh=1' : ''))

function search(raw: string, refresh = false) {
  clearTimeout(timer)
  const q = raw.trim()
  if (q.length < 2) { shown.value = []; focus.value = -1; more = false; say(''); return }
  const mine = ++seq
  say('Searching openHAB…', true)
  timer = window.setTimeout(async () => {
    let r: Found
    try {
      r = await page(q, 0, refresh)
    } catch {
      if (mine === seq) { shown.value = []; more = false; say('openHAB is not reachable: type the item’s name.') }
      return
    }
    if (mine !== seq) return   // typed on meanwhile
    itemsWarm = Date.now()
    const items = r.items.filter((i) => i.name !== props.modelValue.trim())
    if (!items.length && !refresh && r.matches === 0) { search(q, true); return }   // perhaps just made
    if (list.value) list.value.scrollTop = 0
    focus.value = -1
    query = q; matches = r.matches; offset = r.items.length; more = offset < matches
    shown.value = items
    count()
  }, 150)
}

/* the next matches, once the list is scrolled near its end (or the arrow key gets there) */
async function loadMore() {
  if (!more || loading) return
  loading = true
  const mine = seq
  say(shown.value.length + ' of ' + matches + ' items, loading more…', true)
  try {
    const r = await page(query, offset, false)
    if (mine !== seq) return
    offset += r.items.length
    more = r.items.length > 0 && offset < r.matches
    matches = r.matches
    shown.value = shown.value.concat(r.items.filter((i) => i.name !== props.modelValue.trim()))
    count()
  } catch {
    if (mine === seq) { more = false; count() }
  } finally {
    loading = false
  }
}
function scrolled() {
  const l = list.value
  if (l && l.scrollTop + l.clientHeight >= l.scrollHeight - 48) loadMore()
}

function typed(ev: Event) {
  const v = (ev.target as HTMLInputElement).value
  emit('update:modelValue', v)
  search(v)
}
function blurred() { window.setTimeout(close, 150) }
function focused() { warmItems(); search(props.modelValue) }
function key(ev: KeyboardEvent) {
  if (ev.key === 'ArrowDown' && shown.value.length) {
    mark(focus.value + 1)
    if (focus.value >= shown.value.length - 3) loadMore()
    ev.preventDefault()
  } else if (ev.key === 'ArrowUp' && shown.value.length) { mark(focus.value - 1); ev.preventDefault() }
  else if (ev.key === 'Enter' && focus.value >= 0) { take(shown.value[focus.value]); ev.preventDefault() }
  else if (ev.key === 'Escape') close()
}
function toggleAll() { all.value = !all.value; search(props.modelValue) }
</script>

<template>
  <div class="itemfield">
    <input ref="input" type="text" :value="modelValue" :placeholder="hint" :disabled="disabled" autocomplete="off"
      spellcheck="false" autocapitalize="off" @input="typed" @focus="focused" @blur="blurred" @keydown="key">
    <div v-show="open" ref="pop" class="itempop" :class="{ up }" :style="{ maxHeight }">
      <div v-if="types" class="itemfilter"><span>{{ filterText }}</span>
        <button type="button" class="linkish" @mousedown.prevent @click="toggleAll">{{ filterSwitch }}</button></div>
      <div v-if="status" class="itemstatus" :class="{ busy }">{{ status }}</div>
      <div ref="list" class="items" role="listbox" @scroll="scrolled">
        <div v-for="(i, k) in shown" :key="i.name" class="item" :class="{ focus: k === focus }" role="option"
          @mousedown.prevent @click="take(i)">
          <span class="in">{{ i.name }}</span><span class="it">{{ i.type }}</span><span class="il">{{ i.label || '–' }}</span>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* the ESP32 page's */
.itemfield { position: relative; min-width: 0 }
.itemfield input { width: 100% }
.items { display: grid; gap: .2rem; overflow: auto; min-height: 0 }
.item { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: .1rem .6rem; padding: .35rem .55rem;
  border: 1px solid var(--line); border-radius: .45rem; background: var(--surface2); cursor: pointer }
.item:hover, .item.focus { border-color: var(--accent) }
.itemfilter { display: flex; gap: .6rem; align-items: baseline; justify-content: space-between; padding: .35rem .6rem;
  font-size: 12px; color: var(--dim); border-bottom: 1px solid var(--line) }
.itemfilter .linkish { background: none; border: 0; padding: 0; font: inherit; color: var(--theme); cursor: pointer; text-decoration: underline }
.itempop { position: absolute; left: 0; right: 0; top: calc(100% + .25rem); z-index: 30; padding: .4rem; border: 1px solid var(--line);
  border-radius: .5rem; background: var(--surface); box-shadow: 0 8px 24px rgba(0, 0, 0, .18); display: flex; flex-direction: column }
.itempop.up { top: auto; bottom: calc(100% + .25rem) }   /* no room below: it opens upwards */
.itemstatus + .items:not(:empty) { margin-top: .35rem }
.itemstatus { font-size: 12px; color: var(--dim); display: flex; align-items: center; gap: .4rem; padding: .1rem .2rem }
.itemstatus.busy::before { content: ""; width: .8em; height: .8em; border: 2px solid var(--line); border-top-color: var(--theme);
  border-radius: 50%; animation: itemSpin .7s linear infinite; flex: none }
.item .in { font: 12px ui-monospace, Menlo, monospace; overflow-wrap: anywhere }
.item .il { font-size: .78rem; color: var(--dim); overflow-wrap: anywhere }
.item .it { grid-row: span 2; align-self: center; font-size: .72rem; color: var(--dim) }
@keyframes itemSpin { to { transform: rotate(360deg) } }
</style>
