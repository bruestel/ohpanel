import { createApp } from 'vue'
import { createRouter, createWebHashHistory } from 'vue-router'
import App from './App.vue'
import StatusPage from './pages/StatusPage.vue'
import DevicePage from './pages/DevicePage.vue'
import AndroidPage from './pages/AndroidPage.vue'
import SecurityPage from './pages/SecurityPage.vue'
import DiagnosticsPage from './pages/DiagnosticsPage.vue'
import FirmwarePage from './pages/FirmwarePage.vue'
import PanelPage from './pages/PanelPage.vue'
import OpenhabPage from './pages/OpenhabPage.vue'
import MaintenancePage from './pages/MaintenancePage.vue'
import HelpPage from './pages/HelpPage.vue'
import SpotifyPage from './pages/SpotifyPage.vue'
import VoicePage from './pages/VoicePage.vue'
import './style.css'

/* Hash routes (#/status) as the ESP32 page has them (#status): the panel's
   server needs to know no route, and a reload stays on the page. */
const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: '/', redirect: '/status' },
    { path: '/status', component: StatusPage, meta: { title: 'Status' } },
    // behind /panel what the editor shows (#/panel/kitchen/edit/tile-3: the page, the edit mode, the part), as the
    // ESP32 page's address has it (#panel/kitchen/edit/tile-3); EditorFrame keeps the two alike
    { path: '/panel/:at(.*)*', component: PanelPage, meta: { title: 'Panel' } },
    { path: '/openhab', component: OpenhabPage, meta: { title: 'openHAB' } },
    { path: '/spotify', component: SpotifyPage, meta: { title: 'Spotify' } },
    { path: '/voice', component: VoicePage, meta: { title: 'Voice assistant' } },
    { path: '/device', component: DevicePage, meta: { title: 'Device' } },
    { path: '/security', component: SecurityPage, meta: { title: 'Security' } },
    { path: '/firmware', component: FirmwarePage, meta: { title: 'Firmware' } },
    { path: '/maintenance', component: MaintenancePage, meta: { title: 'Maintenance' } },
    { path: '/diagnostics', component: DiagnosticsPage, meta: { title: 'Diagnostics' } },
    { path: '/android', component: AndroidPage, meta: { title: 'Android' } },
    { path: '/help', component: HelpPage, meta: { title: 'Help' } },
  ],
})

/* A phone's keyboard composes each word, and v-model takes a text only once that is over: the field left, or a space. Not
   told of it, it takes each letter -- the buttons that wait for a text are ready at once, a search finds while typing. */
document.addEventListener('compositionstart', (e) => e.stopPropagation(), true)

createApp(App).use(router).mount('#app')
