// NoteTaker Live Service Worker - offline support & asset caching
const CACHE_NAME = 'notetaker-cache-v40';
const PRECACHE_ASSETS = [
  './',
  'index.html',
  'style.css?v=4.0',
  'app.js?v=4.0',
  'config.js',
  'logo.svg',
  'logo-192.png',
  'logo-512.png',
  'pen-cursor.svg',
  'pen-cursor-32.png',
  'fonts/Excalifont-Regular.woff2'
];

self.addEventListener('install', event => {
  event.waitUntil(
    caches.open(CACHE_NAME).then(cache => cache.addAll(PRECACHE_ASSETS)).then(() => self.skipWaiting())
  );
});

self.addEventListener('activate', event => {
  event.waitUntil(
    caches.keys().then(keys => Promise.all(
      keys.filter(k => k !== CACHE_NAME).map(k => caches.delete(k))
    )).then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', event => {
  const req = event.request;
  const url = new URL(req.url);

  // Bypass non-GET and third-party APIs (Supabase REST/realtime websockets, Google auth)
  if (req.method !== 'GET' || url.protocol.startsWith('ws') || url.hostname.includes('supabase.co') || url.hostname.includes('googleapis.com')) {
    return;
  }

  // Navigation requests: Network-first, fallback to cached index.html
  if (req.mode === 'navigate') {
    event.respondWith(
      fetch(req).catch(() => caches.match('index.html'))
    );
    return;
  }

  // Same-origin static assets: Stale-while-revalidate
  if (url.origin === location.origin) {
    event.respondWith(
      caches.match(req).then(cached => {
        const fetchPromise = fetch(req).then(networkResp => {
          if (networkResp.status === 200) {
            const clone = networkResp.clone();
            caches.open(CACHE_NAME).then(cache => cache.put(req, clone));
          }
          return networkResp;
        }).catch(() => cached);
        return cached || fetchPromise;
      })
    );
    return;
  }

  // External static fonts (Google Fonts): Cache first
  if (url.hostname.includes('gstatic.com') || url.hostname.includes('fonts.googleapis.com')) {
    event.respondWith(
      caches.match(req).then(cached => {
        if (cached) return cached;
        return fetch(req).then(networkResp => {
          if (networkResp.status === 200) {
            const clone = networkResp.clone();
            caches.open(CACHE_NAME).then(cache => cache.put(req, clone));
          }
          return networkResp;
        });
      })
    );
  }
});
