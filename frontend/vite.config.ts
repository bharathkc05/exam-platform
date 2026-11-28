/// <reference types="vitest/config" />
import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// The dev server proxies the API and the STOMP endpoint to a locally run backend
// (`./gradlew bootRun --args='--spring.profiles.active=local'`, whose public origin is http://localhost:5173).
export default defineConfig({
  plugins: [react(), tailwindcss()],
  resolve: {
    alias: { '@': '/src' }, // root-relative: resolved by Vite against the project root
  },
  build: {
    // Never inline assets as data: URLs: the CSP allows fonts and images only from 'self' (a small Manrope subset
    // was inlined and blocked).
    assetsInlineLimit: 0,
  },
  server: {
    port: 5173,
    strictPort: true,
    proxy: {
      '/api': { target: 'http://localhost:8080', changeOrigin: false },
      '/ws': { target: 'ws://localhost:8080', ws: true, changeOrigin: false },
    },
  },
  test: {
    environment: 'jsdom',
    globals: true,
    setupFiles: ['./src/test/setup.ts'],
    restoreMocks: true,
  },
});
