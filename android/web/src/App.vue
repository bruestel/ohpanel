<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import EditorFrame from './components/EditorFrame.vue'
import { useRoute } from 'vue-router'
import { postJson, reloadPage, useInfo } from './api'
import { docsOf } from './docs'
import { follow, transfer, updating } from './transfer'
import SetupDialog from './components/SetupDialog.vue'
import { discardPanel, panel, panelDirty, savePanel } from './panel'
import logoLight from '@logo/ohpanel-logo-nspanel-pro.svg?url'
import logoDark from '@logo/ohpanel-logo-nspanel-pro-dark.svg?url'

/* The frame of the ESP32 firmware's page: the sidebar with the logo, the menu and
   the device at the bottom, the navbar with the page's title. */

const LOCK_OPEN = 'M18,8H17V6A5,5 0 0,0 7.1,5H9.2A3,3 0 0,1 15,6V8H6A2,2 0 0,0 4,10V20A2,2 0 0,0 6,22H18A2,2 0 0,0 20,20V10A2,2 0 0,0 18,8M12,17A2,2 0 1,1 12,13A2,2 0 0,1 12,17Z'

const STATUS = {
  to: '/status',
  label: 'Status',
  icon: 'M11,9H13V7H11M12,20C7.59,20 4,16.41 4,12C4,7.59 7.59,4 12,4C16.41,4 20,7.59 20,12C20,16.41 16.41,20 12,20M12,2A10,10 0 0,0 2,12A10,10 0 0,0 12,22A10,10 0 0,0 22,12A10,10 0 0,0 12,2M11,17H13V11H11V17Z',
}
// the ESP32 page's
const PANEL = {
  to: '/panel',
  label: 'Panel',
  icon: 'M19,18H5V6H19M21,4H3C1.89,4 1,4.89 1,6V18A2,2 0 0,0 3,20H21A2,2 0 0,0 23,18V6C23,4.89 22.1,4 21,4M7,8H13V13H7V8M14,8H17V10H14V8M17,11V16H14V11H17M7,14H13V16H7V14Z',
}
// the ESP32 page's stethoscope
const DIAGNOSTICS = {
  to: '/diagnostics',
  label: 'Diagnostics',
  icon: 'M19,8C19.56,8 20,8.43 20,9A1,1 0 0,1 19,10C18.43,10 18,9.55 18,9C18,8.43 18.43,8 19,8M2,2V11C2,13.96 4.19,16.5 7.14,16.91C7.76,19.92 10.42,22 13.5,22A6.5,6.5 0 0,0 20,15.5V11.81C21.16,11.39 22,10.29 22,9A3,3 0 0,0 19,6A3,3 0 0,0 16,9C16,10.29 16.84,11.4 18,11.81V15.41C18,17.91 16,19.91 13.5,19.91C11.5,19.91 9.82,18.7 9.22,16.9C12,16.3 14,13.8 14,11V2H10V5H12V11A4,4 0 0,1 8,15A4,4 0 0,1 4,11V5H6V2H2Z',
}
// the ESP32 page's question mark
const HELP = {
  to: '/help',
  label: 'Help',
  icon: 'M11,18H13V16H11V18M12,2A10,10 0 0,0 2,12A10,10 0 0,0 12,22A10,10 0 0,0 22,12A10,10 0 0,0 12,2M12,20C7.59,20 4,16.41 4,12C4,7.59 7.59,4 12,4C16.41,4 20,7.59 20,12C20,16.41 16.41,20 12,20M12,6A4,4 0 0,0 8,10H10A2,2 0 0,1 12,8A2,2 0 0,1 14,10C14,12 11,11.75 11,15H13C13,12.75 16,12.5 16,10A4,4 0 0,0 12,6Z',
}
const GEAR = 'M12,8A4,4 0 0,1 16,12A4,4 0 0,1 12,16A4,4 0 0,1 8,12A4,4 0 0,1 12,8M12,10A2,2 0 0,0 10,12A2,2 0 0,0 12,14A2,2 0 0,0 14,12A2,2 0 0,0 12,10M10,22C9.75,22 9.54,21.82 9.5,21.58L9.13,18.93C8.5,18.68 7.96,18.34 7.44,17.94L4.95,18.95C4.73,19.03 4.46,18.95 4.34,18.73L2.34,15.27C2.21,15.05 2.27,14.78 2.46,14.63L4.57,12.97L4.5,12L4.57,11L2.46,9.37C2.27,9.22 2.21,8.95 2.34,8.73L4.34,5.27C4.46,5.05 4.73,4.96 4.95,5.05L7.44,6.05C7.96,5.66 8.5,5.32 9.13,5.07L9.5,2.42C9.54,2.18 9.75,2 10,2H14C14.25,2 14.46,2.18 14.5,2.42L14.87,5.07C15.5,5.32 16.04,5.66 16.56,6.05L19.05,5.05C19.27,4.96 19.54,5.05 19.66,5.27L21.66,8.73C21.79,8.95 21.73,9.22 21.54,9.37L19.43,11L19.5,12L19.43,13L21.54,14.63C21.73,14.78 21.79,15.05 21.66,15.27L19.66,18.73C19.54,18.95 19.27,19.04 19.05,18.95L16.56,17.95C16.04,18.34 15.5,18.68 14.87,18.93L14.5,21.58C14.46,21.82 14.25,22 14,22H10M11.25,4L10.88,6.61C9.68,6.86 8.62,7.5 7.85,8.39L5.44,7.35L4.69,8.65L6.8,10.2C6.4,11.37 6.4,12.64 6.8,13.8L4.68,15.36L5.43,16.66L7.86,15.62C8.63,16.5 9.68,17.14 10.87,17.38L11.24,20H12.76L13.13,17.39C14.32,17.14 15.37,16.5 16.14,15.62L18.57,16.66L19.32,15.36L17.2,13.81C17.6,12.64 17.6,11.37 17.2,10.2L19.31,8.65L18.56,7.35L16.15,8.39C15.38,7.5 14.32,6.86 13.12,6.62L12.75,4H11.25Z'
const CHEVRON = 'M7.41,8.58L12,13.17L16.59,8.58L18,10L12,16L6,10L7.41,8.58Z'
const SETTINGS: { to: string; label: string; icon: string; box?: string; evenodd?: boolean; tag?: string }[] = [
  {
    to: '/openhab',
    label: 'openHAB',
    // the ESP32 page's openHAB logo
    box: '-19.2 -19.2 230.4 230.4',
    evenodd: true,
    icon: 'M9.932,137.039L85.042,61.873L95.98,50.935L106.919,61.873L162.364,117.318L162.283,117.598L161.189,120.819L159.948,123.963L158.553,127.033L157.017,130.028L155.62,132.452L95.98,72.812C69.957,98.855 43.935,124.897 17.912,150.939C14.907,146.513 12.116,141.955 9.932,137.039ZM95.981,0C148.849,0 191.962,43.115 191.962,95.983C191.962,148.847 148.849,191.964 95.981,191.964C67.104,191.964 41.143,179.088 23.523,158.796L26.915,155.392L29.377,152.929L31.844,150.459L34.312,147.992L34.412,147.892C49.215,165.419 71.33,176.587 95.981,176.587C140.378,176.587 176.587,140.38 176.587,95.983C176.587,51.583 140.378,15.375 95.981,15.375C51.583,15.375 15.374,51.583 15.374,95.983C15.374,101.962 16.039,107.788 17.286,113.404L11.938,118.763L4.799,125.907C1.69,116.481 0,106.426 0,95.983C0,43.115 43.113,0 95.981,0Z',
  },
  {
    to: '/device',
    label: 'Device',
    icon: 'M3 6H21V4H3C1.9 4 1 4.9 1 6V18C1 19.1 1.9 20 3 20H7V18H3V6M13 12H9V13.78C8.39 14.33 8 15.11 8 16C8 16.89 8.39 17.67 9 18.22V20H13V18.22C13.61 17.67 14 16.88 14 16S13.61 14.33 13 13.78V12M11 17.5C10.17 17.5 9.5 16.83 9.5 16S10.17 14.5 11 14.5 12.5 15.17 12.5 16 11.83 17.5 11 17.5M22 8H16C15.5 8 15 8.5 15 9V19C15 19.5 15.5 20 16 20H22C22.5 20 23 19.5 23 19V9C23 8.5 22.5 8 22 8M21 18H17V10H21V18Z',
  },
  {
    to: '/security',
    label: 'Security',
    // the ESP32 page's shield with a lock
    icon: 'M21,11C21,16.55 17.16,21.74 12,23C6.84,21.74 3,16.55 3,11V5L12,1L21,5V11M12,21C15.75,20 19,15.54 19,11.22V6.3L12,3.18L5,6.3V11.22C5,15.54 8.25,20 12,21M14.8,11V9.5C14.8,8.1 13.4,7 12,7C10.6,7 9.2,8.1 9.2,9.5V11C8.6,11 8,11.6 8,12.2V15.7C8,16.4 8.6,17 9.2,17H14.7C15.4,17 16,16.4 16,15.8V12.3C16,11.6 15.4,11 14.8,11M13.5,11H10.5V9.5C10.5,8.7 11.2,8.2 12,8.2C12.8,8.2 13.5,8.7 13.5,9.5V11Z',
  },
  {
    to: '/firmware',
    label: 'Firmware',
    // the ESP32 page's
    icon: 'M21,10.12H14.22L16.96,7.3C14.23,4.6 9.81,4.5 7.08,7.2C4.35,9.91 4.35,14.28 7.08,17C9.81,19.7 14.23,19.7 16.96,17C18.32,15.65 19,14.08 19,12.1H21C21,14.08 20.12,16.65 18.36,18.39C14.85,21.87 9.15,21.87 5.64,18.39C2.14,14.92 2.11,9.28 5.62,5.81C9.13,2.34 14.76,2.34 18.27,5.81L21,3V10.12M12.5,8V12.25L16,14.33L15.28,15.54L11,13V8H12.5Z',
  },
  {
    to: '/maintenance',
    label: 'Maintenance',
    // the ESP32 page's
    icon: 'M12,4C14.1,4 16.1,4.8 17.6,6.3C20.7,9.4 20.7,14.5 17.6,17.6C15.8,19.5 13.3,20.2 10.9,19.9L11.4,17.9C13.1,18.1 14.9,17.5 16.2,16.2C18.5,13.9 18.5,10.1 16.2,7.7C15.1,6.6 13.5,6 12,6V10.6L7,5.6L12,0.6V4M6.3,17.6C3.7,15 3.3,11 5.1,7.9L6.6,9.4C5.5,11.6 5.9,14.4 7.8,16.2C8.3,16.7 8.9,17.1 9.6,17.4L9,19.4C8,19 7.1,18.4 6.3,17.6Z',
  },
  {
    to: '/android',
    label: 'Android',
    // mdi android
    icon: 'M16.61 15.15C16.15 15.15 15.77 14.78 15.77 14.32S16.15 13.5 16.61 13.5H16.61C17.07 13.5 17.45 13.86 17.45 14.32C17.45 14.78 17.07 15.15 16.61 15.15M7.41 15.15C6.95 15.15 6.57 14.78 6.57 14.32C6.57 13.86 6.95 13.5 7.41 13.5H7.41C7.87 13.5 8.24 13.86 8.24 14.32C8.24 14.78 7.87 15.15 7.41 15.15M16.91 10.14L18.58 7.26C18.67 7.09 18.61 6.88 18.45 6.79C18.28 6.69 18.07 6.75 18 6.92L16.29 9.83C14.95 9.22 13.5 8.9 12 8.91C10.47 8.91 9 9.24 7.73 9.82L6.04 6.91C5.95 6.74 5.74 6.68 5.57 6.78C5.4 6.87 5.35 7.08 5.44 7.25L7.1 10.13C4.25 11.69 2.29 14.58 2 18H22C21.72 14.59 19.77 11.7 16.91 10.14H16.91Z',
  },
  {
    to: '/spotify',
    label: 'Spotify',
    // mdi spotify
    icon: 'M17.9,10.9C14.7,9 9.35,8.8 6.3,9.75C5.8,9.9 5.3,9.6 5.15,9.15C5,8.65 5.3,8.15 5.75,8C9.3,6.95 15.15,7.15 18.85,9.35C19.3,9.6 19.45,10.2 19.2,10.65C18.95,11 18.35,11.15 17.9,10.9M17.8,13.7C17.55,14.05 17.1,14.2 16.75,13.95C14.05,12.3 9.95,11.8 6.8,12.8C6.4,12.9 5.95,12.7 5.85,12.3C5.75,11.9 5.95,11.45 6.35,11.35C10,10.25 14.5,10.8 17.6,12.7C17.9,12.85 18.05,13.35 17.8,13.7M16.6,16.45C16.4,16.75 16.05,16.85 15.75,16.65C13.4,15.2 10.45,14.9 6.95,15.7C6.6,15.8 6.3,15.55 6.2,15.25C6.1,14.9 6.35,14.6 6.65,14.5C10.45,13.65 13.75,14 16.35,15.6C16.7,15.75 16.75,16.15 16.6,16.45M12,2A10,10 0 0,0 2,12A10,10 0 0,0 12,22A10,10 0 0,0 22,12A10,10 0 0,0 12,2Z',
  },
  {
    to: '/voice',
    label: 'Voice assistant',
    // new, still changing: marked so
    tag: 'beta',
    // mdi microphone
    icon: 'M12,2A3,3 0 0,1 15,5V11A3,3 0 0,1 12,14A3,3 0 0,1 9,11V5A3,3 0 0,1 12,2M19,11C19,14.53 16.39,17.44 13,17.93V21H11V17.93C7.61,17.44 5,14.53 5,11H7A5,5 0 0,0 12,16A5,5 0 0,0 17,11H19Z',
  },
]

