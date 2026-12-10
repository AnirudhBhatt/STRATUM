/// <reference types="vitest/config" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import { fileURLToPath } from 'node:url';

export default defineConfig({
  plugins: [react(), tailwindcss()],
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  server: {
    port: 5173,
    // The SPA talks to the API on the same origin, so the refresh cookie (SameSite=Strict, path /api/v1/auth) works in dev.
    proxy: { '/api': { target: 'http://localhost:8080', changeOrigin: false } },
  },
  // The shell (React, router, Radix, motion) is ~200 kB gzipped; charts load only on pages that use them.
  build: { target: 'es2022', sourcemap: true, chunkSizeWarningLimit: 700 },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    css: false,
    restoreMocks: true,
  },
});
