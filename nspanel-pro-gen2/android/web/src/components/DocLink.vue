<script setup lang="ts">
import { docUrl } from '@/docs'

/* "Docs" beside a card's title, as the ESP32 page puts it (h2 data-doc): its part of the documentation on GitHub */
defineProps<{ path: string }>()
</script>

<template>
  <a class="doclink" :href="docUrl(path)" target="_blank" rel="noopener">Docs</a>
</template>