const route = useRoute()
// the panel editor (EditorFrame) loaded at the first visit of the Panel page, kept from then on
const editorOpened = ref(false)
// (the Panel page with what its editor shows behind it: /panel/kitchen/edit)
const onPanel = computed(() => route.path === '/panel' || route.path.startsWith('/panel/'))
watch(onPanel, (p) => { if (p) editorOpened.value = true }, { immediate: true })
// the settings group, open while one of its pages is shown or when opened by hand
const inSettings = computed(() => SETTINGS.some((m) => m.to === route.path))
// the settings' pages in the menu: the Voice assistant page only where the panel says so (info.voice_menu: a marker
// file on it, adb shell touch /data/local/tmp/ohpanel-voice-menu) -- still in the making; its address still opens it
const settingsShown = computed(() => SETTINGS.filter((m) => m.to !== '/voice' || info.value?.voice_menu || route.path === '/voice'))
const settingsOpen = ref(inSettings.value)
watch(inSettings, (v) => { if (v) settingsOpen.value = true })
const title = computed(() => (route.meta.title as string | undefined) ?? 'OHpanel')
watch(title, (t) => (document.title = `${t} · OHpanel`), { immediate: true })

const menuOpen = ref(false)
watch(() => route.fullPath, () => (menuOpen.value = false))

