<script setup lang="ts">
import { computed, ref } from 'vue'
import { SPARK_GAP_MS, SPARK_WINDOW_MS, sparkGeom, sparkPaths, sparks } from '@/sparks'
import { fmtDuration } from '@/format'

/* A status row with its recent values drawn behind it; hovering shows the
   moment under the pointer, its value in the row's place (the ESP32 page's). */
const props = defineProps<{ label: string; text: string; spark: string }>()

const s = computed(() => sparks[props.spark])
const paths = computed(() => (s.value.data.length ? sparkPaths(s.value) : null))
const past = ref<string | null>(null)
const cross = ref('')

function hover(ev: PointerEvent) {
  const row = ev.currentTarget as HTMLElement
  const r = row.getBoundingClientRect()
  const now = Date.now()
  const t = now - (1 - (ev.clientX - r.left) / r.width) * SPARK_WINDOW_MS
  let best: { t: number; v: number } | null = null
  for (const p of s.value.data) if (!best || Math.abs(p.t - t) < Math.abs(best.t - t)) best = p
  if (!best || Math.abs(best.t - t) > SPARK_GAP_MS) return leave() // over a gap: nothing
  cross.value = 'M' + sparkGeom(s.value, now).x(best.t).toFixed(2) + ',0V100'
  const ago = Math.round((now - best.t) / 1000)
  past.value = s.value.fmt(best.v) + ' · ' + (ago < 2 ? 'now' : ago < 60 ? ago + ' s ago' : fmtDuration(ago) + ' ago')
}

function leave() {
  cross.value = ''
  past.value = null
}
</script>

<template>
  <div class="stat" :class="{ live: paths }" @pointermove="paths && hover($event)" @pointerleave="leave">
    <svg v-if="paths" class="spark" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
      <path class="area" :d="paths.area" />
      <path class="line" :d="paths.line" />
      <path class="cross" :d="cross" />
    </svg>
    <b :class="{ past: past }">{{ past ?? text }}</b><span>{{ label }}</span>
  </div>
</template>
