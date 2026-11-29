import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'

// All API traffic goes through the Spring Cloud API gateway (ARCHITECTURE.md §1).
// In dev the browser only talks to the Vite origin (localhost:3000) and Vite forwards
// /api/** to the gateway, so no CORS setup is needed. Override the target with
// GATEWAY_URL and the dev port with PORT, in the environment or supply-chain-frontend/.env (see .env.example).
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  const target = env.GATEWAY_URL || 'http://localhost:8080'
  const port = Number(env.PORT) || 3000
  const proxy = { '/api': { target, changeOrigin: true } }
  return {
    plugins: [react()],
    server: { port, proxy },
    preview: { port, proxy },
    build: {
      rollupOptions: {
        output: {
          // Keep the app chunk small: vendor libraries change rarely and cache well.
          manualChunks: {
            react: ['react', 'react-dom', 'react-router-dom'],
            charts: ['recharts'],
            vendor: ['axios', 'lucide-react'],
          },
        },
      },
    },
  }
})