// the device line at the bottom: its name and address, green while it answers
const { info, error, reload: reloadInfo } = useInfo(5000)
watch(() => info.value?.version, (v) => docsOf(v))   // the docs links: this version's
// until chosen how OHpanel runs, every page asks (the panel's screen too)
const setupDlg = ref<InstanceType<typeof SetupDialog> | null>(null)
const unset = computed(() => info.value?.setup === 'unset')
// an update running, or ended a short while ago (also after the reload into the new version): followed in the navbar
watch(() => info.value?.transfer, (t) => { if (t) follow() }, { immediate: true })
// a new app installed meanwhile: this page is still the old one in memory -- load the new one
// (with unsaved panel changes: once they are saved or discarded)
let build = 0
const newBuild = ref(false)
watch(() => info.value?.build, (b) => {
  if (!b) return
  if (build && b !== build) newBuild.value = true
  build = b
})
// nor while something is being typed or chosen (a field in use, a dialog open): what is in it counts as a change only
// once the field is left -- then it is looked at again
const editing = ref(false)
function inUse(doc: Document) {
  const a = doc.activeElement
  // (instanceof across the frame's window does not hold: by tag)
  const tag = a?.tagName ?? ''
  return !!doc.querySelector('dialog[open]') || tag === 'TEXTAREA' || tag === 'SELECT' ||
    (tag === 'INPUT' && !['radio', 'checkbox', 'button', 'submit', 'range'].includes((a as HTMLInputElement).type))
}
function busyEditing() {
  const a = document.activeElement
  // in the panel editor (its frame has the focus): a field in use or a dialog open there, not a click in its preview
  if (a instanceof HTMLIFrameElement && a.classList.contains('editor')) {
    try { return a.contentDocument ? inUse(a.contentDocument) : true } catch { return true }
  }
  return inUse(document)
}
function lookAgain() { window.setTimeout(() => { editing.value = busyEditing() }, 0) }
document.addEventListener('focusin', lookAgain)
document.addEventListener('focusout', lookAgain)
window.addEventListener('focus', lookAgain)   // back here from the editor's frame (no focusout reaches this page)
document.addEventListener('close', lookAgain, true)   // a dialog closed (close does not bubble)
watch([newBuild, panelDirty, editing], ([n, dirty]) => {
  if (!n || dirty) return
  if (busyEditing()) { editing.value = true; return }
  reloadPage()
})
const secure = location.protocol === 'https:'
const STATE_TEXT: Record<string, string> = { connected: 'connected', disconnected: 'disconnected' }
const rebooting = ref(false)
let uptimeAtReboot = 0
const accountText = computed(() => {
  if (rebooting.value) return 'rebooting…'
  if (error.value && updating.value) return 'updating…'
  if (error.value) return 'unreachable'
  const n = info.value?.net
  return n ? (STATE_TEXT[n.state] ?? n.state) : 'connecting…'
})
const accountDot = computed(() => (error.value ? (updating.value ? 'warn' : 'err') : info.value?.net.state.startsWith('connected') ? 'ok' : ''))
// restarting the panel from anywhere, as the ESP32 page's button at the end of the device line
async function reboot() {
  if (!confirm('Reboot the panel?')) return
  try {
    uptimeAtReboot = info.value?.uptime_s ?? Infinity
    await postJson('/api/v1/restart')
    rebooting.value = true
  } catch (e) {
    alert('Reboot failed: ' + (e instanceof Error ? e.message : String(e)))
  }
}
// it answers again with a shorter uptime: up after the restart
watch(info, (i) => { if (i && rebooting.value && i.uptime_s < uptimeAtReboot) rebooting.value = false })
const httpsUrl = computed(() => {
  const port = info.value?.https.port ?? 8443
  return `https://${location.hostname}:${port}/${location.hash}`
})
</script>

