<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getApi, postJson } from '@/api'
import { REPO } from '@/docs'
import DotText from '@/components/DotText.vue'
import LoadingNote from '@/components/LoadingNote.vue'

/* Settings → Spotify: the household's own Spotify app (its client ID) and the accounts logged in with it
   (SpotifyAccounts.kt). A login goes to Spotify and comes back over OHpanel's page on the web (site/spotify), as
   Spotify takes no address of a home network, to #spotify?state=...&code=...: handed to the panel here. */

interface Account { id: string; name: string; image: string; expires: number; login_needed: boolean }
interface Answer { client_id: string; redirect_uri: string; accounts: Account[] }

const route = useRoute()
const router = useRouter()
const data = ref<Answer | null>(null)
const clientId = ref('')
const appMsg = ref({ text: '', cls: '' })
const msg = ref({ text: '', cls: '' })
const busy = ref(false)
const copied = ref(false)
const failed = (e: unknown) => ({ text: e instanceof Error ? e.message : String(e), cls: 'err' })

async function load() {
  try {
    data.value = await getApi<Answer>('/api/v1/spotify')
    clientId.value = data.value.client_id
  } catch (e) { msg.value = failed(e) }
}

async function saveApp() {
  const id = clientId.value.trim()
  const had = data.value
  if (had && id !== had.client_id && had.accounts.length &&
    !confirm(id ? 'With another client ID every account has to be logged in again. Change it?'
      : 'Without a client ID the accounts are removed from this panel. Go on?')) return
  try {
    await postJson('/api/v1/spotify', { client_id: id })
    await load()
    appMsg.value = { text: 'Saved.', cls: 'ok' }
  } catch (e) { appMsg.value = failed(e) }
}

async function login() {
  busy.value = true
  try {
    const r = await postJson<{ url: string }>('/api/v1/spotify/login', { origin: location.origin })
    location.href = r.url
  } catch (e) { msg.value = failed(e); busy.value = false }
}

/* Back from Spotify: its answer to the panel, and out of the address (a reload would hand it over again). */
async function finish() {
  const q = (k: string) => (typeof route.query[k] === 'string' ? (route.query[k] as string) : '')
  const answer = { state: q('state'), code: q('code'), error: q('error') }
  if (!answer.state) return
  await router.replace('/spotify')
  busy.value = true
  msg.value = { text: 'Logging in…', cls: '' }
  try {
    const r = await postJson<{ name: string }>('/api/v1/spotify/finish', answer)
    msg.value = { text: `${r.name} is logged in.`, cls: 'ok' }
  } catch (e) { msg.value = failed(e) }
  busy.value = false
}

async function remove(a: Account) {
  if (!confirm(`Remove ${a.name} from this panel?`)) return
  try {
    await postJson('/api/v1/spotify/remove', { id: a.id })
    msg.value = { text: `${a.name} is removed.`, cls: 'ok' }
    await load()
  } catch (e) { msg.value = failed(e) }
}

async function copy() {
  // (the clipboard is there over https only; over http the address is marked to copy by hand)
  try { await navigator.clipboard.writeText(data.value!.redirect_uri); copied.value = true; setTimeout(() => (copied.value = false), 2000) }
  catch { getSelection()?.selectAllChildren(document.getElementById('spRedirect')!) }
}

const DAY = 86400000
function until(a: Account): { state: 'ok' | 'warn' | 'err'; text: string } {
  if (a.login_needed) return { state: 'err', text: 'The login has ended' }
  const days = Math.max(0, Math.floor((a.expires - Date.now()) / DAY))
  const date = new Date(a.expires).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' })
  return { state: days <= 14 ? 'warn' : 'ok', text: `Logged in until ${date}` + (days <= 14 ? ` (${days === 1 ? '1 day' : days + ' days'} left)` : '') }
}
const ready = computed(() => !!data.value?.client_id)

onMounted(async () => { await finish(); await load() })
</script>

