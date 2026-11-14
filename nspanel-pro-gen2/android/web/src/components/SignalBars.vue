<script setup lang="ts">
import { computed } from 'vue'

/* Five bars as the ESP32 page draws them, weak (two or fewer) in orange; the dBm on hovering. */
const props = defineProps<{ rssi: number | null }>()
const n = computed(() => (props.rssi == null ? 0 : [-55, -62, -69, -76, -83].filter((t) => props.rssi! >= t).length))
</script>

<template>
  <span v-if="rssi" class="bars" :class="{ weak: n <= 2 }" :title="`${rssi} dBm`" role="img"
    :aria-label="`${n} of 5 bars, ${rssi} dBm`">
    <i v-for="i in 5" :key="i" :class="{ on: i <= n }"></i>
  </span>
  <template v-else>–</template>
</template>
