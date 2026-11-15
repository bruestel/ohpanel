<script setup lang="ts">
/* While something is fetched: a turning ring and a word. */
defineProps<{ text?: string }>()
</script>

<template>
  <span class="loading" role="status"><i aria-hidden="true"></i>{{ text ?? 'Loading…' }}</span>
</template>

<style scoped>
.loading { display: inline-flex; align-items: center; gap: .5rem; color: var(--dim); font-size: 13px; font-weight: 400 }
.loading i { width: .9rem; height: .9rem; border-radius: 50%; border: 2px solid var(--line);
  border-top-color: var(--theme); animation: spin .8s linear infinite; flex: none }
@keyframes spin { to { transform: rotate(360deg) } }
@media (prefers-reduced-motion: reduce) { .loading i { animation-duration: 2.4s } }
</style>
