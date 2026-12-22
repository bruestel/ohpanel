<script setup lang="ts">
import { computed, ref } from 'vue'
import { apiUrl, postJson, useInfo } from '@/api'
import { loadPanel } from '@/panel'

/* Settings → Maintenance, as the ESP32 page's: a backup of everything OHpanel is set up with (the ESP32's format: a
   backup of one panel goes to the other), restoring one, a reboot and the factory reset. What the NSPanel Pro has
   otherwise: no WiFi or temperature sensor of OHpanel's; how OHpanel runs and ADB go with the backup and stay at a
   reset. */
const { info } = useInfo(5000)

// ---- backup
const withPanel = ref(true)
const secrets = ref(true)
function download() {
  const a = document.createElement('a')
  a.href = apiUrl('/api/v1/backup?panel=' + (withPanel.value ? 1 : 0) + '&secrets=' + (secrets.value ? 1 : 0))
  a.click()
}

// ---- restore: what a backup holds, before it is imported
// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Json = Record<string, any>
const backup = ref<Json | null>(null)
const summary = ref<string[]>([])
const msg = ref({ text: '', cls: '' })
const busy = ref(false)
async function picked(ev: Event) {
  backup.value = null
  summary.value = []
  msg.value = { text: '', cls: '' }
  const file = (ev.target as HTMLInputElement).files?.[0]
  if (!file) return
  let b: Json
  try { b = JSON.parse(await file.text()) } catch { msg.value = { text: 'Not a JSON file.', cls: 'err' }; return }
  if (!b || typeof b.ohpanel_backup !== 'number') {
    msg.value = {
      text: (b && b.version !== undefined && b.pages !== undefined) || (b && b.home)
        ? 'This is a panel configuration, not a backup.' : 'Not an OHpanel backup.',
      cls: 'err',
    }
    return
  }
  const items: string[] = []
  const has = (v: unknown) => v !== undefined && v !== null
  if (b.device?.name) items.push('Device name: ' + b.device.name)
  if (b.openhab?.url) items.push('openHAB: ' + b.openhab.url + (has(b.openhab.token) ? ', with the token' : ''))
  if (b.auth) items.push('Password protection: ' + (b.auth.enabled ? 'on' : 'off') + (has(b.auth.hash) ? ', with the password' : ''))
  if (b.clock) items.push('Time: ' + (b.clock.tz_name || '') + (b.clock.ntp_server ? ', server ' + b.clock.ntp_server : ''))
  if (b.nspanel_pro) items.push('How OHpanel runs: ' + b.nspanel_pro.mode + (b.nspanel_pro.adb ? ', ADB ' + (b.nspanel_pro.adb.enabled ? 'on' : 'off') : ''))
  const v = b.nspanel_pro?.voice
  if (v?.provider || v?.server) items.push('Voice assistant: ' + [v.provider || 'ohpanel-voice', v.server].filter(Boolean).join(', '))
  if (b.wifi?.ssid) items.push('WiFi "' + b.wifi.ssid + '": not taken, the NSPanel Pro\'s network is set in Android')
  items.push(b.panel ? 'The panel configuration (' + ((b.panel.pages || []).length) + ' pages)' : 'No panel configuration (yours stays)')
  summary.value = items
  backup.value = b
  msg.value = { text: 'From ' + (b.model ? b.model + ', ' : '') + 'firmware ' + (b.firmware || '?') + '.', cls: '' }
}
async function restore() {
  if (!backup.value) return
  if (!confirm('Import this backup? The settings it holds replace the current ones and the panel reboots.')) return
  busy.value = true
  msg.value = { text: 'Importing…', cls: '' }
  try {
    const r = await postJson<{ skipped?: string[] }>('/api/v1/backup', backup.value)
    const skipped = (r.skipped || []).filter((x) => !x.startsWith('the panel configuration'))
    msg.value = { text: 'Imported, the panel reboots' + (skipped.length ? '. Not taken: ' + skipped.join('; ') : '') + '.', cls: skipped.length ? 'err' : 'ok' }
    // (none in the backup: what is being edited stays)
    if (backup.value && 'panel' in backup.value) loadPanel().catch(() => {})
  } catch (e) {
    msg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
    busy.value = false
  }
}