<template>
  <div :class="{ 'menu-open': menuOpen }" class="frame">
    <aside class="sidebar" id="sidebar">
      <RouterLink class="logo" to="/status">
        <img class="l-light" :src="logoLight" alt="OHpanel for NSPanel Pro">
        <img class="l-dark" :src="logoDark" alt="OHpanel for NSPanel Pro">
      </RouterLink>
      <nav class="menu">
        <RouterLink :to="STATUS.to" custom v-slot="{ navigate, isActive }">
          <button type="button" :aria-selected="isActive" @click="navigate">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="STATUS.icon" /></svg>{{ STATUS.label }}
          </button>
        </RouterLink>
        <RouterLink :to="PANEL.to" custom v-slot="{ navigate, isActive }">
          <button type="button" :aria-selected="isActive || onPanel" @click="navigate">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="PANEL.icon" /></svg>{{ PANEL.label }}
          </button>
        </RouterLink>
        <button class="group-head" :class="{ current: inSettings && !settingsOpen }" type="button"
          :aria-expanded="settingsOpen" aria-controls="setSub" @click="settingsOpen = !settingsOpen">
          <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="GEAR" /></svg>Settings
          <svg class="chev" viewBox="0 0 24 24" aria-hidden="true"><path :d="CHEVRON" /></svg>
        </button>
        <div v-show="settingsOpen" id="setSub" class="sub">
          <RouterLink v-for="m in settingsShown" :key="m.to" :to="m.to" custom v-slot="{ navigate, isActive }">
            <button type="button" :aria-selected="isActive" @click="navigate">
              <svg :viewBox="m.box ?? '0 0 24 24'" aria-hidden="true"><path :d="m.icon" :fill-rule="m.evenodd ? 'evenodd' : undefined" /></svg>{{ m.label }}<sup v-if="m.tag" class="menu-tag">{{ m.tag }}</sup>
            </button>
          </RouterLink>
        </div>
        <RouterLink :to="DIAGNOSTICS.to" custom v-slot="{ navigate, isActive }">
          <button type="button" :aria-selected="isActive" @click="navigate">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="DIAGNOSTICS.icon" /></svg>{{ DIAGNOSTICS.label }}
          </button>
        </RouterLink>
        <RouterLink :to="HELP.to" custom v-slot="{ navigate, isActive }">
          <button type="button" :aria-selected="isActive" @click="navigate">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="HELP.icon" /></svg>{{ HELP.label }}
          </button>
        </RouterLink>
      </nav>
      <div v-if="!secure" class="sidesec">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="LOCK_OPEN" /></svg>
        <span>Not encrypted</span>
        <a :href="httpsUrl">Use https</a>
      </div>
      <div class="account" :class="{ secure }">
        <span class="dot" :class="accountDot"></span>
        <div>
          <b>{{ info?.device ?? '–' }}</b>
          <small>{{ accountText }}</small>
        </div>
        <button class="b sec restart" type="button" title="Reboot the panel" @click="reboot">Reboot</button>
      </div>
    </aside>
    <div class="scrim" @click="menuOpen = false"></div>
    <div class="view">
      <header class="navbar" :class="{ dirty: panelDirty || panel.error }">
        <div class="navin">
          <button class="menu-btn" type="button" aria-label="Menu" aria-controls="sidebar" @click="menuOpen = !menuOpen">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3,6H21V8H3V6M3,11H21V13H3V11M3,16H21V18H3V16Z" /></svg>
          </button>
          <h1 v-show="!transfer.shown">{{ title }}</h1>
          <!-- an update in progress takes the title's place, as the ESP32 page's transfer -->
          <div v-show="transfer.shown" class="xfer" :class="{ ok: transfer.state === 'ok', err: transfer.state === 'err' }" role="status" aria-live="polite">
            <div class="xt"><b>{{ transfer.what }}</b><span>{{ transfer.how }}</span></div>
            <div class="xb"><i :style="{ width: transfer.pct + '%' }"></i></div>
          </div>
          <!-- as the ESP32 page's: the panel's changes saved from here, whichever page shows -->
          <div class="navright">
            <div v-if="panelDirty || panel.error" class="savebar" :class="{ err: panel.error }" role="status" aria-live="polite">
              <span class="dot warn" aria-hidden="true"></span>
              <span id="sbText">{{ panel.error ? 'Not saved: ' + panel.error : 'Unsaved panel changes' }}</span>
              <button class="b sec" type="button" :disabled="panel.busy" @click="discardPanel">Discard</button>
              <button class="b" type="button" :disabled="panel.busy || (transfer.shown && transfer.state === 'run')" @click="savePanel">Save</button>
            </div>
          </div>
        </div>
      </header>
      <div v-if="unset" class="setup-banner" role="alert">
        <div><b>OHpanel is not set up yet.</b> <span>How should it run on the panel?</span></div>
        <div class="setup-actions">
          <button class="b" type="button" @click="setupDlg?.open('interface')">As the panel's interface</button>
          <button class="b sec" type="button" @click="setupDlg?.open('beside')">Beside eWeLink</button>
          <button class="b sec" type="button" @click="setupDlg?.open('custom')">Custom</button>
        </div>
      </div>
      <SetupDialog ref="setupDlg" @done="reloadInfo" />
      <main :class="{ wide: onPanel }">
        <!-- the ESP32's panel editor, framed once the Panel page was opened, and kept (hidden elsewhere) -->
        <EditorFrame v-if="editorOpened" v-show="onPanel" />
        <RouterView />
      </main>
    </div>
  </div>
