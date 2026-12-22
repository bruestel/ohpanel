import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

/* `npm run dev` serves the interface here and sends /api to a panel:
   OHPANEL_PANEL=https://ohpanel-a1b2c3.local:8443 npm run dev */
const panel = process.env.OHPANEL_PANEL ?? 'https://ohpanel-a1b2c3.local:8443'

export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
      // the logos are made by logo/make.py, shared with the ESP32 firmware
      '@logo': fileURLToPath(new URL('../../logo', import.meta.url)),
    },
  },
  build: { assetsInlineLimit: 0 },
  server: {
    fs: { allow: ['..', '../../logo'] },
    // the panel's own origin: it refuses changes from a foreign one
    proxy: { '/api': { target: panel, secure: false, changeOrigin: true, headers: { origin: panel } } },
  },
})
