'use strict';

(function (root) {
  function normalizeHost(hostname) {
    return String(hostname || 'localhost').trim().toLowerCase() || 'localhost';
  }

  function formatHost(hostname) {
    const h = normalizeHost(hostname);
    return h.indexOf(':') !== -1 && h.charAt(0) !== '[' ? `[${h}]` : h;
  }

  function isLocalOrLanHost(hostname) {
    const h = normalizeHost(hostname);
    if (!h || h === 'localhost' || h === '127.0.0.1' || h === '0.0.0.0' || h === '::1') return true;
    if (/^(\d{1,3}\.){3}\d{1,3}$/.test(h)) return true;
    if (h.indexOf(':') !== -1) return true;
    return /\.(local|lan|home|internal)$/i.test(h);
  }

  function isEphemeralTunnel(hostname) {
    const h = normalizeHost(hostname);
    return /(^|\.)(trycloudflare\.com|loca\.lt|ngrok(-free)?\.(io|app))$/i.test(h);
  }

  /**
   * Resolves the target URL for an auxiliary local port (such as SHTTPS on :5000)
   * using the current browser hostname: same host + port on local/LAN IPs,
   * explicit publicUrl override if provided, or `<subdomain>.<domain>` on custom domains.
   */
  function resolvePortTarget(port, subdomain, publicUrl, hostname) {
    const rawHost = hostname !== undefined
      ? hostname
      : (typeof window !== 'undefined' && window.location ? window.location.hostname : 'localhost');
    const host = normalizeHost(rawHost);
    const formattedHost = formatHost(host);

    if (isLocalOrLanHost(host)) {
      return {
        url: `http://${formattedHost}:${port}`,
        label: `Open ${formattedHost}:${port}`,
        needsSubdomain: false
      };
    }

    if (publicUrl) {
      return {
        url: publicUrl,
        label: 'Open ' + String(publicUrl).replace(/^https?:\/\//i, '').replace(/\/+$/, ''),
        needsSubdomain: false
      };
    }

    if (!isEphemeralTunnel(host)) {
      const cleanSub = String(subdomain || '').trim().replace(/\.+$/, '');
      if (!cleanSub) {
        return {
          url: '#',
          label: `Enter CF subdomain for :${port}`,
          needsSubdomain: true
        };
      }
      if (/^https?:\/\//i.test(cleanSub)) {
        return {
          url: cleanSub,
          label: 'Open ' + cleanSub.replace(/^https?:\/\//i, '').replace(/\/+$/, ''),
          needsSubdomain: false
        };
      }
      const targetHost = cleanSub.indexOf('.') !== -1
        ? cleanSub
        : (host.indexOf(cleanSub.toLowerCase() + '.') === 0 ? host : `${cleanSub}.${host}`);
      return {
        url: `https://${targetHost}`,
        label: `Open ${targetHost}`,
        needsSubdomain: false
      };
    }

    return {
      url: `http://${formattedHost}:${port}`,
      label: `Open ${formattedHost}:${port}`,
      needsSubdomain: false
    };
  }

  const api = {
    isLocalOrLanHost,
    isEphemeralTunnel,
    resolvePortTarget
  };

  if (typeof module === 'object' && module.exports) {
    module.exports = api;
  } else {
    root.AyushPortResolver = api;
  }
})(typeof globalThis !== 'undefined' ? globalThis : window);
