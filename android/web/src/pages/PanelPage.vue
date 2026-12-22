<script setup lang="ts">
import { updating } from '@/transfer'
import { panel } from '@/panel'

/* The Panel page: the panel editor and preview (EditorFrame, framed by App.vue: the ESP32 page's, its NSPanel Pro copy
   in panel-editor/ -- the preview drawn by the panel itself, its screen, its sound, its buttons on home). Saved from
   the navbar's bar. */
</script>

<template>
  <section>
    <p v-if="panel.loadError && !updating" class="msg err">Could not load the panel's settings: {{ panel.loadError }}</p>
  </section>
</template>
