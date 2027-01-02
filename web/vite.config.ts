import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

// Everything stays on loopback. The proxy lets the browser use one origin, so the services keep CORS closed.
const service = (port: number) => ({ target: `http://127.0.0.1:${port}`, changeOrigin: true })

export default defineConfig({
  plugins: [react()],
  server: {
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    proxy: {
      '^/dev/tokens$': service(8009),
      '/api/bookings': service(8001),
      '/api/shift-settings': service(8001),
      '/api/shift-requests': service(8001),
      '/api/carers': service(8002),
      '/api/read': service(8004),
      '/api/booking-orchestration': service(8005),
      '/api/invitations': service(8006),
    },
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['src/test/setup.ts'],
    restoreMocks: true,
    env: { TZ: 'Europe/London' },
  },
})
