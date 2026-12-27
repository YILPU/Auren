// Guarda la app en el dispositivo para que abra sin internet.
const C = 'surco-v4';
const FILES = ['./', 'index.html', 'peerjs.min.js', 'manifest.webmanifest', 'icon-180.png', 'icon-192.png', 'icon-512.png'];

self.addEventListener('install', e => {
  e.waitUntil(caches.open(C).then(c => c.addAll(FILES)).then(() => self.skipWaiting()));
});
self.addEventListener('activate', e => {
  // Solo borra versiones viejas de Auren: en GitHub Pages el origen se comparte con otras apps.
  e.waitUntil(caches.keys()
    .then(k => Promise.all(k.filter(x => x.startsWith('surco-') && x !== C).map(x => caches.delete(x))))
    .then(() => self.clients.claim()));
});
self.addEventListener('fetch', e => {
  const u = new URL(e.request.url);
  if (e.request.method !== 'GET' || u.origin !== location.origin || u.pathname.endsWith('.apk')) return;
  // Responde al instante desde el dispositivo y actualiza en segundo plano.
  e.respondWith(caches.open(C).then(async c => {
    const hit = await c.match(e.request, { ignoreSearch: true });
    const net = fetch(e.request).then(r => { if (r.ok) c.put(e.request, r.clone()); return r; });
    if (hit) { e.waitUntil(net.catch(() => {})); return hit; }
    return net.catch(() => e.request.mode === 'navigate' ? c.match('index.html') : Response.error());
  }));
});
