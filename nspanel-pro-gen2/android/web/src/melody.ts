import { reactive } from 'vue'
import { postJson } from './api'

/* display.sound's tones and melodies, as the ESP32 page has them (www/index.html: TONES, VOLUMES, NOTE_TONES,
   MELODIES, parseMelody); the panel plays them (Sound.kt, the same rules and messages). */

export const TONES: [string, string][] = [['', 'none'], ['click', 'click (soft)'], ['tick', 'tick (bright)'], ['beep', 'beep'],
  ['double', 'two beeps'], ['triple', 'three beeps'], ['rising', 'rising'], ['falling', 'falling'],
  ['ding-dong', 'ding-dong'], ['alarm', 'alarm']]
export const VOLUMES = {
  touch_volume: { label: 'Touch volume', dflt: 12, example: 'Panel_Touch_Volume' },
  notification_volume: { label: 'Notification volume', dflt: 65, example: 'Panel_Notification_Volume' },
}
export type VolumeKey = keyof typeof VOLUMES
/* the notifications' tones when none is set; "none" silences one */
export const NOTE_TONES: Record<string, string> = { info: 'rising', warning: 'falling', alert: 'alarm' }
export const LEVEL_NAMES: Record<string, string> = { info: 'Info', warning: 'Warning', alert: 'Alert' }

/* melodies to start one's own from: public domain tunes only -- its title, where it comes from, the melody */
export const MELODIES: [string, string, string][] = [
  ['Korobeiniki', 'Russian folk song', 'korobeiniki:d=4,o=6,b=150:e,8b5,8c,d,8c,8b5,a5,8a5,8c,e,8d,8c,b5.,8c,d,e,c,' +
   'a5,a5,p,8p,d,8f,a,8g,8f,e.,8c,e,8d,8c,b5,8b5,8c,d,e,c,a5,a5,p'],
  ['Für Elise', 'Beethoven', 'fur_elise:d=8,o=6,b=140:e7,d#7,e7,d#7,e7,b,d7,c7,4a,p,c,e,a,4b,p,e,g#,b,4c7,p,e,' +
   'e7,d#7,e7,d#7,e7,b,d7,c7,4a,p,c,e,a,4b,p,e,c7,b,2a'],
  ['Ode to Joy', 'Beethoven', 'ode_to_joy:d=4,o=6,b=120:e,e,f,g,g,f,e,d,c,c,d,e,e.,8d,2d,e,e,f,g,g,f,e,d,c,c,d,e,' +
   'd.,8c,2c'],
  ['In the Hall of the Mountain King', 'Grieg', 'mountain_king:d=8,o=6,b=120:a5,b5,c,d,e,c,4e,d#,b5,4d#,d,a#5,4d,' +
   'a5,b5,c,d,e,c,e,a,g,e,c,e,4g'],
  ['The Entertainer', 'Joplin', 'entertainer:d=8,o=6,b=140:d,d#,e,4c7,e,4c7,e,2c.7,c7,d7,d#7,e7,c7,d7,4e7,b,4d7,' +
   '2c7'],
  ['Westminster chimes', 'church bells', 'westminster:d=4,o=6,b=100:e,g#,f#,2b5,e,f#,g#,2e,g#,e,f#,2b5,b5,f#,g#,2e'],
]

export const MAX_MELODIES = 8
export const MAX_MELODY_NOTES = 400
export const MELODY_NAME = /^[a-z][a-z0-9_-]{0,23}$/

export interface MelodyNote { hz: number; ms: number }
export type Parsed = { notes: MelodyNote[]; count: number; ms: number; error?: undefined }
  | { error: string; at?: number; len?: number; notes?: undefined }

/* RTTTL as the panel reads it: {notes, count, ms} -- the notes as they play, how many notes and pauses the text has,
   how long it plays -- or {error, at, len}: what is wrong, and for a note where it is in the text */
