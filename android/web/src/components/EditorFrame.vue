<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { editorDialog, editorReady, editorState } from '@/panel'

/* The ESP32 page's panel editor and preview (esp32/www/index.html, served by the app at /esp32/), framed: the same editor as
   the ESP32 NSPanel's, 1:1. Embedded (?embed=nspanel-pro) it shows its panel tab alone and talks to this page: its
   configuration and whether it is unsaved (panel.ts), and from here where the frame is in view (its dialogs open
   there). The frame as high as the window's room below it, scrolling itself: its preview stands while what is set up
   beside it scrolls. Kept while other pages show (App.vue): what is unsaved stays. */
const frame = ref<HTMLIFrameElement | null>(null)
const height = ref(600)
const dim = ref(false)   // a dialog open in the editor: this page dims round it

/* What the editor shows -- "kitchen/edit/tile-3" as its own address has it after #panel/ ("" the start) -- in this
   page's address behind /panel: told by the editor as it changes (written here, no new history entry), told to it
   where the address changes otherwise (loaded again, a link, the Panel menu entry: /panel alone is the start). */
const route = useRoute()
const router = useRouter()
const atOf = (path: string) => (path.startsWith('/panel/') ? path.slice('/panel/'.length) : '')
const src = '/esp32/?embed=nspanel-pro#panel' + (atOf(route.path) ? '/' + atOf(route.path) : '')
let told = atOf(route.path)   // where the editor is, as it said (or was told)
watch(() => route.path, (p) => {
  if (p !== '/panel' && !p.startsWith('/panel/')) return
  const at = atOf(p)
  if (at === told) return
  told = at
  frame.value?.contentWindow?.postMessage({ ohpanel: true, kind: 'go', at }, location.origin)
})

function heard(ev: MessageEvent) {
  if (ev.origin !== location.origin || ev.source !== frame.value?.contentWindow) return
  const m = ev.data as { ohpanel?: boolean; kind?: string; text?: string; dirty?: boolean; error?: string; height?: number; on?: boolean; at?: string }
  if (!m || !m.ohpanel) return
  if (m.kind === 'ready') { editorReady(frame.value?.contentWindow ?? null); tellView() }
  else if (m.kind === 'state') editorState(m.text ?? '', !!m.dirty, m.error ?? '')
  else if (m.kind === 'dim') { dim.value = !!m.on; editorDialog(!!m.on) }
  else if (m.kind === 'asking') editorDialog(!!m.on)
  else if (m.kind === 'at' && typeof m.at === 'string' && m.at !== told) {
    told = m.at
    // only while the Panel page shows (the frame is kept behind the others)
    if (route.path === '/panel' || route.path.startsWith('/panel/')) router.replace(m.at ? '/panel/' + m.at : '/panel')
  }
}

/* the window's room from the frame's top down (the page around it not scrolling) */
function fit() {
  const f = frame.value
  if (!f || !f.offsetParent) return
  const top = f.getBoundingClientRect().top + window.scrollY
  height.value = Math.max(360, Math.floor(window.innerHeight - top - 40))
  tellView()
}
let sized: ResizeObserver | null = null

/* the part of the frame in view, in its own coordinates: below this page's bar, within the window */
function tellView() {
  const f = frame.value
  if (!f?.contentWindow) return
  const r = f.getBoundingClientRect()
  const bar = (document.querySelector('header.navbar') as HTMLElement | null)?.getBoundingClientRect().bottom ?? 0
  const top = Math.max(r.top, bar), bottom = Math.min(window.innerHeight, r.bottom)
  f.contentWindow.postMessage({ ohpanel: true, kind: 'view', top: top - r.top, height: Math.max(200, bottom - top) }, location.origin)
}

onMounted(() => {
  window.addEventListener('message', heard)
  window.addEventListener('scroll', tellView, { passive: true })
  window.addEventListener('resize', fit)
  // shown again (another page showed): its place known only now
  sized = new ResizeObserver(fit)
  if (frame.value) sized.observe(frame.value)
  fit()
})
onBeforeUnmount(() => {
  window.removeEventListener('message', heard)
  window.removeEventListener('scroll', tellView)
  window.removeEventListener('resize', fit)
  sized?.disconnect()
  editorReady(null)
})
</script>

<template>
  <div class="wrap">
    <!-- one element round both: App.vue's v-show hides the whole (on a component with two it does nothing) -->
    <div v-if="dim" class="dim" aria-hidden="true" />
    <iframe ref="frame" class="editor" :class="{ over: dim }" :src="src" title="Panel editor"
      :style="{ height: height + 'px' }" @load="fit" />
  </div>
</template>

<style scoped>
.editor{display:block;width:100%;border:0;background:transparent;color-scheme:normal}
.editor.over{position:relative;z-index:1001}
.dim{position:fixed;inset:0;z-index:1000;background:rgba(0,0,0,.45)}
</style>
