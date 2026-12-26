<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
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
    await loadLists()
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
    // (the browser may never leave: loading stopped, or the address opened elsewhere)
    setTimeout(() => (busy.value = false), 5000)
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

/* The playlists the panel shows beside an account's own: Spotify's, there once they were played, and any by its link. */
interface Playlist { uri: string; name: string; by: string; cover: string }
const lists = ref<Record<string, Playlist[]>>({})
const listFor = ref('')
const link = ref('')
const adding = ref(false)
const listMsg = ref({ text: '', cls: '' })
async function loadLists() {
  const accounts = data.value?.accounts ?? []
  if (!accounts.some((a) => a.id === listFor.value)) listFor.value = accounts[0]?.id ?? ''
  try { lists.value = await getApi<Record<string, Playlist[]>>('/api/v1/spotify/playlists') } catch (e) { listMsg.value = failed(e) }
}
async function addList() {
  adding.value = true
  listMsg.value = { text: 'Adding…', cls: '' }
  try {
    const r = await postJson<{ name: string }>('/api/v1/spotify/playlists', { account: listFor.value, link: link.value.trim() })
    link.value = ''
    listMsg.value = { text: `${r.name} is added.`, cls: 'ok' }
    await loadLists()
  } catch (e) { listMsg.value = failed(e) }
  adding.value = false
}
async function removeList(p: Playlist) {
  try {
    await postJson('/api/v1/spotify/playlists/remove', { account: listFor.value, uri: p.uri })
    listMsg.value = { text: `${p.name || 'The playlist'} is removed.`, cls: 'ok' }
    await loadLists()
  } catch (e) { listMsg.value = failed(e) }
}

const DAY = 86400000
function until(a: Account): { state: 'ok' | 'warn' | 'err'; text: string } {
  if (a.login_needed) return { state: 'err', text: 'The login has ended' }
  const days = Math.max(0, Math.floor((a.expires - Date.now()) / DAY))
  const date = new Date(a.expires).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' })
  return { state: days <= 14 ? 'warn' : 'ok', text: `Logged in until ${date}` + (days <= 14 ? ` (${days === 1 ? '1 day' : days + ' days'} left)` : '') }
}
/* The speakers the page plays on: found by themselves in the panel's network, else by the address of one. */
const speakers = ref<{ address: string; rooms: string[] } | null>(null)
const address = ref('')
const spMsg = ref({ text: '', cls: '' })
const looking = ref(false)
async function loadSpeakers() {
  looking.value = true
  try {
    speakers.value = await getApi<{ address: string; rooms: string[] }>('/api/v1/spotify/speakers')
    address.value = speakers.value.address
  } catch (e) { spMsg.value = failed(e) }
  looking.value = false
}
async function saveSpeaker() {
  spMsg.value = { text: '', cls: '' }
  try {
    await postJson('/api/v1/spotify/speakers', { address: address.value.trim() })
    await loadSpeakers()
    if (!spMsg.value.text) spMsg.value = speakers.value?.rooms.length ? { text: 'Saved.', cls: 'ok' } : { text: 'Saved, but no speaker answers.', cls: 'err' }
  } catch (e) { spMsg.value = failed(e) }
}

const ready = computed(() => !!data.value?.client_id)

/* Back with the browser's button instead of a login: it shows the page as it was left, the buttons still off. */
function shown(e: PageTransitionEvent) {
  if (!e.persisted) return
  busy.value = false
  void load()
}

onMounted(async () => { addEventListener('pageshow', shown); void loadSpeakers(); await finish(); await load() })
onBeforeUnmount(() => removeEventListener('pageshow', shown))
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

    <div v-if="data?.accounts.length" class="card">
      <h2>More playlists</h2>
      <p class="sub">An account's own playlists are on the panel by themselves. Those Spotify makes (Discover Weekly, Made for you) it
        does not list to other apps: each is added here a few minutes after it was played, or at once by its link. Anyone else's
        playlist can be added by its link too.</p>
      <label v-if="data.accounts.length > 1">Account<select v-model="listFor">
        <option v-for="a in data.accounts" :key="a.id" :value="a.id">{{ a.name }}</option></select></label>
      <div v-for="p in lists[listFor]" :key="p.uri" class="acc list">
        <img v-if="p.cover" :src="p.cover" alt="" referrerpolicy="no-referrer" loading="lazy"><span v-else class="face" aria-hidden="true">♪</span>
        <div><b>{{ p.name || 'Spotify playlist' }}</b><small>{{ p.by }}</small></div>
        <button class="b sec" type="button" :aria-label="`Remove ${p.name || 'Spotify playlist'}`" @click="removeList(p)">Remove</button>
      </div>
      <p v-if="lists[listFor] && !lists[listFor]!.length" class="dim">None yet.</p>
      <form class="add" @submit.prevent="addList">
        <label>Link to a playlist<input v-model="link" type="text" autocomplete="off" spellcheck="false" autocapitalize="off"
          placeholder="https://open.spotify.com/playlist/…"></label>
        <p class="sub note">In Spotify: Share → Copy link to playlist. One that is removed stays away, also when it is played again, until
          it is added by its link.</p>
        <div class="actions"><button class="b" type="submit" :disabled="adding || !link.trim()">Add</button><span class="msg" :class="listMsg.cls" role="status">{{ listMsg.text }}</span></div>
      </form>
    </div>

    <div class="card">
      <h2>Sonos speakers</h2>
      <p class="sub">The Spotify page plays on the Sonos speakers of your home, listed here, with the Spotify account set up in the
        Sonos app, whichever account chose the music. It also offers the Spotify Connect devices each account is logged in
        on at the moment (a computer, a phone, a television).</p>
      <p class="rooms"><DotText v-if="speakers && !looking" :state="speakers.rooms.length ? 'ok' : 'warn'"
        :text="speakers.rooms.length ? speakers.rooms.join(', ') : 'No speaker found'" /><template v-else-if="looking">Looking for speakers…</template></p>
      <form @submit.prevent="saveSpeaker">
        <label>Address of a speaker (only if none is found)<input v-model="address" type="text" autocomplete="off" spellcheck="false"
          autocapitalize="off" placeholder="found automatically"></label>
        <p class="sub note">For speakers in another network than the panel: the IP address of any one of them, it names all others. In the
          Sonos app it is under About my system.</p>
        <div class="actions"><button class="b" type="submit" :disabled="looking">Save</button><span class="msg" :class="spMsg.cls" role="status">{{ spMsg.text }}</span></div>
      </form>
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
.list img, .list .face { border-radius: 4px }
form.add { margin-top: 1rem }
.card > .actions { margin-top: 1rem }
p.note { margin: 1rem 0 0 }
.rooms { margin: 0 0 1rem; font-size: 14px }
.rooms :deep(.dot) { display: inline-block; margin-right: .4rem; vertical-align: .05em }
form p.note { margin: .4rem 0 0 }
</style>
