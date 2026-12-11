/// <reference types="vitest/config" />
import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import { fileURLToPath } from 'node:url';

/** `vite build --mode landing`: only the front page, for a static host without the backend (netlify.toml). */
const landingEntry: Plugin = {
  name: 'landing-entry',
  transformIndexHtml: { order: 'pre', handler: (html) => html.replace('/src/main.tsx', '/src/main.landing.tsx') },
};

export default defineConfig(({ mode }) => ({
  plugins: [react(), tailwindcss(), mode === 'landing' && landingEntry],
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  server: {
    port: 5173,
    // The SPA talks to the API on the same origin, so the refresh cookie (SameSite=Strict, path /api/v1/auth) works in dev.
    proxy: { '/api': { target: 'http://localhost:8080', changeOrigin: false } },
  },
  // The shell (React, router, Radix, motion) is ~200 kB gzipped; charts load only on pages that use them.
  build: { target: 'es2022', sourcemap: mode !== 'landing', chunkSizeWarningLimit: 700 },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    css: false,
    restoreMocks: true,
  },
}));
