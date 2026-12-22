<script setup lang="ts">
import { computed } from 'vue'
import { useInfo } from '@/api'
import { docUrl } from '@/docs'

/* Help, as the ESP32 page's: the documentation on GitHub (this version's, docs.ts), where to ask, what this is. The links
   open in the browser; the panel itself needs no internet. */
const { info } = useInfo(30000)
const version = computed(() => info.value?.version ?? '–')
const doc = docUrl

const DOCS: [string, string, string][] = [
  ['docs/install-nspanel-pro.md', 'Installation', 'installing, updates, back to the eWeLink app, when something goes wrong'],
  ['android/README.md', 'OHpanel for the NSPanel Pro', 'how it runs beside the eWeLink app, building it'],
  ['docs/panel-config.md', 'Panel configuration', 'every page type, the home screen and the display settings, with examples'],
  ['docs/panel-config.md#nspanel-pro', 'The NSPanel Pro\'s own', 'what it does otherwise than the ESP32 NSPanel'],
  ['docs/openhab-items.md', 'openHAB items', 'the items the examples use'],
  ['docs/weather-codes.md', 'Weather codes', 'which code shows which icon'],
  ['docs/nspanel-pro-gen2.md', 'Inside the NSPanel Pro', 'its hardware, the eWeLink app, ADB, the relays'],
]
</script>

<template>
  <section>
    <div class="card">
      <h2>Documentation</h2>
      <p class="sub">On GitHub, for the version this panel runs ({{ version }}); between two releases as it is now.</p>
      <ul class="helplinks">
        <li v-for="[path, title, what] in DOCS" :key="path">
          <a :href="doc(path)" target="_blank" rel="noopener">{{ title }}</a> <span class="sub">{{ what }}</span>
        </li>
      </ul>
    </div>
    <div class="card">
      <h2>Questions and ideas</h2>
      <p class="sub">The browser opens them; the panel itself needs no internet.</p>
      <ul class="helplinks">
        <li><a href="https://community.openhab.org/t/170724" target="_blank" rel="noopener">openHAB Community</a> <span class="sub">questions, ideas, what others built</span></li>
        <li><a href="https://github.com/bruestel/ohpanel/issues" target="_blank" rel="noopener">GitHub issues</a> <span class="sub">a bug or a wish (the log under Diagnostics helps)</span></li>
      </ul>
    </div>
    <div class="card">
      <h2>About</h2>
      <p class="sub">OHpanel <b>{{ version }}</b>, an open-source app for the Sonoff NSPanel Pro that talks to openHAB
        directly.</p>
      <ul class="helplinks">
        <li><a :href="doc('')" target="_blank" rel="noopener">Source code</a></li>
        <li><a :href="doc('LICENSE')" target="_blank" rel="noopener">License</a> · <a :href="doc('THIRD-PARTY-NOTICES.md')"
          target="_blank" rel="noopener">Third-party notices</a> <span class="sub">icons, fonts, libraries</span></li>
      </ul>
    </div>
  </section>
</template>

<style scoped>
section { display: grid; gap: 1rem }
/* the ESP32 page's */
.helplinks { margin: .4rem 0 0; padding-left: 1.1rem; line-height: 1.9 }
.helplinks a { color: var(--theme) }
</style>
