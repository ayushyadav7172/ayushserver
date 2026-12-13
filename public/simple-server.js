'use strict';

(function () {
  const dot = document.getElementById('shttpsDot');
  const statusText = document.getElementById('shttpsStatusText');
  const metaText = document.getElementById('shttpsMetaText');
  const btnStart = document.getElementById('btnStartSimple');
  const btnStartHero = document.getElementById('btnStartSimpleHero');
  const btnStop = document.getElementById('btnStopSimple');
  const btnReload = document.getElementById('btnReloadSimple');
  const linkOpen = document.getElementById('linkOpenExternalSimple');
  const frame = document.getElementById('simpleServerFrame');
  const emptyBox = document.getElementById('simpleServerEmpty');
  const emptyDesc = document.getElementById('shttpsEmptyDesc');
  const themeToggle = document.getElementById('themeToggle');
  const btnMobileMenu = document.getElementById('btnMobileMenu');
  const nav = document.getElementById('simpleToolNav');

  let currentTargetUrl = '';
  let lastOnline = false;

  if (themeToggle) {
    themeToggle.addEventListener('click', () => {
      const current = document.documentElement.getAttribute('data-theme') === 'light' ? 'light' : 'dark';
      const next = current === 'light' ? 'dark' : 'light';
      document.documentElement.setAttribute('data-theme', next);
      try { localStorage.setItem('ffstudio-theme', next); } catch (e) {}
    });
  }

  if (btnMobileMenu && nav) {
    btnMobileMenu.addEventListener('click', () => {
      nav.classList.toggle('open');
    });
  }

  function buildTargetUrl(data) {
    const port = Number(data?.port) || 5000;
    const subdomain = data?.subdomain || 'app';
    const publicUrl = data?.publicUrl || null;
    const resolver = window.AyushPortResolver;
    const target = resolver
      ? resolver.resolvePortTarget(port, subdomain, publicUrl)
      : { url: `http://${window.location.hostname || '127.0.0.1'}:${port}` };
    if (!target || !target.url || target.url === '#') return '';
    return target.url.endsWith('/') ? target.url : `${target.url}/`;
  }

  const initialUrl = buildTargetUrl({ port: 5000, subdomain: 'app', publicUrl: null });
  if (linkOpen && initialUrl) linkOpen.href = initialUrl;

  async function refreshStatus() {
    try {
      const res = await fetch(`/api/simpleserver-status?t=${Date.now()}`, {
        credentials: 'same-origin',
        cache: 'no-store'
      });
      const data = await res.json();
      const port = Number(data.port) || 5000;
      const targetUrl = buildTargetUrl(data);
      const isOnline = Boolean(data.online);
      const isEmbedded = Boolean(data.embedded);

      if (linkOpen && targetUrl) linkOpen.href = targetUrl;
      if (metaText) {
        const displayTarget = targetUrl ? ` • ${targetUrl.replace(/\/+$/, '')}` : '';
        const modeLabel = data.rootDir ? `Port :${port}${displayTarget} • Root: ${data.rootDir}` : `Port :${port}${displayTarget}`;
        metaText.textContent = modeLabel;
      }

      if (isOnline && targetUrl) {
        if (dot) dot.className = 'shttps-dot online';
        if (statusText) statusText.textContent = `Running (:${port})`;
        if (btnStart) btnStart.style.display = 'none';
        if (btnStartHero) btnStartHero.style.display = 'none';
        if (btnStop) btnStop.style.display = isEmbedded ? '' : 'none';
        if (emptyBox) emptyBox.style.display = 'none';

        if (!lastOnline || currentTargetUrl !== targetUrl) {
          currentTargetUrl = targetUrl;
          if (frame) {
            frame.src = targetUrl;
            frame.classList.add('ready');
          }
        }
      } else {
        if (dot) dot.className = 'shttps-dot offline';
        if (statusText) statusText.textContent = `Stopped (:${port})`;
        if (btnStart) btnStart.style.display = isEmbedded ? '' : 'none';
        if (btnStartHero) btnStartHero.style.display = isEmbedded ? '' : 'none';
        if (btnStop) btnStop.style.display = 'none';
        if (frame) {
          frame.classList.remove('ready');
          frame.removeAttribute('src');
        }
        currentTargetUrl = '';
        if (emptyBox) emptyBox.style.display = 'block';
        if (emptyDesc && !isEmbedded) {
          emptyDesc.textContent = `Simple HTTP Server on port ${port} is not running right now. Start it inside AyushServer Studio Android App (More Apps → Simple HTTP Server) or run com.phlox.simpleserver.`;
        }
      }
      lastOnline = isOnline;
    } catch (err) {
      if (dot) dot.className = 'shttps-dot offline';
      if (statusText) statusText.textContent = 'Status unavailable';
    }
  }

  async function startEmbeddedServer() {
    [btnStart, btnStartHero].forEach((b) => { if (b) b.disabled = true; });
    try {
      const res = await fetch('/api/simpleserver/start', {
        method: 'POST',
        credentials: 'same-origin'
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok || !data.success) {
        alert(data.error || 'Could not start Simple HTTP Server.');
      }
    } catch (err) {
      alert(err.message);
    } finally {
      [btnStart, btnStartHero].forEach((b) => { if (b) b.disabled = false; });
      setTimeout(refreshStatus, 600);
    }
  }

  async function stopEmbeddedServer() {
    if (btnStop) btnStop.disabled = true;
    try {
      await fetch('/api/simpleserver/stop', {
        method: 'POST',
        credentials: 'same-origin'
      });
    } catch (_) {} finally {
      if (btnStop) btnStop.disabled = false;
      setTimeout(refreshStatus, 400);
    }
  }

  if (btnStart) btnStart.addEventListener('click', startEmbeddedServer);
  if (btnStartHero) btnStartHero.addEventListener('click', startEmbeddedServer);
  if (btnStop) btnStop.addEventListener('click', stopEmbeddedServer);
  if (btnReload) {
    btnReload.addEventListener('click', () => {
      if (frame && currentTargetUrl) {
        frame.src = currentTargetUrl;
      } else {
        refreshStatus();
      }
    });
  }

  refreshStatus();
  setInterval(refreshStatus, 5000);
})();
