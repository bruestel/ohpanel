<script setup lang="ts">
import { computed } from 'vue'
import { playing, type Parsed } from '@/melody'

/* A melody's notes as a strip, as the ESP32 page's melodyStrip: a bar for each, as long as it sounds, as high as its
   pitch among the melody's own (as the ear hears it, an octave at least); a line where it plays (`key` names it). */
const props = defineProps<{ parsed: Parsed; playKey: string }>()

const bars = computed(() => {
  const p = props.parsed
  if (p.error !== undefined) return []
  const pitches = p.notes.filter((n) => n.hz).map((n) => Math.log2(n.hz))
  const lo = Math.min(...pitches)
  const span = Math.max(1, Math.max(...pitches) - lo)
  const out: { x: string; w: string; y: string }[] = []
  let t = 0
  for (const n of p.notes) {
    if (n.hz) {
      const up = (Math.log2(n.hz) - lo) / span
      out.push({ x: (t / p.ms * 1000).toFixed(1), w: Math.max(2, n.ms / p.ms * 1000 - 1.5).toFixed(1), y: (16 - up * 15).toFixed(1) })
    }
    t += n.ms
  }
  return out
})
const here = computed(() => playing.key === props.playKey)
</script>

<template>
  <svg class="mstrip" viewBox="0 0 1000 20" preserveAspectRatio="none" aria-hidden="true">
    <rect v-for="(b, i) in bars" :key="i" :x="b.x" :width="b.w" :y="b.y" height="3" rx="1" />
    <rect v-if="here" class="cur" width="3" y="0" height="20" :x="(playing.f * 997).toFixed(1)" />
  </svg>
</template>

<style scoped>
svg.mstrip { display: block; width: 100%; height: 20px }
svg.mstrip rect { fill: var(--theme) }
svg.mstrip rect.cur { fill: var(--fg) }
</style>
