import { ref } from 'vue'

/* The documentation on GitHub, as the ESP32 page links it (docUrl, relinkDocs): a release's own (its tag, the ESP32's
   and the NSPanel Pro's are one), main's for a build between two releases. */
export const REPO = 'https://github.com/bruestel/ohpanel'
const at = ref('main')
export function docsOf(version?: string) {
  if (version) at.value = /^\d+\.\d+\.\d+(-rc\d+)?$/.test(version) ? 'v' + version : 'main'
}
export const docUrl = (path: string) => REPO + (path ? '/blob/' + at.value + '/' + path : '')