// ---- reboot & reset
const xMsg = ref({ text: '', cls: '' })
async function reboot() {
  if (!confirm('Reboot the panel?')) return
  try { await postJson('/api/v1/restart'); xMsg.value = { text: 'Rebooting…', cls: 'ok' } }
  catch (e) { xMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' } }
}
/* the wipe (the ESP32's factory reset): a dialog that says what goes -- and asks whether how OHpanel is set in
   Android goes too --, offers a backup and erases only once the device's name is typed (as deleting a repository on
   GitHub asks for its name) */
const dlg = ref<HTMLDialogElement | null>(null)
const confirmText = ref('')
const resetBusy = ref(false)
const resetMsg = ref({ text: '', cls: '' })
const android = ref(false)
const resetName = computed(() => info.value?.device || 'ohpanel')
function openReset() {
  confirmText.value = ''
  android.value = false
  resetMsg.value = { text: '', cls: '' }
  dlg.value?.showModal()
}
function fullBackup() {
  const a = document.createElement('a')
  a.href = apiUrl('/api/v1/backup?panel=1&secrets=1')
  a.click()
  resetMsg.value = { text: 'Download started.', cls: 'ok' }
}
async function reset() {
  if (confirmText.value.trim() !== resetName.value) return
  resetBusy.value = true
  try {
    const r = await postJson<{ ok: boolean; error?: string }>('/api/v1/reset', { android: android.value })
    dlg.value?.close()
    xMsg.value = r.ok ? { text: 'Wiped, rebooting.', cls: 'ok' } : { text: `Rebooting, but not everything was wiped: ${r.error}`, cls: 'err' }
  } catch (e) {
    resetMsg.value = { text: e instanceof Error ? e.message : String(e), cls: 'err' }
  } finally {
    resetBusy.value = false
  }
}
</script>

<template>
  <section>
    <div class="card">
      <h2>Backup</h2>
      <p class="sub">Everything OHpanel is set up with, in one file: device name, password protection, openHAB, time,
        https, how OHpanel runs (with ADB) and the voice assistant; ticked, also the panel configuration and the passwords. A backup of the
        ESP32 NSPanel goes in too, and the other way round.</p>
      <label class="check"><input v-model="withPanel" type="checkbox" role="switch"> The panel configuration
        (pages, home screen, display)</label>
      <label class="check" style="margin-top:.35rem"><input v-model="secrets" type="checkbox" role="switch"> Passwords and
        token (openHAB token, the web password)</label>
      <p v-if="secrets" class="msg err">A file with passwords opens your openHAB: keep it safe.</p>
      <div class="actions">
        <button class="b" type="button" @click="download">Download backup</button>
      </div>
      <h3 class="subh">Restore</h3>
      <p class="sub">What the backup holds replaces the settings; passwords and a panel configuration it does not
        hold stay as they are. The panel reboots afterwards.</p>
      <div class="actions">
        <input type="file" accept=".json,application/json" @change="picked">
        <button class="b sec" type="button" :disabled="!backup || busy" @click="restore">Import</button>
        <span class="msg" :class="msg.cls">{{ msg.text }}</span>
      </div>
      <ul v-if="summary.length" class="sub bsum"><li v-for="t in summary" :key="t">{{ t }}</li></ul>
    </div>
    <div class="card">
      <h2>Reboot &amp; wipe</h2>
      <p class="sub">Wiping erases OHpanel's password, openHAB settings, device name and the panel configuration,
        and if chosen how OHpanel is set in Android; it asks once more, with a backup to download first.</p>
      <div class="actions">
        <button class="b sec" type="button" @click="reboot">Reboot</button>
        <button class="b danger" type="button" @click="openReset">Wipe…</button>
        <span class="msg" :class="xMsg.cls">{{ xMsg.text }}</span>
      </div>
    </div>

    <dialog ref="dlg" class="icons confirm" aria-labelledby="resetTitle">
      <h2 id="resetTitle">Wipe OHpanel's settings</h2>
      <p>This erases what OHpanel keeps:</p>
      <ul>
        <li>the password protecting this page</li>
        <li>the openHAB connection and its token</li>
        <li>device name, timezone, time server</li>
        <li>the voice assistant: its provider and settings</li>
        <li>a server certificate of your own (the panel's own CA stays)</li>
        <li><b>the panel configuration</b>: pages, home screen, display settings</li>
      </ul>
      <label class="check"><input v-model="android" type="checkbox" role="switch"> Also how OHpanel is set in
        Android</label>
      <p class="sub">{{ android
        ? 'The eWeLink app as without OHpanel: its own start app, start screen and back button, its screen settings back to it; OHpanel\'s back button off. OHpanel stays installed and asks again how it runs when it is opened.'
        : 'How OHpanel runs stays: the eWeLink app keeps starting it, with the start screen and back button as set.' }}
        ADB stays on either way, the way back to the panel; so do "Always use https" and the names the certificate
        covers, as on the ESP32. The panel reboots.</p>
      <div class="actions">
        <button class="b sec" type="button" @click="fullBackup">Download a backup</button>
        <span class="msg" :class="resetMsg.cls">{{ resetMsg.text }}</span>
      </div>
      <p class="sub">Everything, the passwords too, to load again later (Maintenance &rarr; Backup &rarr; Import).</p>
      <label><span>Type <b>{{ resetName }}</b> to confirm</span>
        <input v-model="confirmText" type="text" autocomplete="off" spellcheck="false" autocapitalize="off"
          @keydown.enter="confirmText.trim() === resetName && reset()"></label>
      <div class="end">
        <button class="b sec" type="button" @click="dlg?.close()">Cancel</button>
        <button class="b danger" type="button" :disabled="confirmText.trim() !== resetName || resetBusy" @click="reset">Wipe</button>
      </div>
    </dialog>
  </section>
</template>

<style scoped>
section { display: grid; gap: 1rem }
/* the ESP32 page's */
.subh { margin: 1.2rem 0 .2rem; font-size: 14px }
.bsum { margin: .5rem 0 0; padding-left: 1.2rem; line-height: 1.6 }
.actions input[type=file] { max-width: 100% }
</style>
