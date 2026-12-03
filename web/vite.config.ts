import { defineConfig } from 'vitest/config';
import type { ProxyOptions } from 'vite';
import react from '@vitejs/plugin-react';
import { VitePWA } from 'vite-plugin-pwa';

const isTest = process.env.VITEST === 'true';
// Dev/preview convenience: the proxy makes /api same-origin, so the browser's Origin header is dropped
// (the API only allows explicitly configured cross-origin callers).
const apiProxy: Record<string, ProxyOptions> = {
  '/api': {
    target: 'http://localhost:8080',
    changeOrigin: true,
    configure: (proxy) => {
      proxy.on('proxyReq', (proxyReq) => proxyReq.removeHeader('origin'));
    },
  },
};

export default defineConfig({
  plugins: [
    react(),
    !isTest &&
      VitePWA({
        registerType: 'autoUpdate',
        injectRegister: 'auto',
        includeAssets: ['favicon.svg', 'icons/apple-touch-icon.png'],
        manifest: {
          name: 'Kriyven – run any business, your way',
          short_name: 'Kriyven',
          description: 'AI-assisted, self-service business management for small businesses.',
          theme_color: '#4338ca',
          background_color: '#ffffff',
          display: 'standalone',
          start_url: '/',
          scope: '/',
          lang: 'en',
          icons: [
            { src: 'icons/icon-192.png', sizes: '192x192', type: 'image/png' },
            { src: 'icons/icon-512.png', sizes: '512x512', type: 'image/png' },
            { src: 'icons/icon-maskable-512.png', sizes: '512x512', type: 'image/png', purpose: 'maskable' },
            { src: 'favicon.svg', sizes: 'any', type: 'image/svg+xml' },
          ],
        },
        workbox: {
          navigateFallback: '/index.html',
          navigateFallbackDenylist: [/^\/(?:api|actuator|v3\/api-docs|swagger-ui)(?:[/?]|$)/, /^\/swagger-ui\.html(?:[?]|$)/],
          globPatterns: ['**/*.{js,css,html,svg,png,webmanifest}'],
          // Offline reading: API GETs are network-first, falling back to the last copy seen on this device.
          // The cache is deleted on logout (src/offline/runtime.ts); writes go through the offline queue instead.
          runtimeCaching: [
            {
              urlPattern: ({ url, request }) =>
                request.method === 'GET' && url.pathname.startsWith('/api/') && !url.pathname.startsWith('/api/public/'),
              handler: 'NetworkFirst',
              options: {
                cacheName: 'kriyven-api',
                networkTimeoutSeconds: 5,
                expiration: { maxEntries: 400, maxAgeSeconds: 14 * 24 * 60 * 60 },
                cacheableResponse: { statuses: [200] },
              },
            },
          ],
        },
      }),
  ],
  // Allow opening the app through an HTTPS quick tunnel (needed to install the PWA and use camera/mic on a phone).
  server: { proxy: apiProxy, allowedHosts: ['.trycloudflare.com'] },
  preview: { proxy: apiProxy, allowedHosts: ['.trycloudflare.com'] },
  build: { outDir: 'dist' },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    css: false,
    restoreMocks: true,
  },
});
