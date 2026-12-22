import { reactive } from 'vue'

/* The ESP32 page's live rows: the values of a few rows, kept while the page is
   open (nothing is stored on the panel), drawn behind their rows over the last
   10 minutes. Each row scales to what it holds, but over no less than its own
   span, so noise stays flat. Kept in the browser (localStorage), so a reload or a
   second tab starts with what came in so far. */

export const SPARK_WINDOW_MS = 10 * 60 * 1000
export const SPARK_GAP_MS = 15 * 1000 // longer without a value: a gap (they come every 2 s)
const STORE = 'ohpanel.sparks.pro' // (its own: the page editor, the ESP32's page, keeps other rows under ohpanel.sparks)

export interface Point { t: number; v: number }
export interface Spark { span: number; fmt: (v: number) => string; data: Point[] }

export const sparks = reactive<Record<string, Spark>>({
  cpu: { span: 10, fmt: (v) => v.toFixed(0) + ' % load', data: [] },
  ram: { span: 64 * 1024 * 1024, fmt: (v) => Math.round(v / 1048576) + ' MB', data: [] },
})

try {
  const st = JSON.parse(localStorage.getItem(STORE) ?? 'null') as Record<string, Point[]> | null
  const since = Date.now() - SPARK_WINDOW_MS
  if (st) {
    for (const [k, s] of Object.entries(sparks)) {
      s.data = (Array.isArray(st[k]) ? st[k] : []).filter((p) => p && p.t >= since && typeof p.v === 'number')
    }
  }
} catch {
  /* none kept (private windows) */
}

export function sample(key: string, v: number) {
  const s = sparks[key]
  const now = Date.now()
  s.data.push({ t: now, v })
  while (s.data.length && s.data[0].t < now - SPARK_WINDOW_MS) s.data.shift()
  try {
    localStorage.setItem(STORE, JSON.stringify(Object.fromEntries(Object.entries(sparks).map(([k, x]) => [k, x.data]))))
  } catch {
    /* not kept */
  }
}

/** x: time across the row (100 wide), y: the value in the row's lower part (50 % to 92 %). */
export function sparkGeom(s: Spark, now = Date.now()) {
  const vs = s.data.map((p) => p.v)
  let lo = Math.min(...vs)
  let hi = Math.max(...vs)
  if (hi - lo < s.span) {
    const mid = (hi + lo) / 2
    lo = mid - s.span / 2
    hi = mid + s.span / 2
  }
  return { x: (t: number) => 100 - ((now - t) * 100) / SPARK_WINDOW_MS, y: (v: number) => 92 - ((v - lo) * 42) / (hi - lo) }
}

/** The line and the area under it, a gap where no value came for a while. */
export function sparkPaths(s: Spark): { line: string; area: string } {
  const g = sparkGeom(s)
  const runs: Point[][] = []
  s.data.forEach((p, i) => {
    if (!i || p.t - s.data[i - 1].t > SPARK_GAP_MS) runs.push([])
    runs[runs.length - 1].push(p)
  })
  let line = ''
  let area = ''
  for (const run of runs) {
    const pts = run.map((p) => [g.x(p.t), g.y(p.v)])
    if (pts.length === 1) pts.push([Math.min(100, pts[0][0] + 0.4), pts[0][1]])
    const d = pts.map(([x, y]) => x.toFixed(2) + ',' + y.toFixed(2)).join('L')
    line += 'M' + d
    area += 'M' + d + 'L' + pts[pts.length - 1][0].toFixed(2) + ',100L' + pts[0][0].toFixed(2) + ',100Z'
  }
  return { line, area }
}