<template>
  <section>
    <div class="card">
      <h2>Your Spotify app</h2>
      <p class="sub">Spotify lets a panel in only with an app of your own, made once and used for all your panels. It is
        free, but its owner needs Spotify Premium.</p>
      <ol>
        <li>Open <a href="https://developer.spotify.com/dashboard" target="_blank" rel="noopener">Spotify's developer
          dashboard</a> and create an app, with "Web API" ticked.</li>
        <li>Enter this as its Redirect URI:
          <span class="uri"><code id="spRedirect">{{ data?.redirect_uri }}</code>
            <button class="b sec" type="button" :disabled="!data" @click="copy">{{ copied ? 'Copied' : 'Copy' }}</button></span></li>
        <li>Add everyone else who should log in under User Management, with their Spotify name and e-mail.</li>
        <li>Copy the app's client ID here. The client secret is not needed.</li>
      </ol>
      <form @submit.prevent="saveApp">
        <label>Client ID<input v-model="clientId" type="text" autocomplete="off" spellcheck="false" autocapitalize="off"
          :disabled="!data"></label>
        <div class="actions"><button class="b" type="submit" :disabled="!data">Save</button><span class="msg" :class="appMsg.cls" role="status">{{ appMsg.text }}</span></div>
      </form>
    </div>

    <div class="card">
      <h2>Accounts</h2>
      <p class="sub">Whose playlists and albums the panel shows. The login happens at Spotify, the panel never sees a
        password. Spotify ends every login after 180 days, then it has to be done again.</p>
      <LoadingNote v-if="!data && !msg.text" />
      <div v-for="a in data?.accounts" :key="a.id" class="acc">
        <img v-if="a.image" :src="a.image" alt="" referrerpolicy="no-referrer"><span v-else class="face" aria-hidden="true">{{ a.name.slice(0, 1).toUpperCase() }}</span>
        <div><b>{{ a.name }}</b><small><DotText v-bind="until(a)" /></small></div>
        <button v-if="until(a).state !== 'ok'" class="b" type="button" :disabled="busy" @click="login">Log in again</button>
        <button class="b sec" type="button" :disabled="busy" @click="remove(a)">Remove</button>
      </div>
      <p v-if="data && !data.accounts.length" class="dim">{{ ready ? 'No account yet.' : 'Save the client ID first.' }}</p>
      <div class="actions">
        <button class="b" type="button" :disabled="!ready || busy" @click="login">Add an account</button>
        <span class="msg" :class="msg.cls" role="status">{{ msg.text }}</span>
      </div>
      <p class="sub note">Spotify sends you back over a <a :href="REPO + '/blob/main/site/spotify/index.html'" target="_blank"
        rel="noopener">page of OHpanel</a>, as it accepts no address in a home network. Removing an account deletes its login
        from this panel; the permission itself is withdrawn in
        <a href="https://www.spotify.com/account/apps/" target="_blank" rel="noopener">your Spotify account</a>.</p>
    </div>
  </section>
</template>

<style scoped>
section { display: grid; gap: 1rem }
ol { margin: 0 0 1rem; padding-left: 1.3rem; display: grid; gap: .45rem; font-size: 13.5px; line-height: 1.5 }
.uri { display: flex; flex-wrap: wrap; align-items: center; gap: .5rem; margin-top: .3rem }
.uri code { overflow-wrap: anywhere; min-width: 0 }
.acc { display: flex; flex-wrap: wrap; align-items: center; gap: .6rem .75rem; padding: .7rem 0; border-bottom: 1px solid var(--line) }
.acc > div { flex: 1 1 9rem; min-width: 0; overflow-wrap: anywhere }
.acc small { display: block; color: var(--dim) }
.acc img, .face { width: 2.4rem; height: 2.4rem; border-radius: 50%; object-fit: cover; flex: none }
.face { display: grid; place-items: center; background: var(--line); font-weight: 600 }
.acc :deep(.dot) { display: inline-block; margin-right: .4rem; vertical-align: .05em }
.card > .actions { margin-top: 1rem }
p.note { margin: 1rem 0 0 }
</style>
