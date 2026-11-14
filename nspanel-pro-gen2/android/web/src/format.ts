export const dash = '–'

/** "2 d 3 h 12 min", as the ESP32 page writes an uptime */
export function fmtUptime(s: number): string {
  const d = Math.floor(s / 86400)
  const h = Math.floor((s % 86400) / 3600)
  const m = Math.floor((s % 3600) / 60)
  return (d ? d + ' d ' : '') + (d || h ? h + ' h ' : '') + m + ' min'
}

/** "4:05" */
export function fmtDuration(s: number): string {
  s = Math.max(0, Math.round(s))
  return Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0')
}

export function fmtMb(n: number): string {
  return Math.round(n / 1048576) + ' MB'
}

/** "Sat, 14 Nov 2026, 08:20:15" in the panel's time zone, as the ESP32 page writes it */
export function fmtTime(ms: number, tz?: string): string {
  const o: Intl.DateTimeFormatOptions = {
    weekday: 'short', day: 'numeric', month: 'short', year: 'numeric',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
  }
  try {
    return new Date(ms).toLocaleString('en-GB', { ...o, timeZone: tz })
  } catch {
    return new Date(ms).toLocaleString('en-GB', o)
  }
}

export function fmtDate(ms: number): string {
  return new Date(ms).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' })
}

/* IPv6 addresses in the order the ESP32 page lists them: the one to use first. */
export function v6Kind(a: string): 'global' | 'unique-local' | 'link-local' {
  const h = a.toLowerCase()
  if (/^fe[89ab]/.test(h)) return 'link-local'
  if (/^f[cd]/.test(h)) return 'unique-local'
  return 'global'
}
const V6ORDER = { global: 0, 'unique-local': 1, 'link-local': 2 }
export function sortV6(list: string[]): string[] {
  return [...list].sort((a, b) => V6ORDER[v6Kind(a)] - V6ORDER[v6Kind(b)])
}
