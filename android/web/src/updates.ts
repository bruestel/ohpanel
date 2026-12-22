/* Newer versions of OHpanel, as the ESP32 page's "Updates": the latest release and the latest test build as the Pages
   site keeps them (tools/pages_updates.py) -- a release's own files cannot be fetched from another page. The browser
   looks and downloads, the panel needs no internet. */
const UPDATES: string = import.meta.env.VITE_UPDATES ?? 'https://bruestel.github.io/ohpanel/update/'

/* the release key's certificate (release.yml, CERT_SHA256): an app signed with another takes no release over itself */
export const RELEASE_SIGNER = '4c81fec145e6606a8fb8300346bd6598d2d226437f6409c37ae24c442efc0933'

export interface Release {
  version: string
  url: string
  channel: 'stable' | 'test'
  /** the APK; null in a release from before the app (up to 0.28.1) */
  app: { apk: string; size: number; sha256: string } | null
}

/* A version's order: 0.11.0-rc1 before 0.11.0, a build past a tag (0.11.0-rc1-6-gabc1234) after the tag. */
function versionKey(v: string): number[] {
  const m = /^v?(\d+)\.(\d+)\.(\d+)(?:-rc(\d+))?(-\d+-g[0-9a-f]+)?/.exec(v)
  return m ? [+m[1]!, +m[2]!, +m[3]!, m[4] ? +m[4] : 1e6, m[5] ? 1 : 0] : [-1]
}
export function newer(a: string, b: string): boolean {
  const x = versionKey(a), y = versionKey(b)
  for (let i = 0; i < Math.max(x.length, y.length); i++) {
    const d = (x[i] ?? 0) - (y[i] ?? 0)
    if (d) return d > 0
  }
  return false
}

async function channel(name: 'stable' | 'test'): Promise<Release | null> {
  try {
    const r = await fetch(UPDATES + name + '/update.json', { cache: 'no-store' })
    if (!r.ok) return null   // (no test build at the moment: 404)
    const u = await r.json() as { version: string; url: string; apps?: Record<string, NonNullable<Release['app']>> }
    return { version: u.version, url: u.url, channel: name, app: u.apps?.['nspanel-pro'] ?? null }
  } catch { return null }
}

/** The newest version there is, a test build only when wanted and newer than the release; null: GitHub not reached. */
export async function latest(test: boolean): Promise<Release | null> {
  const [stable, rc] = await Promise.all([channel('stable'), test ? channel('test') : null])
  return rc && (!stable || newer(rc.version, stable.version)) ? rc : stable
}

/** Its APK, checked against size and SHA-256; throws what went wrong. */
export async function download(r: Release, progress: (done: number, total: number) => void): Promise<File> {
  const app = r.app!
  const res = await fetch(UPDATES + r.channel + '/' + app.apk, { cache: 'no-store' })
  if (!res.ok || !res.body) throw new Error(`The download failed: HTTP ${res.status}.`)
  const reader = res.body.getReader()
  const parts: BlobPart[] = []
  let got = 0
  for (;;) {
    const { done, value } = await reader.read()
    if (done) break
    parts.push(value)
    got += value.length
    progress(got, app.size)
  }
  if (got !== app.size) throw new Error(`The download is incomplete (${got} of ${app.size} bytes).`)
  const file = new File(parts, `ohpanel-nspanel-pro-${r.version}.apk`)
  if (crypto.subtle) {   // (only on a secure page, the panel's https one; the panel checks the signature in any case)
    const hash = [...new Uint8Array(await crypto.subtle.digest('SHA-256', await file.arrayBuffer()))]
      .map((b) => b.toString(16).padStart(2, '0')).join('')
    if (hash !== app.sha256) throw new Error('The download does not match its checksum: not sent to the panel.')
  }
  return file
}
