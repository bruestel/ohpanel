<script setup lang="ts">
/* A value with a coloured dot before it (the ESP32 page's withDot): ok, warn, err or none. */
defineProps<{ state?: 'ok' | 'warn' | 'err' | ''; text: string }>()
</script>

<template><i v-if="state" class="dot" :class="state" aria-hidden="true"></i>{{ text }}</template>