export function parseMelody(rtttl: string): Parsed {
  const fail = (error: string, at?: number, len?: number): Parsed => ({ error, at, len })
  let text = ''
  const pos: number[] = []   // where each character of `text` is in `rtttl`, blanks left out
  for (let i = 0; i < rtttl.length; i++) {
    const c = rtttl[i]
    if (' \t\n\v\f\r'.includes(c)) continue
    text += c >= 'A' && c <= 'Z' ? c.toLowerCase() : c
    pos.push(i)
  }
  const last = text.lastIndexOf(':')
  const from = last + 1   // the notes begin there
  const notes = text.slice(from)
  let defaults = ''
  if (last >= 0) {
    const first = text.indexOf(':')
    if (first === last) {
      defaults = text.slice(0, last)
      if (!defaults.includes('=')) defaults = ''   // "name:notes"
    } else if (text.indexOf(':', first + 1) !== last) {
      return fail('more than two colons')
    } else {
      defaults = text.slice(first + 1, last)
    }
  }
  // a number of at most 4 digits at i: [it or -1, past it]
  const numberAt = (t: string, i: number): [number, number] => {
    let j = i
    let n = 0
    while (j < t.length && t[j] >= '0' && t[j] <= '9' && j - i < 4) n = n * 10 + (t.charCodeAt(j++) - 48)
    return [j === i || (t[j] >= '0' && t[j] <= '9') ? -1 : n, j]
  }
  const isLength = (d: number) => [1, 2, 4, 8, 16, 32].includes(d)
  let length = 4
  let octave = 6
  let bpm = 63
  for (const d of defaults.split(',')) {
    if (!d) continue
    let [v, i] = [-1, 2]
    if (d.length > 2 && d[1] === '=') [v, i] = numberAt(d, 2)
    if (v < 0 || i !== d.length) return fail('"' + d + '" is no default (d=4, o=6, b=63)')
    if (d[0] === 'd' && isLength(v)) length = v
    else if (d[0] === 'o' && v >= 3 && v <= 8) octave = v
    else if (d[0] === 'b' && v >= 20 && v <= 900) bpm = v
    else return fail('"' + d + '": d is 1, 2, 4, 8, 16 or 32, o 3 to 8, b 20 to 900')
  }
  const whole = Math.floor(240000 / bpm)
  const semitones: Record<string, number> = { c: 0, d: 2, e: 4, f: 5, g: 7, a: 9, b: 11, h: 11 }
  const out: MelodyNote[] = []
  let count = 0
  let ms = 0
  let at = 0
  for (const n of notes.split(',')) {
    const start = from + at
    at += n.length + 1
    if (!n) continue
    let i = 0
    let d = length
    if (n[0] >= '0' && n[0] <= '9') [d, i] = numberAt(n, 0)
    const c = i < n.length ? n[i++] : '?'
    const pause = c === 'p'
    let semitone = semitones[c] === undefined ? -1 : semitones[c]
    let ok = isLength(d) && (semitone >= 0 || pause)
    if (ok && !pause && n[i] === '#') { semitone++; i++ }
    let dotted = false
    let o = octave
    if (n[i] === '.') { dotted = true; i++ }
    if (n[i] >= '0' && n[i] <= '9') { o = +n[i++]; ok = ok && o >= 3 && o <= 8 }
    if (n[i] === '.' && !dotted) { dotted = true; i++ }
    if (!ok || i !== n.length)
      return fail('"' + n + '" is no note (e.g. 8c#6.)', pos[start], pos[start + n.length - 1] + 1 - pos[start])
    if (++count > MAX_MELODY_NOTES) return fail('more than ' + MAX_MELODY_NOTES + ' notes')   // notes and pauses
    const len = Math.floor(Math.floor(whole / d) * (dotted ? 3 : 2) / 2)
    ms += len
    if (pause) { out.push({ hz: 0, ms: len }); continue }
    const gap = Math.min(Math.floor(len / 10), 20)   // a short break at its end (Sound.kt)
    out.push({ hz: Math.round(440 * Math.pow(2, (semitone - 9) / 12 + (o - 4))), ms: len - gap })
    if (gap) out.push({ hz: 0, ms: gap })
  }
  if (!out.length) return fail('no notes')
  return { notes: out, count, ms }
}

/* "16 notes · 9.6 s" */
export function melodyMeta(p: Parsed): string {
  if (p.error !== undefined) return ''
  return p.count + (p.count === 1 ? ' note' : ' notes') + ' · ' + (p.ms < 10000 ? (p.ms / 1000).toFixed(1) : Math.round(p.ms / 1000)) + ' s'
}

/* a tone's name, or none's: no melody may have it */
export function isToneName(name: string): boolean { return name === 'none' || TONES.some(([v]) => v === name) }

/* `base`, or base-2, base-3 ... as `taken` says, within the 24 characters a name may have */
export function uniqueMelodyName(base: string, taken: (n: string) => boolean): string {
  let n = base.slice(0, 24)
  for (let k = 2; taken(n); k++) n = base.slice(0, 23 - String(k).length) + '-' + k
  return n
}

/* What plays on the panel from here, to show it: its key (an own melody's name, "ex:<n>" an example), since when, how
   long, and how far it is (0 to 1). ▶ buttons and strips with that key show it; ■ stops it on the panel. */
export const playing = reactive({ key: '', start: 0, ms: 0, f: 0 })
let ticking = false
function tick() {
  if (playing.key && performance.now() - playing.start >= playing.ms) playing.key = ''
  playing.f = playing.key ? Math.min(1, (performance.now() - playing.start) / playing.ms) : 0
  ticking = !!playing.key   // one loop, however often ▶ is pressed
  if (ticking) requestAnimationFrame(tick)
}

/* a tone on the panel (POST /api/v1/sound) */
export function playTone(tone: string, volume: number): Promise<unknown> {
  return postJson('/api/v1/sound', { tone, volume })
}

/* a melody on the panel, shown as it plays; the one playing again: stopped. Why not, or ''. */
export async function playMelody(key: string, rtttl: string, volume: number): Promise<string> {
  if (playing.key === key) { stopMelody(); return '' }
  const p = parseMelody(rtttl)
  if (p.error !== undefined) return p.error
  try {
    await playTone(rtttl.trim(), volume)
  } catch (e) {
    return 'Playing the melody failed: ' + (e instanceof Error ? e.message : String(e))
  }
  playing.key = key
  playing.start = performance.now()
  playing.ms = p.ms
  if (!ticking) { ticking = true; requestAnimationFrame(tick) }
  return ''
}

export function stopMelody() {
  if (!playing.key) return
  playing.key = ''
  playing.f = 0
  playTone('none', 1).catch(() => {})
}