</template>

<style>
/* until chosen how OHpanel runs: under the navbar, on every page */
.setup-banner { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: .6rem 1rem;
  box-sizing: border-box; width: min(54rem, calc(100% - 2rem)); margin: 1rem auto 0; padding: .8rem 1rem; border-radius: .8rem; font-size: 14px;
  background: color-mix(in srgb, var(--warn) 16%, var(--bar)); border: 1px solid color-mix(in srgb, var(--warn) 55%, transparent) }
.setup-banner b { font-weight: 600 }
.setup-actions { display: flex; flex-wrap: wrap; gap: .5rem }
/* the ESP32 page draws the logo inline; here it is an <img> of logo/'s files */
.logo img { display: block; width: 100%; height: auto }
.logo .l-dark { display: none }
@media (prefers-color-scheme: dark) { .logo .l-light { display: none } .logo .l-dark { display: block } }
/* the ESP32 page sets menu-open on <body>; here it is the frame's class */
@media (max-width: 960px) {
  .menu-open .sidebar { transform: none; box-shadow: 0 0 24px rgba(0, 0, 0, .3) }
  .menu-open .scrim { display: block; position: fixed; inset: 0; z-index: 25; background: rgba(0, 0, 0, .3) }
}
.menu-tag { margin-left: -.65rem; font-size: .62em; font-weight: 700; letter-spacing: .05em; text-transform: uppercase; color: inherit; opacity: .75; position: relative; top: -.6em; }
</style>
