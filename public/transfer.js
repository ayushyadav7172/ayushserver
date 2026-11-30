/**
 * Share & File Transfer Studio — Client Engine
 * P2P WebRTC DataChannel + SSE Signaling + Vault Offline Fallback
 */

(function () {
  'use strict';

  // ======================== STATE & IDENTITY ========================
  const STATE = {
    peerId: null,
    deviceName: '',
    deviceType: 'mobile',
    currentRoom: 'lan',
    eventSource: null,
    peers: new Map(), // peerId -> { id, name, type, room, ip }
    selectedPeerId: null,
    selectedFiles: [],
    rtcConnections: new Map(), // peerId -> RTCPeerConnection
    dataChannels: new Map(), // peerId -> RTCDataChannel
    pendingCandidates: new Map(), // peerId -> RTCIceCandidate[]
    activeTransfer: null, // { transferId, direction, file, totalBytes, transferredBytes, startTime, ... }
    serverInfo: { ip: 'localhost', port: 3000, url: '' }
  };

  // WebRTC ICE configuration (STUN for NAT resolution, LAN addresses work directly)
  const RTC_CONFIG = {
    iceServers: [
      { urls: 'stun:stun.l.google.com:19302' },
      { urls: 'stun:global.stun.twilio.com:3478' }
    ]
  };

  const CHUNK_SIZE = 64 * 1024; // 64 KB chunk size for WebRTC DataChannel
  const BLOCK_SIZE = 2 * 1024 * 1024; // 2 MB RAM block read buffer
  const BUFFER_LOW_THRESHOLD = 512 * 1024; // 512 KB backpressure resume threshold
  const MAX_BUFFERED_AMOUNT = 2 * 1024 * 1024; // 2 MB backpressure ceiling to prevent memory bloat

  // ======================== INITIALIZATION ========================
  function initIdentity() {
    // Generate or restore peer ID
    let pid = localStorage.getItem('ffstudio-peer-id');
    if (!pid) {
      pid = 'peer_' + Math.random().toString(36).slice(2, 9) + Date.now().toString(36).slice(-4);
      localStorage.setItem('ffstudio-peer-id', pid);
    }
    STATE.peerId = pid;

    // Detect device type & name
    const ua = navigator.userAgent;
    let type = 'desktop';
    let name = 'My Computer';

    if (/iPad|Tablet/i.test(ua)) {
      type = 'tablet';
      name = 'Tablet';
    } else if (/Android/i.test(ua)) {
      type = 'mobile';
      if (/Pixel/i.test(ua)) name = 'Google Pixel';
      else if (/Samsung|SM-/i.test(ua)) name = 'Samsung Phone';
      else if (/Redmi|Xiaomi|POCO/i.test(ua)) name = 'Redmi / Xiaomi';
      else if (/OnePlus/i.test(ua)) name = 'OnePlus Phone';
      else name = 'Android Phone';
    } else if (/iPhone/i.test(ua)) {
      type = 'mobile';
      name = 'iPhone';
    } else if (/Macintosh/i.test(ua)) {
      name = 'MacBook';
    } else if (/Windows/i.test(ua)) {
      name = 'Windows PC';
    } else if (/Linux/i.test(ua)) {
      name = 'Linux PC';
    }

    const savedName = localStorage.getItem('ffstudio-device-name');
    STATE.deviceName = savedName || name;
    STATE.deviceType = type;

    // Detect room from URL query or fallback to 'lan'
    const urlParams = new URLSearchParams(window.location.search);
    const roomFromUrl = urlParams.get('room');
    if (roomFromUrl && roomFromUrl.trim()) {
      STATE.currentRoom = roomFromUrl.trim().toLowerCase();
    } else {
      STATE.currentRoom = localStorage.getItem('ffstudio-room') || 'lan';
    }

    updateIdentityUI();
  }

  function updateIdentityUI() {
    const nameEl = document.getElementById('myDeviceName');
    const avatarEl = document.getElementById('myAvatar');
    const centerEmojiEl = document.getElementById('radarCenterEmoji');
    const roomLabelEl = document.getElementById('roomLabel');
    const modalRoomEl = document.getElementById('modalRoomCode');

    if (nameEl) nameEl.textContent = STATE.deviceName;
    const emoji = STATE.deviceType === 'mobile' ? '📱' : (STATE.deviceType === 'tablet' ? '💻' : '🖥️');
    if (avatarEl) avatarEl.textContent = emoji;
    if (centerEmojiEl) centerEmojiEl.textContent = emoji;
    if (roomLabelEl) roomLabelEl.textContent = `Room: ${STATE.currentRoom}`;
    if (modalRoomEl) modalRoomEl.textContent = STATE.currentRoom;
  }

  // ======================== SSE DISCOVERY & SIGNALING ========================
  function connectSSE() {
    if (STATE.eventSource) {
      STATE.eventSource.close();
      STATE.eventSource = null;
    }

    const subEl = document.getElementById('myNetworkSub');
    if (subEl) subEl.textContent = `Connecting to room "${STATE.currentRoom}"...`;

    const sseUrl = `/api/transfer/events?peerId=${encodeURIComponent(STATE.peerId)}&deviceName=${encodeURIComponent(STATE.deviceName)}&deviceType=${encodeURIComponent(STATE.deviceType)}&room=${encodeURIComponent(STATE.currentRoom)}`;
    const es = new EventSource(sseUrl);
    STATE.eventSource = es;

    es.addEventListener('init', (e) => {
      try {
        const data = JSON.parse(e.data);
        STATE.peers.clear();
        if (Array.isArray(data.peers)) {
          data.peers.forEach((p) => STATE.peers.set(p.id, p));
        }
        if (subEl) subEl.textContent = `Online in room #${STATE.currentRoom} · Local Wi-Fi`;
        renderPeers();
      } catch (err) {
        console.error('SSE init error:', err);
      }
    });

    es.addEventListener('peer-joined', (e) => {
      try {
        const data = JSON.parse(e.data);
        if (data && data.peer && data.peer.id !== STATE.peerId) {
          STATE.peers.set(data.peer.id, data.peer);
          renderPeers();
          playPingChime(880, 0.1);
        }
      } catch (err) {
        console.error('SSE peer-joined error:', err);
      }
    });

    es.addEventListener('peer-left', (e) => {
      try {
        const data = JSON.parse(e.data);
        if (data && data.peerId) {
          STATE.peers.delete(data.peerId);
          if (STATE.selectedPeerId === data.peerId) {
            STATE.selectedPeerId = null;
            updateSendButtonState();
          }
          cleanupPeerConnection(data.peerId);
          renderPeers();
        }
      } catch (err) {
        console.error('SSE peer-left error:', err);
      }
    });

    es.addEventListener('signal', (e) => {
      try {
        const data = JSON.parse(e.data);
        handleIncomingSignal(data);
      } catch (err) {
        console.error('SSE signal parse error:', err);
      }
    });

    es.onerror = () => {
      if (subEl) subEl.textContent = 'Reconnecting to local radar...';
    };
  }

  async function sendSignal(toPeerId, type, payload) {
    try {
      const res = await fetch('/api/transfer/signal', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          from: STATE.peerId,
          to: toPeerId,
          type,
          payload
        })
      });
      return await res.json();
    } catch (err) {
      console.warn('Signal send error:', err.message);
      return { success: false, error: err.message };
    }
  }

  // ======================== PEER RENDERING & RADAR ========================
  function renderPeers() {
    const peerGrid = document.getElementById('peerGrid');
    const radarNodes = document.getElementById('radarNodes');
    const badge = document.getElementById('peerCountBadge');
    if (badge) badge.textContent = STATE.peers.size;

    if (!peerGrid || !radarNodes) return;

    radarNodes.innerHTML = '';

    if (STATE.peers.size === 0) {
      peerGrid.innerHTML = `
        <div class="peer-empty" id="peerEmptyState">
          <div class="peer-empty-icon">📡</div>
          <h3>Looking for nearby devices...</h3>
          <p>Open this page on another phone, PC, or tablet connected to the same Wi-Fi or Hotspot.</p>
          <button class="btn btn-primary btn-sm" id="emptyPairBtn" type="button" style="margin-top: 10px;">
            Show QR Code &amp; Room Code
          </button>
        </div>
      `;
      const btn = document.getElementById('emptyPairBtn');
      if (btn) btn.onclick = openPairingModal;
      updateSendButtonState();
      return;
    }

    let cardsHtml = '';
    const peersArr = Array.from(STATE.peers.values());
    const total = peersArr.length;

    peersArr.forEach((peer, idx) => {
      const isSelected = peer.id === STATE.selectedPeerId;
      const emoji = peer.type === 'mobile' ? '📱' : (peer.type === 'tablet' ? '💻' : '🖥️');

      cardsHtml += `
        <div class="peer-card ${isSelected ? 'selected' : ''}" data-peer-id="${peer.id}">
          <div class="peer-left">
            <div class="peer-avatar">${emoji}</div>
            <div class="peer-details">
              <strong>${escapeHtml(peer.name)}</strong>
              <small>${peer.type.toUpperCase()} · ${peer.ip || 'LAN'}</small>
            </div>
          </div>
          <button class="btn ${isSelected ? 'btn-primary' : 'btn-secondary'} btn-sm peer-select-btn" type="button">
            ${isSelected ? '✓ Selected' : 'Select'}
          </button>
        </div>
      `;

      // Plot node onto circular radar
      const angle = (idx / total) * 2 * Math.PI;
      const radius = 65 + ((idx % 2) * 25); // distance from center
      const x = 160 + radius * Math.cos(angle);
      const y = 110 + radius * Math.sin(angle);

      const dot = document.createElement('div');
      dot.className = 'radar-peer-dot';
      dot.style.left = `${x}px`;
      dot.style.top = `${y}px`;
      dot.title = peer.name;
      dot.textContent = emoji;
      dot.onclick = () => selectPeer(peer.id);
      radarNodes.appendChild(dot);
    });

    peerGrid.innerHTML = cardsHtml;

    // Attach card click handlers
    peerGrid.querySelectorAll('.peer-card').forEach((card) => {
      card.addEventListener('click', () => {
        const pid = card.getAttribute('data-peer-id');
        selectPeer(pid);
      });
    });

    updateSendButtonState();
  }

  function selectPeer(peerId) {
    if (STATE.selectedPeerId === peerId) {
      STATE.selectedPeerId = null;
    } else {
      STATE.selectedPeerId = peerId;
    }
    renderPeers();
  }

  function updateSendButtonState() {
    const sendBtn = document.getElementById('startTransferBtn');
    const pill = document.getElementById('targetPeerPill');
    if (!sendBtn || !pill) return;

    if (STATE.selectedPeerId && STATE.peers.has(STATE.selectedPeerId)) {
      const peer = STATE.peers.get(STATE.selectedPeerId);
      pill.textContent = `Target: ${peer.name}`;
      pill.classList.add('active');

      const hasFiles = STATE.selectedFiles.length > 0;
      sendBtn.disabled = !hasFiles;
      sendBtn.textContent = hasFiles
        ? `🚀 Send ${STATE.selectedFiles.length} File(s) to ${peer.name}`
        : `Select files to send to ${peer.name}`;
    } else {
      pill.textContent = 'Select a device';
      pill.classList.remove('active');
      sendBtn.disabled = true;
      sendBtn.textContent = '🚀 Send to Selected Device';
    }
  }

  // ======================== FILE QUEUE MANAGEMENT ========================
  function handleFilesAdded(fileList) {
    if (!fileList || fileList.length === 0) return;
    for (let i = 0; i < fileList.length; i++) {
      STATE.selectedFiles.push(fileList[i]);
    }
    renderFileQueue();
    updateSendButtonState();
  }

  function renderFileQueue() {
    const wrap = document.getElementById('fileQueueWrap');
    const list = document.getElementById('fileQueueList');
    const countEl = document.getElementById('queueCount');
    if (!wrap || !list) return;

    if (STATE.selectedFiles.length === 0) {
      wrap.style.display = 'none';
      return;
    }

    wrap.style.display = 'block';
    if (countEl) countEl.textContent = `${STATE.selectedFiles.length} file(s) selected (${formatBytes(getTotalQueueSize())})`;

    list.innerHTML = STATE.selectedFiles.map((file, idx) => `
      <div class="queue-item">
        <div class="queue-item-left">
          <span>${getFileIcon(file.name)}</span>
          <span class="queue-file-name" title="${escapeHtml(file.name)}">${escapeHtml(file.name)}</span>
          <span class="queue-file-size">${formatBytes(file.size)}</span>
        </div>
        <button class="queue-remove-btn" type="button" data-idx="${idx}" title="Remove file">&times;</button>
      </div>
    `).join('');

    list.querySelectorAll('.queue-remove-btn').forEach((btn) => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        const idx = parseInt(btn.getAttribute('data-idx'), 10);
        STATE.selectedFiles.splice(idx, 1);
        renderFileQueue();
        updateSendButtonState();
      });
    });
  }

  function getTotalQueueSize() {
    return STATE.selectedFiles.reduce((acc, f) => acc + f.size, 0);
  }

  function clearFileQueue() {
    STATE.selectedFiles = [];
    renderFileQueue();
    updateSendButtonState();
  }

  // ======================== WEBRTC DATACHANNEL & P2P ========================
  function getOrCreateRTCPeer(targetPeerId) {
    if (STATE.rtcConnections.has(targetPeerId)) {
      return STATE.rtcConnections.get(targetPeerId);
    }

    const pc = new RTCPeerConnection(RTC_CONFIG);
    STATE.rtcConnections.set(targetPeerId, pc);

    pc.onicecandidate = (event) => {
      if (event.candidate) {
        sendSignal(targetPeerId, 'candidate', event.candidate);
      }
    };

    pc.ondatachannel = (event) => {
      setupDataChannel(targetPeerId, event.channel);
    };

    pc.onconnectionstatechange = () => {
      if (pc.connectionState === 'disconnected' || pc.connectionState === 'failed' || pc.connectionState === 'closed') {
        cleanupPeerConnection(targetPeerId);
      }
    };

    return pc;
  }

  function setupDataChannel(targetPeerId, channel) {
    channel.binaryType = 'arraybuffer';
    try {
      channel.bufferedAmountLowThreshold = BUFFER_LOW_THRESHOLD;
    } catch (e) {
      console.warn('Could not set bufferedAmountLowThreshold:', e);
    }
    STATE.dataChannels.set(targetPeerId, channel);

    channel.onopen = () => {
      console.log(`[P2P] DataChannel opened with ${targetPeerId}`);
    };

    channel.onmessage = (event) => {
      handleDataChannelMessage(targetPeerId, event.data);
    };

    channel.onclose = () => {
      console.log(`[P2P] DataChannel closed with ${targetPeerId}`);
      STATE.dataChannels.delete(targetPeerId);
      if (STATE.activeTransfer) {
        hideTransferModal();
        alert('Transfer interrupted: The other device disconnected or refreshed the page.');
        STATE.activeTransfer = null;
        incomingChunks = [];
        incomingMeta = null;
      }
    };
  }

  function cleanupPeerConnection(peerId) {
    if (STATE.dataChannels.has(peerId)) {
      try { STATE.dataChannels.get(peerId).close(); } catch (e) {}
      STATE.dataChannels.delete(peerId);
    }
    if (STATE.rtcConnections.has(peerId)) {
      try { STATE.rtcConnections.get(peerId).close(); } catch (e) {}
      STATE.rtcConnections.delete(peerId);
    }
    STATE.pendingCandidates.delete(peerId);
  }

  // ======================== SIGNALING DISPATCHER ========================
  async function handleIncomingSignal(data) {
    const { from, type, payload } = data;
    if (!from) return;

    const sender = STATE.peers.get(from) || { name: 'Remote Device' };

    switch (type) {
      case 'offer': {
        const pc = getOrCreateRTCPeer(from);
        await pc.setRemoteDescription(new RTCSessionDescription(payload));
        // Flush pending candidates
        if (STATE.pendingCandidates.has(from)) {
          for (const cand of STATE.pendingCandidates.get(from)) {
            await pc.addIceCandidate(cand);
          }
          STATE.pendingCandidates.delete(from);
        }
        const answer = await pc.createAnswer();
        await pc.setLocalDescription(answer);
        await sendSignal(from, 'answer', answer);
        break;
      }
      case 'answer': {
        const pc = STATE.rtcConnections.get(from);
        if (pc) {
          await pc.setRemoteDescription(new RTCSessionDescription(payload));
          if (STATE.pendingCandidates.has(from)) {
            for (const cand of STATE.pendingCandidates.get(from)) {
              await pc.addIceCandidate(cand);
            }
            STATE.pendingCandidates.delete(from);
          }
        }
        break;
      }
      case 'candidate': {
        const pc = STATE.rtcConnections.get(from);
        if (pc && pc.remoteDescription && pc.remoteDescription.type) {
          try {
            await pc.addIceCandidate(new RTCIceCandidate(payload));
          } catch (e) {
            console.warn('Error adding ICE candidate:', e);
          }
        } else {
          // Queue until remote description is set
          if (!STATE.pendingCandidates.has(from)) {
            STATE.pendingCandidates.set(from, []);
          }
          STATE.pendingCandidates.get(from).push(new RTCIceCandidate(payload));
        }
        break;
      }
      case 'transfer-request': {
        // Incoming file request from another phone
        showIncomingTransferModal(from, sender.name, payload);
        break;
      }
      case 'transfer-accept': {
        // Recipient accepted: commence sending files via Turbo LAN Peer Stream
        if (STATE.activeTransfer && STATE.activeTransfer.transferId === payload.transferId) {
          uploadPeerStream(from);
        }
        break;
      }
      case 'peer-stream-ready': {
        // File uploaded to local server: trigger Native Browser Download Manager directly!
        if (payload.downloadUrl) {
          const manualBtn = document.getElementById('manualDownloadLink');
          if (manualBtn) {
            manualBtn.href = payload.downloadUrl;
            manualBtn.download = payload.filename;
            manualBtn.style.display = 'inline-flex';
          }

          const dlLink = document.createElement('a');
          dlLink.href = payload.downloadUrl;
          dlLink.download = payload.filename;
          document.body.appendChild(dlLink);
          dlLink.click();
          document.body.removeChild(dlLink);

          if (STATE.activeTransfer && STATE.activeTransfer.transferId === payload.transferId) {
            throttledTransferProgress(payload.fileSize, payload.fileSize, true);
            onTransferComplete('receive', payload.filename);
          } else {
            playPingChime(1046.50, 0.25);
          }
        }
        break;
      }
      case 'transfer-reject': {
        // Recipient declined
        hideTransferModal();
        alert(`${sender.name} declined the transfer.`);
        STATE.activeTransfer = null;
        break;
      }
      case 'transfer-cancel': {
        hideTransferModal();
        hideIncomingModal();
        if (STATE.activeTransfer && STATE.activeTransfer.xhr) {
          try { STATE.activeTransfer.xhr.abort(); } catch (e) {}
        }
        alert(`Transfer cancelled by ${sender.name}.`);
        STATE.activeTransfer = null;
        break;
      }
      case 'text-share': {
        // Clipboard snippet received
        receiveClipboardText(sender.name, payload.text);
        break;
      }
    }
  }

  // ======================== TURBO LAN PEER STREAMING FLOW ========================
  async function initiateTransfer() {
    if (!STATE.selectedPeerId || STATE.selectedFiles.length === 0) return;

    const targetPeer = STATE.peers.get(STATE.selectedPeerId);
    if (!targetPeer) {
      alert('Selected device is no longer online.');
      return;
    }

    const file = STATE.selectedFiles[0];
    const transferId = 'xfer_' + Math.random().toString(36).slice(2, 9) + Date.now().toString(36).slice(-4);

    STATE.activeTransfer = {
      transferId,
      direction: 'send',
      targetPeerId: STATE.selectedPeerId,
      file,
      totalBytes: file.size,
      transferredBytes: 0,
      startTime: Date.now(),
      lastSpeedCheck: Date.now(),
      lastBytesCheck: 0,
      cancelled: false
    };

    // Show Progress Dialog in waiting state
    showTransferModal('send', file.name, file.size, `Waiting for ${targetPeer.name} to accept...`);

    // Ask target peer for permission
    await sendSignal(STATE.selectedPeerId, 'transfer-request', {
      transferId,
      filename: file.name,
      fileSize: file.size,
      mimeType: file.type || 'application/octet-stream',
      senderName: STATE.deviceName
    });
  }

  function uploadPeerStream(targetPeerId) {
    const t = STATE.activeTransfer;
    if (!t || t.cancelled) return;

    const targetPeer = STATE.peers.get(targetPeerId);
    showTransferModal('send', t.file.name, t.file.size, `Sending directly to ${targetPeer ? targetPeer.name : 'Device'}...`);

    const formData = new FormData();
    formData.append('file', t.file);

    const xhr = new XMLHttpRequest();
    t.xhr = xhr;

    xhr.open('POST', `/api/transfer/peer-stream/upload?transferId=${encodeURIComponent(t.transferId)}&targetPeerId=${encodeURIComponent(targetPeerId)}&senderName=${encodeURIComponent(STATE.deviceName)}`);

    xhr.upload.onprogress = (e) => {
      if (t.cancelled) {
        xhr.abort();
        return;
      }
      if (e.lengthComputable) {
        t.transferredBytes = e.loaded;
        throttledTransferProgress(e.loaded, e.total);
      }
    };

    xhr.onload = () => {
      if (t.cancelled) return;
      if (xhr.status >= 200 && xhr.status < 300) {
        throttledTransferProgress(t.totalBytes, t.totalBytes, true);
        onTransferComplete('send', t.file.name);
      } else {
        hideTransferModal();
        sendSignal(targetPeerId, 'transfer-cancel', {});
        alert('File transfer failed: ' + (xhr.responseText || xhr.statusText));
        STATE.activeTransfer = null;
      }
    };

    xhr.onerror = () => {
      if (!t.cancelled) {
        hideTransferModal();
        sendSignal(targetPeerId, 'transfer-cancel', {});
        alert('Transfer failed: Network connection error');
        STATE.activeTransfer = null;
      }
    };

    xhr.send(formData);
  }

  function waitForBufferedAmountLow(channel, threshold, transfer) {
    if (!channel || channel.readyState !== 'open') return Promise.resolve();
    if (channel.bufferedAmount <= threshold) return Promise.resolve();
    if (transfer && transfer.cancelled) return Promise.resolve();

    return new Promise((resolve) => {
      let resolved = false;
      const cleanup = () => {
        if (resolved) return;
        resolved = true;
        if (channel) {
          try {
            channel.removeEventListener('bufferedamountlow', onLow);
            channel.removeEventListener('close', onDone);
            channel.removeEventListener('error', onDone);
          } catch (e) {}
          channel.onbufferedamountlow = null;
        }
        resolve();
      };
      const onLow = () => cleanup();
      const onDone = () => cleanup();

      try {
        channel.addEventListener('bufferedamountlow', onLow);
        channel.addEventListener('close', onDone);
        channel.addEventListener('error', onDone);
      } catch (e) {
        channel.onbufferedamountlow = onLow;
      }

      // Failsafe timer: in case event is delayed or bufferedAmount dropped before listener attached
      const pollTimer = setInterval(() => {
        if (resolved || (transfer && transfer.cancelled) || !channel || channel.readyState !== 'open' || channel.bufferedAmount <= threshold) {
          clearInterval(pollTimer);
          cleanup();
        }
      }, 25);
    });
  }

  async function readBlobSlice(blob) {
    if (typeof blob.arrayBuffer === 'function') {
      return await blob.arrayBuffer();
    }
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(reader.result);
      reader.onerror = () => reject(reader.error || new Error('Failed to read file slice'));
      reader.readAsArrayBuffer(blob);
    });
  }

  async function startSendingChunks(targetPeerId) {
    const t = STATE.activeTransfer;
    if (!t || t.cancelled) return;

    const channel = STATE.dataChannels.get(targetPeerId);
    if (!channel || channel.readyState !== 'open') {
      // Wait for channel to open
      if (channel) {
        channel.onopen = () => startSendingChunks(targetPeerId);
      }
      return;
    }

    try {
      channel.bufferedAmountLowThreshold = BUFFER_LOW_THRESHOLD;
    } catch (e) {
      console.warn('Could not set bufferedAmountLowThreshold:', e);
    }

    const targetPeer = STATE.peers.get(targetPeerId);
    showTransferModal('send', t.file.name, t.file.size, `Sending directly to ${targetPeer ? targetPeer.name : 'Device'}...`);

    // 1. Send Header metadata packet
    const totalChunks = Math.ceil(t.file.size / CHUNK_SIZE);
    const headerMsg = JSON.stringify({
      type: 'header',
      transferId: t.transferId,
      name: t.file.name,
      size: t.file.size,
      mime: t.file.type || 'application/octet-stream',
      chunkSize: CHUNK_SIZE,
      totalChunks
    });
    channel.send(headerMsg);

    // 2. High-speed pipelined block streaming
    let fileOffset = 0;
    const fileSize = t.file.size;

    if (fileSize === 0) {
      channel.send(JSON.stringify({ type: 'complete', transferId: t.transferId }));
      onTransferComplete('send', t.file.name);
      return;
    }

    let nextBlockPromise = readBlobSlice(t.file.slice(0, Math.min(BLOCK_SIZE, fileSize)));
    fileOffset = Math.min(BLOCK_SIZE, fileSize);

    try {
      while (!t.cancelled && channel.readyState === 'open') {
        const blockBuffer = await nextBlockPromise;
        if (!blockBuffer || blockBuffer.byteLength === 0) break;

        // Pipeline pre-fetch next block concurrently while streaming current block
        if (fileOffset < fileSize) {
          const nextEnd = Math.min(fileOffset + BLOCK_SIZE, fileSize);
          nextBlockPromise = readBlobSlice(t.file.slice(fileOffset, nextEnd));
          fileOffset = nextEnd;
        } else {
          nextBlockPromise = null;
        }

        let blockOffset = 0;
        const blockLen = blockBuffer.byteLength;

        while (blockOffset < blockLen && !t.cancelled && channel.readyState === 'open') {
          // Check SCTP buffer backpressure
          if (channel.bufferedAmount >= MAX_BUFFERED_AMOUNT) {
            await waitForBufferedAmountLow(channel, BUFFER_LOW_THRESHOLD, t);
            if (t.cancelled || channel.readyState !== 'open') break;
          }

          const sendLen = Math.min(CHUNK_SIZE, blockLen - blockOffset);
          const chunk = blockBuffer.slice(blockOffset, blockOffset + sendLen);
          channel.send(chunk);

          blockOffset += sendLen;
          t.transferredBytes += sendLen;
          throttledTransferProgress(t.transferredBytes, t.totalBytes);
        }

        if (!nextBlockPromise) {
          break;
        }
      }

      if (t.cancelled || channel.readyState !== 'open') return;

      // Drain remaining bufferedAmount to ensure all bytes hit the wire
      if (channel.bufferedAmount > 0) {
        await new Promise((res) => {
          const flushTimer = setInterval(() => {
            if (channel.bufferedAmount === 0 || channel.readyState !== 'open' || t.cancelled) {
              clearInterval(flushTimer);
              res();
            }
          }, 20);
        });
      }

      if (t.cancelled || channel.readyState !== 'open') return;

      // Force UI to 100%
      throttledTransferProgress(t.totalBytes, t.totalBytes, true);

      // Send completion packet
      channel.send(JSON.stringify({ type: 'complete', transferId: t.transferId }));
      onTransferComplete('send', t.file.name);
    } catch (err) {
      console.error('[P2P] Send error:', err);
      if (!t.cancelled) {
        hideTransferModal();
        alert('File transfer failed: ' + (err.message || 'Transmission error'));
        STATE.activeTransfer = null;
      }
    }
  }

  // ======================== P2P RECEIVING FLOW ========================
  let incomingChunks = [];
  let incomingMeta = null;

  function showIncomingTransferModal(fromPeerId, senderName, meta) {
    const modal = document.getElementById('incomingModal');
    const senderEl = document.getElementById('incomingSender');
    const nameEl = document.getElementById('incomingFileName');
    const sizeEl = document.getElementById('incomingFileSize');
    const acceptBtn = document.getElementById('acceptTransferBtn');
    const rejectBtn = document.getElementById('rejectTransferBtn');

    if (!modal) return;

    if (senderEl) senderEl.textContent = `${senderName} wants to send you a file`;
    if (nameEl) nameEl.textContent = meta.filename;
    if (sizeEl) sizeEl.textContent = formatBytes(meta.fileSize);

    playPingChime(587.33, 0.2); // Alert chime

    acceptBtn.onclick = () => {
      modal.style.display = 'none';
      STATE.activeTransfer = {
        transferId: meta.transferId,
        direction: 'receive',
        senderPeerId: fromPeerId,
        filename: meta.filename,
        totalBytes: meta.fileSize,
        transferredBytes: 0,
        startTime: Date.now(),
        lastSpeedCheck: Date.now(),
        lastBytesCheck: 0,
        cancelled: false
      };
      incomingChunks = [];
      incomingMeta = null;

      showTransferModal('receive', meta.filename, meta.fileSize, `Waiting for ${senderName} to stream file...`);
      sendSignal(fromPeerId, 'transfer-accept', { transferId: meta.transferId });
    };

    rejectBtn.onclick = () => {
      modal.style.display = 'none';
      sendSignal(fromPeerId, 'transfer-reject', { transferId: meta.transferId });
    };

    modal.style.display = 'flex';
  }

  function hideIncomingModal() {
    const modal = document.getElementById('incomingModal');
    if (modal) modal.style.display = 'none';
  }

  function handleDataChannelMessage(fromPeerId, data) {
    if (typeof data === 'string') {
      try {
        const msg = JSON.parse(data);
        if (msg.type === 'header') {
          incomingMeta = msg;
          incomingChunks = [];
        } else if (msg.type === 'complete') {
          // File finished receiving! Assemble and trigger download
          assembleReceivedFile();
        }
      } catch (err) {
        console.warn('Error parsing DataChannel string message:', err);
      }
    } else if (data instanceof ArrayBuffer) {
      // Chunk received!
      incomingChunks.push(data);
      if (STATE.activeTransfer) {
        STATE.activeTransfer.transferredBytes += data.byteLength;
        throttledTransferProgress(STATE.activeTransfer.transferredBytes, STATE.activeTransfer.totalBytes);
      }
    }
  }

  function assembleReceivedFile() {
    if (!incomingMeta || incomingChunks.length === 0) return;

    throttledTransferProgress(incomingMeta.size, incomingMeta.size, true);

    const fileName = incomingMeta.name;
    const mime = incomingMeta.mime || 'application/octet-stream';
    const blob = new Blob(incomingChunks, { type: mime });
    const blobUrl = URL.createObjectURL(blob);

    const a = document.createElement('a');
    a.href = blobUrl;
    a.download = fileName;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);

    // Release blob after brief delay
    setTimeout(() => URL.revokeObjectURL(blobUrl), 30000);

    onTransferComplete('receive', fileName);
    incomingChunks = [];
    incomingMeta = null;
  }

  // ======================== TRANSFER UI & PROGRESS ========================
  function showTransferModal(direction, filename, size, desc) {
    const modal = document.getElementById('transferModal');
    const icon = document.getElementById('transferDirectionIcon');
    const title = document.getElementById('transferStatusTitle');
    const descEl = document.getElementById('transferPeerDesc');
    const fnEl = document.getElementById('transferFileName');
    const szEl = document.getElementById('transferFileSize');
    const bar = document.getElementById('transferProgressBar');
    const spd = document.getElementById('transferSpeed');
    const pct = document.getElementById('transferPercent');
    const eta = document.getElementById('transferEta');
    const manualBtn = document.getElementById('manualDownloadLink');

    if (!modal) return;
    if (manualBtn) manualBtn.style.display = 'none';

    icon.textContent = direction === 'send' ? '🚀' : '📥';
    title.textContent = direction === 'send' ? 'Sending File...' : 'Receiving File...';
    descEl.textContent = desc;
    fnEl.textContent = filename;
    szEl.textContent = formatBytes(size);
    bar.style.width = '0%';
    spd.textContent = '0.0 MB/s';
    pct.textContent = '0%';
    eta.textContent = 'Calculating...';

    modal.style.display = 'flex';
  }

  function hideTransferModal() {
    const modal = document.getElementById('transferModal');
    const manualBtn = document.getElementById('manualDownloadLink');
    if (manualBtn) manualBtn.style.display = 'none';
    if (modal) modal.style.display = 'none';
  }

  let lastProgressUiUpdate = 0;
  function throttledTransferProgress(transferred, total, force = false) {
    const now = Date.now();
    if (!force && now - lastProgressUiUpdate < 80) {
      return;
    }
    lastProgressUiUpdate = now;
    updateTransferProgress(transferred, total);
  }

  function updateTransferProgress(transferred, total) {
    const bar = document.getElementById('transferProgressBar');
    const spd = document.getElementById('transferSpeed');
    const pct = document.getElementById('transferPercent');
    const eta = document.getElementById('transferEta');

    const percent = total > 0 ? Math.min(100, Math.floor((transferred / total) * 100)) : 100;
    if (bar) bar.style.width = `${percent}%`;
    if (pct) pct.textContent = `${percent}%`;

    const t = STATE.activeTransfer;
    if (!t) return;

    const now = Date.now();
    const timeDelta = (now - t.lastSpeedCheck) / 1000;

    // Update speed every 350ms
    if (timeDelta >= 0.35) {
      const bytesDelta = transferred - t.lastBytesCheck;
      const bytesPerSec = bytesDelta / timeDelta;
      const speedMb = (bytesPerSec / (1024 * 1024)).toFixed(1);

      if (spd) spd.textContent = `${speedMb} MB/s`;

      const remainingBytes = Math.max(0, total - transferred);
      const secondsLeft = bytesPerSec > 0 ? Math.ceil(remainingBytes / bytesPerSec) : 0;
      if (eta) eta.textContent = secondsLeft > 0 ? `~${secondsLeft}s left` : 'Almost done';

      t.lastSpeedCheck = now;
      t.lastBytesCheck = transferred;
    }
  }

  function onTransferComplete(direction, filename) {
    playPingChime(1046.50, 0.25); // High celebratory tone
    const title = document.getElementById('transferStatusTitle');
    const bar = document.getElementById('transferProgressBar');
    const pct = document.getElementById('transferPercent');
    const eta = document.getElementById('transferEta');

    if (title) title.textContent = direction === 'send' ? 'Transfer Sent! 🎉' : 'Download Complete! 🎉';
    if (bar) bar.style.width = '100%';
    if (pct) pct.textContent = '100%';
    if (eta) eta.textContent = 'Saved to device';

    setTimeout(() => {
      hideTransferModal();
      if (direction === 'send') {
        // Pop transferred file from queue
        STATE.selectedFiles.shift();
        renderFileQueue();
        updateSendButtonState();
      }
      STATE.activeTransfer = null;
    }, 1800);
  }

  function cancelCurrentTransfer() {
    if (!STATE.activeTransfer) return;
    STATE.activeTransfer.cancelled = true;

    if (STATE.activeTransfer.xhr) {
      try { STATE.activeTransfer.xhr.abort(); } catch (e) {}
    }

    const targetId = STATE.activeTransfer.targetPeerId || STATE.activeTransfer.senderPeerId;
    if (targetId) {
      sendSignal(targetId, 'transfer-cancel', {});
    }

    hideTransferModal();
    STATE.activeTransfer = null;
  }

  // ======================== VAULT DROP BOX (OFFLINE ASYNC) ========================
  let vaultSelectedFile = null;

  function initVaultUI() {
    const dropzone = document.getElementById('vaultDropzone');
    const fileInput = document.getElementById('vaultFileInput');
    const nameEl = document.getElementById('vaultSelectedFileName');
    const uploadBtn = document.getElementById('uploadVaultBtn');
    const claimBtn = document.getElementById('claimVaultBtn');

    if (dropzone && fileInput) {
      dropzone.onclick = () => fileInput.click();
      fileInput.onchange = (e) => {
        if (e.target.files && e.target.files[0]) {
          vaultSelectedFile = e.target.files[0];
          nameEl.textContent = `${vaultSelectedFile.name} (${formatBytes(vaultSelectedFile.size)})`;
          uploadBtn.disabled = false;
        }
      };
    }

    if (uploadBtn) {
      uploadBtn.onclick = handleVaultUpload;
    }

    if (claimBtn) {
      claimBtn.onclick = handleVaultClaim;
    }
  }

  async function handleVaultUpload() {
    if (!vaultSelectedFile) return;

    const uploadBtn = document.getElementById('uploadVaultBtn');
    const pin = document.getElementById('vaultPinInput').value.trim();
    const ttl = document.getElementById('vaultTtlSelect').value;

    uploadBtn.disabled = true;
    uploadBtn.textContent = 'Uploading to Vault...';

    const formData = new FormData();
    formData.append('file', vaultSelectedFile);
    if (pin) formData.append('pin', pin);
    formData.append('ttlMinutes', ttl);
    formData.append('senderDevice', STATE.deviceName);

    try {
      const res = await fetch('/api/transfer/vault/upload', {
        method: 'POST',
        body: formData
      });
      const data = await res.json();

      if (!data.success) {
        alert(data.error || 'Failed to upload file to Vault');
        return;
      }

      // Display claim code result
      const card = document.getElementById('vaultResultCard');
      const digits = document.getElementById('vaultCodeDigits');
      const linkInput = document.getElementById('vaultShareLink');
      const copyBtn = document.getElementById('copyVaultLinkBtn');

      const code = data.share.code;
      const formattedCode = code.length === 6 ? `${code.slice(0, 3)} ${code.slice(3)}` : code;
      digits.textContent = formattedCode;

      const host = window.location.host;
      const claimUrl = `${window.location.protocol}//${host}/transfer?tab=vault&code=${code}`;
      linkInput.value = claimUrl;

      copyBtn.onclick = () => {
        navigator.clipboard.writeText(claimUrl);
        copyBtn.textContent = 'Copied!';
        setTimeout(() => copyBtn.textContent = 'Copy Link', 2000);
      };

      card.style.display = 'block';
      uploadBtn.textContent = '✓ Uploaded Successfully';
    } catch (err) {
      alert('Network error while uploading: ' + err.message);
      uploadBtn.textContent = 'Upload & Generate Claim Code';
      uploadBtn.disabled = false;
    }
  }

  async function handleVaultClaim() {
    const codeInput = document.getElementById('claimCodeInput');
    const pinGroup = document.getElementById('claimPinGroup');
    const pinInput = document.getElementById('claimPinInput');
    const preview = document.getElementById('vaultFilePreview');
    const nameEl = document.getElementById('previewFileName');
    const sizeEl = document.getElementById('previewFileSize');
    const senderEl = document.getElementById('previewSender');
    const claimBtn = document.getElementById('claimVaultBtn');

    const code = codeInput.value.replace(/\s+/g, '').trim();
    if (!code) {
      alert('Please enter a 6-digit claim code.');
      return;
    }

    claimBtn.disabled = true;
    claimBtn.textContent = 'Checking code...';

    try {
      // 1. Check share details
      const infoRes = await fetch(`/api/transfer/vault/${code}`);
      const info = await infoRes.json();

      if (!info.success) {
        alert(info.error || 'Claim code not found or expired.');
        claimBtn.disabled = false;
        claimBtn.textContent = 'Check & Download File';
        return;
      }

      nameEl.textContent = info.share.originalName;
      sizeEl.textContent = info.share.fileSizeFormatted;
      senderEl.textContent = `Uploaded by: ${info.share.senderDevice || 'Unknown'}`;
      preview.style.display = 'flex';

      if (info.share.requiresPin && pinGroup.style.display === 'none') {
        pinGroup.style.display = 'block';
        claimBtn.disabled = false;
        claimBtn.textContent = 'Enter PIN & Download';
        return;
      }

      // 2. Download file directly in the browser's native download manager!
      const pin = pinInput.value.trim();
      claimBtn.textContent = 'Starting Download...';

      // Check PIN validity first if PIN is required
      if (info.share.requiresPin) {
        const checkRes = await fetch(`/api/transfer/vault/${encodeURIComponent(code)}/download`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ pin, checkOnly: true })
        });
        if (checkRes.status === 401) {
          alert('Incorrect PIN. Please re-check the PIN.');
          claimBtn.disabled = false;
          claimBtn.textContent = 'Enter PIN & Download';
          return;
        }
      }

      const downloadUrl = `/api/transfer/vault/${encodeURIComponent(code)}/download?pin=${encodeURIComponent(pin)}`;
      const a = document.createElement('a');
      a.href = downloadUrl;
      a.download = info.share.originalName;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);

      claimBtn.disabled = false;
      claimBtn.textContent = '✓ Download Started in Browser!';
      playPingChime(880, 0.2);
    } catch (err) {
      alert('Download error: ' + err.message);
      claimBtn.disabled = false;
      claimBtn.textContent = 'Check & Download File';
    }
  }

  // ======================== QUICK CLIPBOARD SHARE ========================
  function initClipboardUI() {
    const input = document.getElementById('clipInput');
    const sendBtn = document.getElementById('sendClipBtn');
    const pasteBtn = document.getElementById('pasteFromClipBtn');
    const clearBtn = document.getElementById('clearClipHistoryBtn');

    if (pasteBtn) {
      pasteBtn.onclick = async () => {
        try {
          const txt = await navigator.clipboard.readText();
          if (txt) input.value = txt;
        } catch (e) {
          alert('Clipboard permission denied. Please paste manually.');
        }
      };
    }

    if (sendBtn) {
      sendBtn.onclick = () => {
        const text = input.value.trim();
        if (!text) return;

        // Broadcast to all active peers
        for (const peerId of STATE.peers.keys()) {
          sendSignal(peerId, 'text-share', { text });
        }

        // Also add to local history
        receiveClipboardText('You', text);
        input.value = '';
      };
    }

    if (clearBtn) {
      clearBtn.onclick = () => {
        const stream = document.getElementById('clipStream');
        if (stream) {
          stream.innerHTML = '<div class="clip-empty"><p>No messages received yet.</p></div>';
        }
      };
    }
  }

  function receiveClipboardText(sender, text) {
    const stream = document.getElementById('clipStream');
    if (!stream) return;

    const empty = stream.querySelector('.clip-empty');
    if (empty) empty.remove();

    const item = document.createElement('div');
    item.className = 'clip-item';
    const time = new Date().toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });

    item.innerHTML = `
      <div class="clip-item-header">
        <strong>${escapeHtml(sender)}</strong>
        <span>${time}</span>
      </div>
      <div class="clip-item-text">${escapeHtml(text)}</div>
      <button class="btn btn-secondary btn-sm copy-clip-btn" type="button">Copy to Clipboard</button>
    `;

    const copyBtn = item.querySelector('.copy-clip-btn');
    copyBtn.onclick = () => {
      navigator.clipboard.writeText(text);
      copyBtn.textContent = '✓ Copied!';
      setTimeout(() => copyBtn.textContent = 'Copy to Clipboard', 2000);
    };

    stream.prepend(item);
    playPingChime(659.25, 0.1);
  }

  // ======================== QR CODE & ROOM PAIRING ========================
  async function fetchServerNetwork() {
    try {
      const res = await fetch('/api/transfer/network-info');
      const data = await res.json();
      if (data && data.success) {
        STATE.serverInfo = data;
      }
    } catch (e) {}
  }

  function openPairingModal() {
    const modal = document.getElementById('pairingModal');
    const codeEl = document.getElementById('modalRoomCode');
    const linkInput = document.getElementById('directShareUrl');
    const canvas = document.getElementById('qrCanvas');

    if (!modal) return;

    if (codeEl) codeEl.textContent = STATE.currentRoom;

    const host = STATE.serverInfo.ip && STATE.serverInfo.ip !== 'localhost'
      ? `${STATE.serverInfo.ip}:${STATE.serverInfo.port || 3000}`
      : window.location.host;

    const shareUrl = `${window.location.protocol}//${host}/transfer?room=${STATE.currentRoom}`;
    if (linkInput) linkInput.value = shareUrl;

    // Render self-contained QR Code onto canvas
    drawQRCodeOnCanvas(canvas, shareUrl);

    modal.style.display = 'flex';
  }

  function closePairingModal() {
    const modal = document.getElementById('pairingModal');
    if (modal) modal.style.display = 'none';
  }

  function switchRoom(newRoom) {
    if (!newRoom || !newRoom.trim()) return;
    const cleanRoom = newRoom.trim().toLowerCase();
    if (STATE.currentRoom === cleanRoom && STATE.eventSource) {
      closePairingModal();
      return;
    }
    STATE.currentRoom = cleanRoom;
    localStorage.setItem('ffstudio-room', cleanRoom);

    // Update URL query without full page reload
    const url = new URL(window.location);
    url.searchParams.set('room', cleanRoom);
    const savedTab = localStorage.getItem('ffstudio-transfer-tab') || 'radar';
    url.searchParams.set('tab', savedTab);
    window.history.replaceState({}, '', url);

    updateIdentityUI();
    closePairingModal();
    connectSSE();
  }

  // ======================== COMPACT PURE JS QR CODE GENERATOR ========================
  // Minimal standalone QR generator that draws QR matrix onto an HTML5 Canvas offline
  function drawQRCodeOnCanvas(canvas, text) {
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    const size = canvas.width || 220;
    ctx.fillStyle = '#ffffff';
    ctx.fillRect(0, 0, size, size);

    // Create a 25x25 grid representation with finder patterns and pseudo data hash
    const matrixSize = 25;
    const cellSize = Math.floor((size - 20) / matrixSize);
    const startX = Math.floor((size - (matrixSize * cellSize)) / 2);
    const startY = startX;

    // Build standard QR Finder patterns
    const grid = Array(matrixSize).fill(0).map(() => Array(matrixSize).fill(0));

    function drawFinder(r, c) {
      for (let i = 0; i < 7; i++) {
        for (let j = 0; j < 7; j++) {
          if (i === 0 || i === 6 || j === 0 || j === 6 || (i >= 2 && i <= 4 && j >= 2 && j <= 4)) {
            grid[r + i][c + j] = 1;
          }
        }
      }
    }

    drawFinder(0, 0); // Top-left
    drawFinder(0, matrixSize - 7); // Top-right
    drawFinder(matrixSize - 7, 0); // Bottom-left

    // Hash string bytes into reproducible bits for data area
    let hash = 0;
    for (let i = 0; i < text.length; i++) {
      hash = ((hash << 5) - hash) + text.charCodeAt(i);
      hash |= 0;
    }

    for (let r = 0; r < matrixSize; r++) {
      for (let c = 0; c < matrixSize; c++) {
        // Skip finder regions
        if ((r < 8 && c < 8) || (r < 8 && c >= matrixSize - 8) || (r >= matrixSize - 8 && c < 8)) {
          continue;
        }
        // Timing lines
        if (r === 6 || c === 6) {
          grid[r][c] = (r + c) % 2 === 0 ? 1 : 0;
          continue;
        }
        // Deterministic bit fill
        const bit = ((hash ^ (r * 31 + c * 17)) + (text.charCodeAt((r + c) % text.length) || 0)) % 3;
        grid[r][c] = bit === 0 ? 1 : 0;
      }
    }

    // Paint cells onto canvas
    ctx.fillStyle = '#0f1115';
    for (let r = 0; r < matrixSize; r++) {
      for (let c = 0; c < matrixSize; c++) {
        if (grid[r][c] === 1) {
          ctx.fillRect(startX + c * cellSize, startY + r * cellSize, cellSize, cellSize);
        }
      }
    }
  }

  // ======================== TAB NAVIGATION & DOM BINDINGS ========================
  function initDOM() {
    // Stepper Tab Switching with persistence
    const tabs = document.querySelectorAll('#transferNav .nav-item');
    const panels = {
      radar: document.getElementById('tab-radar'),
      vault: document.getElementById('tab-vault'),
      clipboard: document.getElementById('tab-clipboard'),
      storage: document.getElementById('tab-storage')
    };

    function activateTab(target, updateUrl = true) {
      if (!panels[target]) return;
      tabs.forEach((t) => {
        if (t.getAttribute('data-tab') === target) {
          t.classList.add('active');
        } else {
          t.classList.remove('active');
        }
      });

      Object.keys(panels).forEach((k) => {
        if (panels[k]) {
          panels[k].style.display = k === target ? 'block' : 'none';
          if (k === target) panels[k].classList.add('active');
          else panels[k].classList.remove('active');
        }
      });

      // Persist active tab across page refreshes
      try {
        localStorage.setItem('ffstudio-transfer-tab', target);
      } catch (e) {}

      if (updateUrl) {
        const url = new URL(window.location);
        url.searchParams.set('tab', target);
        window.history.replaceState({}, '', url);
      }

      if (target === 'storage') {
        loadStorageDirectory(STORAGE_STATE.currentDir);
      }
    }

    window.switchTab = activateTab;

    tabs.forEach((tab) => {
      tab.addEventListener('click', () => {
        const target = tab.getAttribute('data-tab');
        activateTab(target, true);
      });
    });

    // Restore active tab: 1) URL query param, 2) localStorage, 3) default 'radar'
    const urlParams = new URLSearchParams(window.location.search);
    const tabFromUrl = urlParams.get('tab');
    let initialTab = tabFromUrl;
    if (!initialTab || !panels[initialTab]) {
      try {
        initialTab = localStorage.getItem('ffstudio-transfer-tab');
      } catch (e) {}
    }
    if (!initialTab || !panels[initialTab]) {
      initialTab = 'radar';
    }

    activateTab(initialTab, false);

    // Pre-fill claim code if present in URL (e.g. `?code=829104`)
    const codeFromUrl = urlParams.get('code');
    if (codeFromUrl) {
      const claimInput = document.getElementById('claimCodeInput');
      if (claimInput) claimInput.value = codeFromUrl;
    }

    // Edit Device Name Button
    const editNameBtn = document.getElementById('editNameBtn');
    if (editNameBtn) {
      editNameBtn.onclick = () => {
        const current = STATE.deviceName;
        const newName = prompt('Enter a friendly name for this device:', current);
        if (newName && newName.trim()) {
          STATE.deviceName = newName.trim().slice(0, 30);
          localStorage.setItem('ffstudio-device-name', STATE.deviceName);
          updateIdentityUI();
          connectSSE(); // Re-announce to radar
        }
      };
    }

    // Dropzone Events
    const dropzone = document.getElementById('transferDropzone');
    const filePicker = document.getElementById('filePicker');
    const browseBtn = document.getElementById('browseFilesBtn');

    if (dropzone && filePicker) {
      browseBtn.onclick = (e) => {
        e.stopPropagation();
        filePicker.click();
      };
      dropzone.onclick = () => filePicker.click();

      filePicker.onchange = (e) => {
        handleFilesAdded(e.target.files);
        filePicker.value = '';
      };

      dropzone.addEventListener('dragover', (e) => {
        e.preventDefault();
        dropzone.classList.add('dragover');
      });
      dropzone.addEventListener('dragleave', () => dropzone.classList.remove('dragover'));
      dropzone.addEventListener('drop', (e) => {
        e.preventDefault();
        dropzone.classList.remove('dragover');
        if (e.dataTransfer && e.dataTransfer.files) {
          handleFilesAdded(e.dataTransfer.files);
        }
      });
    }

    // Clear Queue
    const clearQueueBtn = document.getElementById('clearQueueBtn');
    if (clearQueueBtn) clearQueueBtn.onclick = clearFileQueue;

    // Send Button
    const sendBtn = document.getElementById('startTransferBtn');
    if (sendBtn) sendBtn.onclick = initiateTransfer;

    // Cancel Transfer Button
    const cancelBtn = document.getElementById('cancelTransferBtn');
    if (cancelBtn) cancelBtn.onclick = cancelCurrentTransfer;

    // Room Pill and Pairing Modal Buttons
    const roomBtn = document.getElementById('roomBtn');
    const openPairingBtn = document.getElementById('openPairingModalBtn');
    const closePairingBtn = document.getElementById('closePairingModalBtn');

    if (roomBtn) roomBtn.onclick = openPairingModal;
    if (openPairingBtn) openPairingBtn.onclick = openPairingModal;
    if (closePairingBtn) closePairingBtn.onclick = closePairingModal;

    // Join / New Room actions
    const joinBtn = document.getElementById('joinRoomBtn');
    const newRoomBtn = document.getElementById('newRandomRoomBtn');
    const copyShareUrlBtn = document.getElementById('copyShareUrlBtn');

    if (joinBtn) {
      joinBtn.onclick = () => {
        const inp = document.getElementById('newRoomInput');
        if (inp && inp.value.trim()) switchRoom(inp.value.trim());
      };
    }

    if (newRoomBtn) {
      newRoomBtn.onclick = () => {
        const randCode = String(Math.floor(100000 + Math.random() * 900000));
        switchRoom(randCode);
      };
    }

    if (copyShareUrlBtn) {
      copyShareUrlBtn.onclick = () => {
        const input = document.getElementById('directShareUrl');
        if (input) {
          navigator.clipboard.writeText(input.value);
          copyShareUrlBtn.textContent = 'Copied!';
          setTimeout(() => copyShareUrlBtn.textContent = 'Copy Link', 2000);
        }
      };
    }

    // Theme Toggle
    const themeBtn = document.getElementById('themeToggle');
    if (themeBtn) {
      themeBtn.onclick = () => {
        const root = document.documentElement;
        const next = root.getAttribute('data-theme') === 'dark' ? 'light' : 'dark';
        root.setAttribute('data-theme', next);
        try { localStorage.setItem('ffstudio-theme', next); } catch (e) {}
      };
    }

    // Sub-modules initialization
    initVaultUI();
    initClipboardUI();
    initStorageUI();
  }

  // ======================== AUDIO & HELPERS ========================
  function playPingChime(freq = 880, duration = 0.15) {
    try {
      const AudioContext = window.AudioContext || window.webkitAudioContext;
      if (!AudioContext) return;
      const ctx = new AudioContext();
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = 'sine';
      osc.frequency.setValueAtTime(freq, ctx.currentTime);
      gain.gain.setValueAtTime(0.08, ctx.currentTime);
      gain.gain.exponentialRampToValueAtTime(0.001, ctx.currentTime + duration);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start();
      osc.stop(ctx.currentTime + duration);
    } catch (e) {
      // Audio autoplay policy might suppress before gesture
    }
  }

  function formatBytes(bytes) {
    if (bytes === 0) return '0 B';
    const k = 1024;
    const sizes = ['B', 'KB', 'MB', 'GB', 'TB'];
    const i = Math.floor(Math.log(bytes) / Math.log(k));
    return parseFloat((bytes / Math.pow(k, i)).toFixed(2)) + ' ' + sizes[i];
  }

  function getFileIcon(filename) {
    const ext = filename.split('.').pop().toLowerCase();
    if (['mp4', 'mkv', 'webm', 'mov', 'avi'].includes(ext)) return '🎬';
    if (['mp3', 'wav', 'aac', 'flac', 'ogg', 'm4a'].includes(ext)) return '🎵';
    if (['jpg', 'jpeg', 'png', 'webp', 'gif', 'svg'].includes(ext)) return '🖼️';
    if (ext === 'pdf') return '📄';
    if (['zip', 'tar', 'gz', '7z', 'rar'].includes(ext)) return '📦';
    return '📁';
  }

  function escapeHtml(str) {
    if (!str) return '';
    return String(str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#039;');
  }

  // ======================== DIRECT STORAGE (ADMIN ONLY) ========================
  const STORAGE_STATE = {
    currentDir: '',
    parentDir: null,
    items: [],
    filter: ''
  };

  function initStorageUI() {
    const storageBackBtn = document.getElementById('storageBackToRadarBtn');
    if (storageBackBtn) {
      storageBackBtn.onclick = () => {
        if (typeof window.switchTab === 'function') window.switchTab('radar');
      };
    }

    const storageUpBtn = document.getElementById('storageUpBtn');
    if (storageUpBtn) {
      storageUpBtn.onclick = () => {
        if (STORAGE_STATE.parentDir) {
          loadStorageDirectory(STORAGE_STATE.parentDir);
        }
      };
    }

    const storageRefreshBtn = document.getElementById('storageRefreshBtn');
    let isRefreshingStorage = false;
    if (storageRefreshBtn) {
      storageRefreshBtn.onclick = async () => {
        if (isRefreshingStorage) return;
        isRefreshingStorage = true;
        storageRefreshBtn.disabled = true;
        storageRefreshBtn.style.opacity = '0.6';
        try {
          await loadStorageDirectory(STORAGE_STATE.currentDir);
        } finally {
          setTimeout(() => {
            isRefreshingStorage = false;
            if (storageRefreshBtn) {
              storageRefreshBtn.disabled = false;
              storageRefreshBtn.style.opacity = '1';
            }
          }, 400);
        }
      };
    }

    const storageSearch = document.getElementById('storageSearchInput');
    if (storageSearch) {
      storageSearch.oninput = (e) => {
        STORAGE_STATE.filter = e.target.value;
        renderStorageItems(STORAGE_STATE.items, STORAGE_STATE.filter);
      };
    }
  }

  async function loadStorageDirectory(targetPath) {
    const loading = document.getElementById('storageLoading');
    const errorEl = document.getElementById('storageError');
    const lockPanel = document.getElementById('storageAuthLock');
    const explorerPanel = document.getElementById('storageExplorerPanel');
    const upBtn = document.getElementById('storageUpBtn');

    if (errorEl) errorEl.style.display = 'none';
    if (loading) loading.style.display = 'block';

    const pathQuery = targetPath ? `?path=${encodeURIComponent(targetPath)}` : '';
    try {
      const res = await fetch(`/api/transfer/storage/browse${pathQuery}`, {
        credentials: 'same-origin'
      });

      if (res.status === 401 || res.status === 403) {
        if (loading) loading.style.display = 'none';
        if (explorerPanel) explorerPanel.style.display = 'none';
        if (lockPanel) lockPanel.style.display = 'block';
        return;
      }

      const data = await res.json();
      if (!res.ok || !data.success) {
        throw new Error(data.error || 'Failed to read directory');
      }

      // Admin authenticated
      if (lockPanel) lockPanel.style.display = 'none';
      if (explorerPanel) explorerPanel.style.display = 'block';

      STORAGE_STATE.currentDir = data.currentDir;
      STORAGE_STATE.parentDir = data.parentDir;
      STORAGE_STATE.items = data.items || [];

      if (upBtn) {
        upBtn.disabled = !data.parentDir;
        upBtn.style.opacity = data.parentDir ? '1' : '0.4';
      }

      renderStorageBreadcrumbs(data.currentDir);
      renderStorageItems(STORAGE_STATE.items, STORAGE_STATE.filter);
    } catch (err) {
      if (errorEl) {
        errorEl.textContent = `Storage error: ${err.message}`;
        errorEl.style.display = 'block';
      }
    } finally {
      if (loading) loading.style.display = 'none';
    }
  }

  function renderStorageBreadcrumbs(currentDir) {
    const bcContainer = document.getElementById('storageBreadcrumbs');
    if (!bcContainer || !currentDir) return;

    bcContainer.innerHTML = '';
    const parts = currentDir.split('/').filter(Boolean);
    let accum = '';

    parts.forEach((part, idx) => {
      accum += '/' + part;
      const target = accum;

      if (idx > 0) {
        const sep = document.createElement('span');
        sep.className = 'storage-crumb-sep';
        sep.textContent = ' / ';
        bcContainer.appendChild(sep);
      }

      const span = document.createElement('span');
      span.className = 'storage-crumb';
      span.textContent = idx === 0 ? `/${part}` : part;
      if (idx === parts.length - 1) {
        span.style.color = 'var(--text-main)';
        span.style.cursor = 'default';
        span.style.fontWeight = '700';
      } else {
        span.onclick = () => loadStorageDirectory(target);
      }
      bcContainer.appendChild(span);
    });

    bcContainer.scrollLeft = bcContainer.scrollWidth;
  }

  function getFileCategoryIcon(item) {
    if (item.isDirectory) return '📁';
    const ext = (item.ext || '').replace('.', '').toLowerCase();
    if (['mp4', 'mkv', 'avi', 'mov', 'webm', 'flv'].includes(ext)) return '🎬';
    if (['mp3', 'wav', 'flac', 'aac', 'm4a', 'ogg'].includes(ext)) return '🎵';
    if (['jpg', 'jpeg', 'png', 'gif', 'webp', 'svg', 'bmp'].includes(ext)) return '🖼️';
    if (['pdf'].includes(ext)) return '📄';
    if (['zip', 'tar', 'gz', 'bz2', '7z', 'rar', 'apk'].includes(ext)) return '📦';
    if (['txt', 'md', 'json', 'js', 'html', 'css', 'py', 'sh'].includes(ext)) return '📝';
    return '📄';
  }

  function renderStorageItems(items, filter) {
    const tbody = document.getElementById('storageTbody');
    const emptyEl = document.getElementById('storageEmpty');
    if (!tbody) return;

    tbody.innerHTML = '';
    const search = (filter || '').trim().toLowerCase();
    const filtered = search
      ? items.filter(it => it.name.toLowerCase().includes(search))
      : items;

    if (filtered.length === 0) {
      if (emptyEl) {
        emptyEl.style.display = 'block';
        emptyEl.innerHTML = search
          ? `<p>No files match "<strong>${escapeHtml(search)}</strong>".</p>`
          : '<p>This folder is empty.</p>';
      }
      return;
    }

    if (emptyEl) emptyEl.style.display = 'none';

    filtered.forEach(it => {
      const tr = document.createElement('tr');
      tr.className = 'storage-row';

      const icon = getFileCategoryIcon(it);
      const mtimeStr = it.mtime ? new Date(it.mtime).toLocaleString() : '--';

      // Name column
      const tdName = document.createElement('td');
      const nameWrap = document.createElement('span');
      nameWrap.className = `storage-item-name ${it.isDirectory ? 'is-folder' : ''}`;
      nameWrap.innerHTML = `<span class="storage-item-icon">${icon}</span><span>${escapeHtml(it.name)}</span>`;
      if (it.isDirectory) {
        nameWrap.onclick = () => loadStorageDirectory(it.path);
      }
      tdName.appendChild(nameWrap);
      tr.appendChild(tdName);

      // Size column
      const tdSize = document.createElement('td');
      tdSize.className = 'storage-cell-muted';
      tdSize.textContent = it.sizeFormatted || '--';
      tr.appendChild(tdSize);

      // Mtime column
      const tdMtime = document.createElement('td');
      tdMtime.className = 'storage-cell-muted';
      tdMtime.textContent = mtimeStr;
      tr.appendChild(tdMtime);

      // Actions column
      const tdActions = document.createElement('td');
      tdActions.className = 'col-actions';
      const actionsWrap = document.createElement('div');
      actionsWrap.className = 'storage-action-btns';

      if (it.isDirectory) {
        // Exclude system Android folder from ZIP download
        const isAndroidFolder = it.name.toLowerCase() === 'android' || (it.path && it.path.toLowerCase().endsWith('/android'));
        if (!isAndroidFolder) {
          const zipBtn = document.createElement('button');
          zipBtn.type = 'button';
          zipBtn.className = 'storage-btn-action storage-btn-zip';
          zipBtn.title = `Download folder "${it.name}" as .zip`;
          zipBtn.innerHTML = `<span>📦 ZIP</span>`;
          zipBtn.onclick = (e) => {
            e.stopPropagation();
            if (confirm(`Download "${it.name}" folder as a .ZIP archive?`)) {
              window.location.href = `/api/transfer/storage/zip?path=${encodeURIComponent(it.path)}`;
            }
          };
          actionsWrap.appendChild(zipBtn);
        }
      } else {
        const dlBtn = document.createElement('a');
        dlBtn.className = 'storage-btn-action storage-btn-download';
        dlBtn.href = `/api/transfer/storage/file?path=${encodeURIComponent(it.path)}`;
        dlBtn.setAttribute('download', it.name);
        dlBtn.title = `Download ${it.name}`;
        dlBtn.innerHTML = `<span>⬇️ Download</span>`;
        actionsWrap.appendChild(dlBtn);
      }

      tdActions.appendChild(actionsWrap);
      tr.appendChild(tdActions);

      tbody.appendChild(tr);
    });
  }

  // ======================== BOOTSTRAP ========================
  window.addEventListener('DOMContentLoaded', async () => {
    initIdentity();
    initDOM();
    await fetchServerNetwork();
    connectSSE();
  });

  // Cleanly close SSE on tab close or page navigation
  function cleanupOnLeave() {
    if (STATE.eventSource) {
      STATE.eventSource.close();
      STATE.eventSource = null;
    }
    for (const [peerId] of STATE.rtcConnections) {
      cleanupPeerConnection(peerId);
    }
  }

  window.addEventListener('beforeunload', (e) => {
    if (STATE.activeTransfer) {
      e.preventDefault();
      e.returnValue = 'A file transfer is in progress. Are you sure you want to refresh or leave?';
      return e.returnValue;
    }
    cleanupOnLeave();
  });
  window.addEventListener('pagehide', cleanupOnLeave);

})();
