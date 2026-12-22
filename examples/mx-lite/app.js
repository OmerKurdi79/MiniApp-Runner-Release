(() => {
  "use strict";

  const getBridge = () => window.Android || window.MiniApp || null;
  const TERMUX_ENV = "export PATH=/data/data/com.termux/files/usr/bin:$PATH PREFIX=/data/data/com.termux/files/usr HOME=/data/data/com.termux/files/home TERMUX_VERSION=0.118.0;";

  const VIDEO_EXT = new Set(["mp4","m4v","webm","mov","mkv","3gp","ts","avi"]);
  const AUDIO_EXT = new Set(["mp3","m4a","aac","wav","flac","ogg","opus","wma"]);
  const SUB_RE = /\.(srt|vtt)$/i;
  const SPEEDS = [1, 1.5];
  const CHUNK_SIZE = 70;
  const THUMB_MEM_LIMIT = 240;
  const THUMB_DB_LIMIT = 260;

  const PREFS_KEY = "player_prefs";
  const POS_KEY = "recent_positions";
  const CACHE_KEY = "media_cache";
  const SRT_KEY = "srt_cache";
  const HIDDEN_KEY = "hidden_items";
  const LAST_KEY = "last_playback";
  const LAST_SCOPES_KEY = "last_playback_scopes";
  const SUB_SYNC_KEY = "sub_sync_map";
  const FOLDER_ORDER_KEY = "folder_order";

  const COLLATOR = new Intl.Collator(undefined, { numeric: true, sensitivity: "base" });

  const DSP_MODES = ["off", "voice", "cinema", "night", "bass", "crisp"];
  const DSP_PRESETS = {
    voice: {
      hp: 130, low: -5.5, mid: 5.5, thresh: -20, knee: 14, ratio: 2.8, atk: 0.006, rel: 0.20, gain: 1.38,
      label: "Voice", tag: "V",
      exo: {
        loudnessDb: 2.8, compressor: true, compressorThresholdDb: -20, compressorRatio: 2.8,
        bands: [
          { freqHz: 140, gainDb: -5.5, q: 0.707, type: "lowshelf" },
          { freqHz: 2200, gainDb: 5.5, q: 0.9, type: "peaking" },
          { freqHz: 4800, gainDb: 2.5, q: 1.1, type: "peaking" }
        ]
      }
    },
    cinema: {
      hp: 40, low: 4.5, mid: 2.2, thresh: -14, knee: 18, ratio: 1.5, atk: 0.010, rel: 0.30, gain: 1.23,
      label: "Cinema", tag: "C",
      exo: {
        loudnessDb: 1.8, compressor: false,
        bands: [
          { freqHz: 90, gainDb: 4.5, q: 0.707, type: "lowshelf" },
          { freqHz: 320, gainDb: -2.0, q: 1.1, type: "peaking" },
          { freqHz: 2600, gainDb: 2.2, q: 1.0, type: "peaking" },
          { freqHz: 8500, gainDb: 3.2, q: 0.707, type: "highshelf" }
        ]
      }
    },
    night: {
      hp: 120, low: -6.0, mid: 4.5, thresh: -26, knee: 18, ratio: 4.5, atk: 0.004, rel: 0.25, gain: 1.88,
      label: "Night", tag: "N",
      exo: {
        loudnessDb: 5.5, compressor: true, compressorThresholdDb: -26, compressorRatio: 4.5,
        bands: [
          { freqHz: 125, gainDb: -6.0, q: 0.707, type: "lowshelf" },
          { freqHz: 1900, gainDb: 4.5, q: 0.85, type: "peaking" },
          { freqHz: 7500, gainDb: -3.0, q: 0.707, type: "highshelf" }
        ]
      }
    },
    bass: {
      hp: 35, low: 6.5, mid: -1.0, thresh: -14, knee: 18, ratio: 1.5, atk: 0.010, rel: 0.30, gain: 1.19,
      label: "Bass", tag: "B",
      exo: {
        loudnessDb: 1.5, compressor: false,
        bands: [
          { freqHz: 85, gainDb: 6.5, q: 0.707, type: "lowshelf" },
          { freqHz: 160, gainDb: 2.5, q: 1.1, type: "peaking" },
          { freqHz: 350, gainDb: -2.0, q: 1.2, type: "peaking" }
        ]
      }
    },
    crisp: {
      hp: 90, low: -1.5, mid: 3.0, thresh: -18, knee: 14, ratio: 2.2, atk: 0.006, rel: 0.22, gain: 1.29,
      label: "Crisp HD", tag: "HD",
      exo: {
        loudnessDb: 2.2, compressor: true, compressorThresholdDb: -18, compressorRatio: 2.2,
        bands: [
          { freqHz: 110, gainDb: -1.5, q: 0.707, type: "lowshelf" },
          { freqHz: 2500, gainDb: 3.0, q: 1.0, type: "peaking" },
          { freqHz: 9000, gainDb: 5.0, q: 0.707, type: "highshelf" }
        ]
      }
    }
  };

  const MORE_SVG = '<svg width="15" height="15" viewBox="0 0 24 24" fill="currentColor"><circle cx="5" cy="12" r="2"/><circle cx="12" cy="12" r="2"/><circle cx="19" cy="12" r="2"/></svg>';
  const PLAY_SVG = '<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><polygon points="6 4 20 12 6 20 6 4"/></svg>';
  const PAUSE_SVG = '<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><rect x="6" y="4" width="4" height="16" rx="1"/><rect x="14" y="4" width="4" height="16" rx="1"/></svg>';
  const MINI_PLAY_SVG = '<svg width="15" height="15" viewBox="0 0 24 24" fill="currentColor"><polygon points="6 4 20 12 6 20 6 4"/></svg>';
  const MINI_PAUSE_SVG = '<svg width="15" height="15" viewBox="0 0 24 24" fill="currentColor"><rect x="6" y="4" width="4" height="16" rx="1"/><rect x="14" y="4" width="4" height="16" rx="1"/></svg>';
  const VID_ICON = '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="2" y="4" width="20" height="16" rx="3"/><polygon points="10 9 16 12 10 15 10 9" fill="currentColor" stroke="none"/></svg>';
  const AUD_ICON = '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 18V5l12-2v13"/><circle cx="6" cy="18" r="3"/><circle cx="18" cy="16" r="3"/></svg>';
  const FLD_ICON = '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z"/></svg>';
  const CHECK_SVG = '<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"><polyline points="20 6 9 17 4 12"/></svg>';
  const UP_SVG = '<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><polyline points="18 15 12 9 6 15"/></svg>';
  const DOWN_SVG = '<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><polyline points="6 9 12 15 18 9"/></svg>';
  const REMOVE_SVG = '<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>';

  const el = (id) => document.getElementById(id);
  const DOM = {};
  [
    "scanLine","topHeader","countPill","searchToggleBtn","reorderBtn","settingsBtn",
    "fileInput","subInput","stageWrap","videoBox","player","audioBadge","audioTitle","audioSub",
    "audioClock","unlockBtn","toastLeft","toastRight","aspectToast","gestureHud","gestureHudLbl",
    "gestureHudVal","gestureHudFill","subBox","stageTitle","vClockPill","vSpeedBtn","vVoiceBtn",
    "audioTrackBtn","subBtn","vLoopBtn","vAbLoopBtn","vSleepBtn","fitBtn","lockBtn","fsBtn","landBtn","vHideBtn",
    "vPrevBtn","vRewBtn","vPlayBtn","vFwdBtn","vNextBtn","vScrubRow","vCurTime",
    "vScrub","vRemTime","stageNote","curTime","scrub","durTime","rewBtn","prevBtn",
    "playBtn","nextBtn","fwdBtn","speedBtn","loopBtn","abLoopBtn","sleepBtn",
    "voiceBtn","deckAudioBtn","deckSubBtn","pipBtn","closeStageBtn","errorBanner",
    "errorMsg","openExtBtn","searchWell","searchInput","searchCount","clearSearchBtn",
    "inProgressBtn","folderCrumb","resumeSlot","moveSlot","undoSlot","mediaList",
    "fastScrubber","fastThumb","fastBadge","bottomDock","multiBar","multiCount",
    "multiAllBtn","multiMoveBtn","multiHideBtn","multiDelBtn","multiCancelBtn",
    "bottomBar","nowMini","nowDot","nowState","nowTitle","miniPlayBtn","miniNextBtn",
    "btBackBtn","btActionBtn","btFilterBtn","btSettingsBtn","sheetBackdrop",
    "sheetBox","sheetDragZone","sheetTitle","sheetHint","sheetList"
  ].forEach((id) => { DOM[id] = el(id); });

  const player = DOM.player;
  const videoBox = DOM.videoBox;
  const stageWrap = DOM.stageWrap;
  const scrub = DOM.scrub;
  const vScrub = DOM.vScrub;
  const scanLine = DOM.scanLine;
  const errorBanner = DOM.errorBanner;
  const subBox = DOM.subBox;

  // Persistent single subtitle span (zero innerHTML parsing during playback)
  const subLineEl = document.createElement("span");
  subLineEl.className = "sub-line";
  subLineEl.hidden = true;
  subBox.appendChild(subLineEl);

  function loadJson(key, fallback) {
    try {
      const raw = localStorage.getItem(key);
      return raw ? JSON.parse(raw) : fallback;
    } catch { return fallback; }
  }

  function saveJson(key, val) {
    try { localStorage.setItem(key, JSON.stringify(val)); } catch {}
  }

  function parseBridgeJson(val) {
    if (val == null || typeof val === "object") return val;
    try { return JSON.parse(String(val)); } catch { return null; }
  }

  function getDataDir() {
    const b = getBridge();
    try {
      if (b && typeof b.getDataDir === "function") return b.getDataDir() || "/sdcard/Download/MiniApps/Data/mx-lite";
    } catch {}
    return "/sdcard/Download/MiniApps/Data/mx-lite";
  }

  let _deviceCaps = null;
  function getDeviceCaps() {
    if (_deviceCaps) return _deviceCaps;
    const b = getBridge();
    let info = null;
    if (b && typeof b.getDeviceInfo === "function") {
      try { info = parseBridgeJson(b.getDeviceInfo()); } catch {}
    }
    _deviceCaps = {
      shizukuReady: info ? !!(info.shizukuAvailable && info.shizukuPermissionGranted) : !!(b && typeof b.runShizukuAsync === "function"),
      termuxReady: info ? !!(info.termuxInstalled && info.termuxPermissionGranted) : !!(b && (typeof b.runTermuxAsync === "function" || typeof b.runTermux === "function"))
    };
    return _deviceCaps;
  }

  let prefs = loadJson(PREFS_KEY, {
    speedIdx: 0, loop: false, cover: false, mode: "all", sortBy: "name",
    inProgressOnly: false, audioDsp: "off", videoDsp: "off", allowShellFallback: false,
    subtitlesOff: false
  });
  if (!prefs || typeof prefs !== "object") prefs = {};
  if (!Number.isInteger(prefs.speedIdx) || prefs.speedIdx < 0 || prefs.speedIdx >= SPEEDS.length) prefs.speedIdx = 0;
  if (!prefs.mode) prefs.mode = "all";
  if (!prefs.sortBy) prefs.sortBy = "name";
  if (typeof prefs.inProgressOnly !== "boolean") prefs.inProgressOnly = false;
  if (typeof prefs.allowShellFallback !== "boolean") prefs.allowShellFallback = false;
  if (typeof prefs.subtitlesOff !== "boolean") prefs.subtitlesOff = false;

  let positions = loadJson(POS_KEY, {});
  let hidden = loadJson(HIDDEN_KEY, { folders: [], files: [] });
  if (!hidden || typeof hidden !== "object") hidden = { folders: [], files: [] };
  hidden.folders = Array.isArray(hidden.folders) ? hidden.folders : [];
  hidden.files = Array.isArray(hidden.files) ? hidden.files : [];

  let subSyncMap = loadJson(SUB_SYNC_KEY, {});
  let lastState = loadJson(LAST_KEY, null);
  let lastScopes = loadJson(LAST_SCOPES_KEY, { modes: {}, folders: {}, folderModes: {} });
  if (!lastScopes || typeof lastScopes !== "object") lastScopes = { modes: {}, folders: {}, folderModes: {} };
  lastScopes.modes = lastScopes.modes || {};
  lastScopes.folders = lastScopes.folders || {};
  lastScopes.folderModes = lastScopes.folderModes || {};
  let folderOrder = loadJson(FOLDER_ORDER_KEY, []);
  if (!Array.isArray(folderOrder)) folderOrder = [];

  let items = [];
  let srtFiles = [];
  let pickedItems = [];
  let lastMediaVersions = { video: "", audio: "" };
  let pickedLoaded = false;

  let dsp = null;
  let appliedDspMode = "off";
  let reorderMode = false;
  let activeFolderKey = null;
  let searchQuery = "";
  let currentQueue = [];
  let currentIndex = -1;
  let currentItem = null;
  let lastSaveSec = -1;
  let lastShownCurSec = -1;
  let lastShownDurSec = -1;
  let lastScrubVal = -1;
  let playSessionToken = 0;

  let hideTimer = null;
  let singleTapTimer = null;
  let lastTap = { time: 0, side: "" };
  let activeCues = [];
  let activeSubLabel = "";
  let lastCueText = "";
  let subOffset = 0;
  let subRate = 1;
  let onlineSubResults = [];
  let onlineSubSearchToken = 0;
  let mediaSyncTimer = null;
  let pendingMove = null;
  let deleteConfirmId = "";
  let selectMode = false;
  let selectedIds = new Set();
  let multiDeleteArmed = false;
  let activeFolderAction = null;
  let activeFileActionItem = null;
  let renameContext = null;
  let activeAudioTrackIdx = 0;
  let probedTracks = [];
  let inSlotUndo = null;
  let undoExpireTimer = null;
  let stageNoteTimer = null;
  let scanDelayTimer = null;
  let abA = null;
  let abB = null;
  let searchDebounceTimer = null;

  // Incremental rendering state
  let renderedCount = 0;
  let renderedList = [];
  let renderedOpts = { useVideoGrid: false, useAudioBare: false };
  let renderedFolderKeys = [];
  let listObserver = null;
  let lastDockSig = "";

  // O(1) Lookup Indexes
  let itemById = new Map();
  let srtBaseSet = new Set();
  let srtByBase = new Map();
  let srtsByFolder = new Map();
  let hiddenFileSet = new Set();
  let hiddenFolderSet = new Set();
  let hiddenFolderPrefixes = [];

  function getExt(name) {
    const idx = name.lastIndexOf(".");
    return idx >= 0 ? name.slice(idx + 1).toLowerCase() : "";
  }

  function toFileUrl(path) {
    return "file://" + encodeURI(path).replace(/#/g, "%23").replace(/\?/g, "%3F");
  }

  function esc(str) {
    return String(str).replace(/[&<>"']/g, (c) => ({ "&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;" }[c]));
  }

  function fmtTime(sec) {
    if (!Number.isFinite(sec) || sec < 0) return "0:00";
    const s = Math.floor(sec);
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const rem = s % 60;
    const pad = (n) => (n < 10 ? "0" + n : "" + n);
    return h > 0 ? `${h}:${pad(m)}:${pad(rem)}` : `${m}:${pad(rem)}`;
  }

  function fmtBytes(bytes) {
    if (!bytes || bytes <= 0) return "";
    if (bytes < 1024 * 1024) return Math.round(bytes / 1024) + " KB";
    if (bytes < 1024 * 1024 * 1024) return (bytes / (1024 * 1024)).toFixed(1) + " MB";
    return (bytes / (1024 * 1024 * 1024)).toFixed(2) + " GB";
  }

  function parseSizeBytes(it) {
    if (it._sizeBytes > 0) return it._sizeBytes;
    if (it.sizeBytes > 0) return it.sizeBytes;
    const m = String(it.sizeStr || "").match(/^([\d.]+)\s*(KB|MB|GB)$/i);
    if (!m) return 0;
    const n = parseFloat(m[1]);
    const u = m[2].toUpperCase();
    return u === "GB" ? n * 1073741824 : (u === "MB" ? n * 1048576 : n * 1024);
  }

  function getFolderKey(it) {
    if (it._folderKey) return it._folderKey;
    if (it.folderKey) return it.folderKey;
    if (it.id && it.id.startsWith("/")) {
      const idx = it.id.lastIndexOf("/");
      return idx > 0 ? it.id.slice(0, idx) : "/";
    }
    return it.folder || "Storage";
  }

  function getFolderSub(key) {
    if (key === "Picked") return "Saved in app";
    return key.replace(/^\/sdcard\/?/, "").replace(/^\/storage\/emulated\/0\/?/, "") || "Internal Storage";
  }

  function prepareItem(it) {
    if (!it) return it;
    if (!it.url && it.id && it.id.startsWith("/")) it.url = toFileUrl(it.id);
    if (!it.ext && it.name) it.ext = getExt(it.name);
    it._folderKey = getFolderKey(it);
    it._nameLower = (it.name || "").toLowerCase();
    it._folderLower = (it.folder || "").toLowerCase();
    it._sizeBytes = parseSizeBytes(it);
    return it;
  }

  function serializeItemsForDB(list) {
    return list.map((it) => ({
      id: it.id,
      name: it.name,
      folder: it.folder,
      folderKey: it.folderKey,
      ext: it.ext,
      dateModifiedMs: it.dateModifiedMs || 0,
      dur: it.dur || 0,
      sizeBytes: it.sizeBytes || 0,
      thumbUrl: it.thumbUrl || "",
      type: it.type,
      sizeStr: it.sizeStr || ""
    }));
  }

  function buildIndexes() {
    itemById = new Map();
    for (let i = 0; i < pickedItems.length; i++) {
      const it = prepareItem(pickedItems[i]);
      itemById.set(it.id, it);
    }
    for (let i = 0; i < items.length; i++) {
      const it = prepareItem(items[i]);
      itemById.set(it.id, it);
    }

    srtBaseSet = new Set();
    srtByBase = new Map();
    srtsByFolder = new Map();
    for (let i = 0; i < srtFiles.length; i++) {
      const s = srtFiles[i];
      if (!s || !s.path) continue;
      if (!s.base) s.base = s.path.replace(SUB_RE, "").toLowerCase();
      srtBaseSet.add(s.base);
      if (!srtByBase.has(s.base)) srtByBase.set(s.base, s);
      let arr = srtsByFolder.get(s.folderKey);
      if (!arr) { arr = []; srtsByFolder.set(s.folderKey, arr); }
      arr.push(s);
    }

    hiddenFileSet = new Set(hidden.files);
    hiddenFolderSet = new Set(hidden.folders);
    hiddenFolderPrefixes = [];
    for (const hf of hidden.folders) {
      if (hf && hf !== "Picked") hiddenFolderPrefixes.push(hf + "/");
    }
  }

  function isHiddenItem(it) {
    if (hiddenFileSet.has(it.id)) return true;
    const fk = it._folderKey || getFolderKey(it);
    if (hiddenFolderSet.has(fk)) return true;
    for (let i = 0; i < hiddenFolderPrefixes.length; i++) {
      if (fk.startsWith(hiddenFolderPrefixes[i])) return true;
    }
    return false;
  }

  function getDspMode() {
    const m = currentItem?.type === "video" ? (prefs.videoDsp || "off") : (prefs.audioDsp || "off");
    return DSP_MODES.includes(m) ? m : "off";
  }
  function setDspMode(m) { if (currentItem?.type === "video") prefs.videoDsp = m; else prefs.audioDsp = m; }

  function setScanLoading(active) {
    clearTimeout(scanDelayTimer);
    if (!active) {
      scanLine.classList.remove("active");
      return;
    }
    scanDelayTimer = setTimeout(() => scanLine.classList.add("active"), 160);
  }

  function syncFullscreenOverlays() {
    const host = (document.fullscreenElement === videoBox || inlineExo.isFullscreen) ? videoBox : document.body;
    if (DOM.sheetBackdrop && DOM.sheetBackdrop.parentNode !== host) host.appendChild(DOM.sheetBackdrop);
  }

  function showStageNote(msg, ms = 2200) {
    const note = DOM.stageNote;
    if (!note || !msg) return;
    note.textContent = msg;
    note.classList.add("show");
    clearTimeout(stageNoteTimer);
    stageNoteTimer = setTimeout(() => note.classList.remove("show"), ms);
  }

  function showInSlotUndo(msg, undoFn) {
    clearTimeout(undoExpireTimer);
    inSlotUndo = { msg, undoFn };
    renderUndoSlot();
    undoExpireTimer = setTimeout(() => {
      inSlotUndo = null;
      renderUndoSlot();
    }, 5200);
  }

  function renderUndoSlot() {
    const slot = DOM.undoSlot;
    if (!slot) return;
    if (!inSlotUndo) {
      if (slot.firstChild) slot.innerHTML = "";
      return;
    }
    slot.innerHTML = `
      <div class="undo-row">
        <span class="undo-msg">${esc(inSlotUndo.msg)}</span>
        <button class="undo-btn tap-rim" id="undoRestoreBtn">Undo</button>
      </div>`;
    el("undoRestoreBtn").onclick = () => {
      const fn = inSlotUndo?.undoFn;
      clearTimeout(undoExpireTimer);
      inSlotUndo = null;
      renderUndoSlot();
      if (fn) fn();
    };
  }

  function flipButtonText(btn, nextTxt, restoreTxt, ms = 1400) {
    if (!btn) return;
    btn.textContent = nextTxt;
    clearTimeout(btn._flipT);
    btn._flipT = setTimeout(() => {
      if (btn.isConnected && restoreTxt) btn.textContent = restoreTxt;
    }, ms);
  }

  // IndexedDB singleton (v3: picked, thumbs, library)
  let dbPromise = null;
  function openDB() {
    if (dbPromise) return dbPromise;
    dbPromise = new Promise((resolve, reject) => {
      if (!window.indexedDB) { dbPromise = null; return reject(new Error("no idb")); }
      const req = indexedDB.open("mx_lite_store", 3);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains("picked")) db.createObjectStore("picked", { keyPath: "id" });
        if (!db.objectStoreNames.contains("thumbs")) db.createObjectStore("thumbs", { keyPath: "id" });
        if (!db.objectStoreNames.contains("library")) db.createObjectStore("library", { keyPath: "id" });
      };
      req.onsuccess = () => {
        const db = req.result;
        db.onversionchange = () => { try { db.close(); } catch {} dbPromise = null; };
        db.onclose = () => { dbPromise = null; };
        resolve(db);
      };
      req.onerror = () => { dbPromise = null; reject(req.error); };
    });
    return dbPromise;
  }

  async function saveLibraryToDB(nextItems, nextSrts, versions) {
    try {
      const db = await openDB();
      await new Promise((res, rej) => {
        const tx = db.transaction("library", "readwrite");
        tx.objectStore("library").put({
          id: "media",
          items: serializeItemsForDB(nextItems),
          srts: nextSrts,
          versions: versions || lastMediaVersions,
          at: Date.now()
        });
        tx.oncomplete = res;
        tx.onerror = () => rej(tx.error);
      });
    } catch {}
  }

  async function loadLibraryFromDB() {
    try {
      const db = await openDB();
      const row = await new Promise((res, rej) => {
        const tx = db.transaction("library", "readonly");
        const req = tx.objectStore("library").get("media");
        req.onsuccess = () => res(req.result || null);
        req.onerror = () => rej(req.error);
      });
      if (row) {
        if (Array.isArray(row.items)) items = row.items.map(prepareItem);
        if (Array.isArray(row.srts)) srtFiles = row.srts;
        if (row.versions && typeof row.versions === "object") lastMediaVersions = row.versions;
      }
    } catch {}
  }

  // Bounded LRU Smart Thumbnail Engine (extracts non-intro, non-dark frames for videos)
  const thumbMemCache = new Map();
  const thumbFailed = new Set();
  const thumbQueue = [];
  const thumbQueuedKeys = new Set();
  let thumbBusy = false;

  function putThumbMemCache(key, data) {
    if (thumbMemCache.has(key)) thumbMemCache.delete(key);
    thumbMemCache.set(key, data);
    if (thumbMemCache.size > THUMB_MEM_LIMIT) {
      const oldestKey = thumbMemCache.keys().next().value;
      thumbMemCache.delete(oldestKey);
    }
  }

  async function loadSmartThumbsFromDB() {
    try {
      const db = await openDB();
      const rows = await new Promise((res, rej) => {
        const tx = db.transaction("thumbs", "readonly");
        const req = tx.objectStore("thumbs").getAll();
        req.onsuccess = () => res(req.result || []);
        req.onerror = () => rej(req.error);
      });
      rows.sort((a, b) => (a.at || 0) - (b.at || 0));
      const start = Math.max(0, rows.length - THUMB_MEM_LIMIT);
      for (let i = start; i < rows.length; i++) {
        const r = rows[i];
        if (r && r.id && r.data) putThumbMemCache(r.id, r.data);
      }
    } catch {}
  }

  async function getSmartThumbFromDB(key) {
    try {
      const db = await openDB();
      const row = await new Promise((res, rej) => {
        const tx = db.transaction("thumbs", "readonly");
        const req = tx.objectStore("thumbs").get(key);
        req.onsuccess = () => res(req.result || null);
        req.onerror = () => rej(req.error);
      });
      return row?.data || "";
    } catch { return ""; }
  }

  async function saveSmartThumbToDB(id, data) {
    try {
      const db = await openDB();
      await new Promise((res, rej) => {
        const tx = db.transaction("thumbs", "readwrite");
        const store = tx.objectStore("thumbs");
        store.put({ id, data, at: Date.now() });
        const countReq = store.count();
        countReq.onsuccess = () => {
          if (countReq.result > THUMB_DB_LIMIT) {
            const toDrop = countReq.result - THUMB_DB_LIMIT;
            let dropped = 0;
            store.openCursor().onsuccess = (ev) => {
              const cur = ev.target.result;
              if (cur && dropped < toDrop) {
                cur.delete();
                dropped++;
                cur.continue();
              }
            };
          }
        };
        tx.oncomplete = res;
        tx.onerror = () => rej(tx.error);
      });
    } catch {}
  }

  async function deleteSmartThumb(it) {
    if (!it) return;
    const key = getThumbCacheKey(it);
    thumbMemCache.delete(key);
    try {
      const db = await openDB();
      await new Promise((res, rej) => {
        const tx = db.transaction("thumbs", "readwrite");
        tx.objectStore("thumbs").delete(key);
        tx.oncomplete = res;
        tx.onerror = () => rej(tx.error);
      });
    } catch {}
  }

  function getThumbCacheKey(it) {
    return `${it.id}|${it.dateModifiedMs || 0}`;
  }

  function resolveThumbUrl(it) {
    if (!it) return "";
    if (it.thumbUrl) return it.thumbUrl;
    const b = getBridge();
    if (b && typeof b.getThumbnailUrl === "function" && it.id && it.id.startsWith("/")) {
      try {
        const u = b.getThumbnailUrl(it.id, 320, it.type === "video" ? "video" : "audio", it.dateModifiedMs || 0);
        if (u) return u;
      } catch {}
    }
    return "";
  }

  function applyThumbToDom(tKey, data) {
    document.querySelectorAll("[data-tkey]").forEach((box) => {
      if (box.dataset.tkey !== tKey) return;
      let img = box.querySelector("img.row-thumb");
      if (!img) {
        img = document.createElement("img");
        img.className = "row-thumb";
        img.decoding = "async";
        img.alt = "";
        box.appendChild(img);
      }
      img.src = data;
    });
  }

  function queueSmartThumb(it) {
    if (!it || it.type !== "video" || !it.url) return;
    const key = getThumbCacheKey(it);
    if (thumbMemCache.has(key) || thumbFailed.has(key) || thumbQueuedKeys.has(key)) return;
    thumbQueuedKeys.add(key);
    thumbQueue.push({ key, url: it.url });
    if (!thumbBusy) processSmartThumbQueue();
  }

  function hashUrlOffset(str) {
    let h = 0;
    for (let i = 0; i < str.length; i++) h = ((h << 5) - h + str.charCodeAt(i)) | 0;
    return (Math.abs(h) % 9) * 0.012;
  }

  function frameIsDarkOrBlank(ctx, w, h) {
    try {
      const px = ctx.getImageData(0, 0, w, h).data;
      let sum = 0, sumSq = 0, count = 0;
      const step = Math.max(4, Math.floor(px.length / 4 / 48)) * 4;
      for (let i = 0; i < px.length; i += step) {
        const luma = px[i] * 0.299 + px[i + 1] * 0.587 + px[i + 2] * 0.114;
        sum += luma;
        sumSq += luma * luma;
        count++;
      }
      if (!count) return { bad: false, score: 0 };
      const mean = sum / count;
      const variance = Math.max(0, (sumSq / count) - (mean * mean));
      const bad = mean < 20 || variance < 110;
      return { bad, score: mean + Math.sqrt(variance) };
    } catch { return { bad: false, score: 0 }; }
  }

  function captureSmartFrame(url) {
    return new Promise((resolve) => {
      const v = document.createElement("video");
      v.muted = true;
      v.playsInline = true;
      v.preload = "metadata";
      let done = false;
      let candidates = [];
      let candIdx = 0;
      let bestData = "";
      let bestScore = -1;

      const finish = (data) => {
        if (done) return;
        done = true;
        clearTimeout(timer);
        v.onloadedmetadata = null;
        v.onseeked = null;
        v.onerror = null;
        try { v.pause(); v.removeAttribute("src"); v.load(); } catch {}
        resolve(data || "");
      };

      const timer = setTimeout(() => finish(bestData), 5500);
      v.onerror = () => finish(bestData);
      v.onloadedmetadata = () => {
        const d = v.duration;
        if (!Number.isFinite(d) || d <= 0) { finish(""); return; }
        const jitter = hashUrlOffset(url);
        if (d > 120) {
          const first = Math.min(d * (0.21 + jitter), 300);
          candidates = [first, d * 0.44, d * 0.64, Math.min(d - 1, Math.max(3, d * 0.14))];
        } else if (d > 15) {
          candidates = [d * (0.24 + jitter), d * 0.48, d * 0.70, d * 0.14];
        } else {
          candidates = [d * 0.4, d * 0.68];
        }
        candIdx = 0;
        try { v.currentTime = Math.max(0.5, Math.min(d - 0.5, candidates[0])); } catch { finish(""); }
      };
      v.onseeked = () => {
        if (!v.videoWidth || !v.videoHeight) { finish(bestData); return; }
        const cw = 320;
        const ch = Math.max(90, Math.round((v.videoHeight / v.videoWidth) * cw));
        const c = document.createElement("canvas");
        c.width = cw;
        c.height = ch;
        const ctx = c.getContext("2d", { willReadFrequently: true });
        if (!ctx) { finish(bestData); return; }
        try {
          ctx.drawImage(v, 0, 0, cw, ch);
          const check = frameIsDarkOrBlank(ctx, cw, ch);
          const data = c.toDataURL("image/jpeg", 0.78);
          if (data && data.length > 200 && check.score > bestScore) {
            bestScore = check.score;
            bestData = data;
          }
          if (check.bad && candIdx + 1 < candidates.length && Number.isFinite(v.duration) && v.duration > 6) {
            candIdx++;
            v.currentTime = Math.max(0.5, Math.min(v.duration - 0.5, candidates[candIdx]));
            return;
          }
          finish(bestData || (data && data.length > 200 ? data : ""));
        } catch { finish(bestData); }
      };
      v.src = url;
    });
  }

  async function processSmartThumbQueue() {
    if (thumbBusy) return;
    thumbBusy = true;
    while (thumbQueue.length) {
      if (document.hidden || (inlineExo.active ? false : (!player.paused && player.readyState < 3))) {
        await new Promise((r) => setTimeout(r, 350));
        continue;
      }
      const job = thumbQueue.shift();
      thumbQueuedKeys.delete(job.key);
      if (thumbMemCache.has(job.key) || thumbFailed.has(job.key)) continue;

      let data = await getSmartThumbFromDB(job.key);
      if (data) {
        putThumbMemCache(job.key, data);
        applyThumbToDom(job.key, data);
        continue;
      }

      data = await captureSmartFrame(job.url);
      if (data) {
        putThumbMemCache(job.key, data);
        saveSmartThumbToDB(job.key, data);
        applyThumbToDom(job.key, data);
      } else {
        thumbFailed.add(job.key);
      }
      await new Promise((r) => setTimeout(r, 50));
    }
    thumbBusy = false;
  }

  // Delegated broken-thumbnail fallback
  function handleThumbError(e) {
    const img = e.target;
    if (!img || img.tagName !== "IMG" || !img.classList.contains("row-thumb")) return;
    const audArtBox = img.closest(".aud-art");
    const box = img.closest("[data-tkey]");
    const itemId = img.closest("[data-id]")?.dataset.id || "";
    img.remove();
    if (audArtBox) audArtBox.classList.add("no-art");
    if (box && itemId) {
      const it = itemById.get(itemId);
      if (it && it.type === "video") queueSmartThumb(it);
    }
  }
  DOM.mediaList.addEventListener("error", handleThumbError, true);
  DOM.resumeSlot.addEventListener("error", handleThumbError, true);
  if (DOM.audioBadge) DOM.audioBadge.addEventListener("error", handleThumbError, true);

  async function savePickedToDB(record) {
    try {
      const db = await openDB();
      await new Promise((res, rej) => {
        const tx = db.transaction("picked", "readwrite");
        tx.objectStore("picked").put(record);
        tx.oncomplete = res;
        tx.onerror = () => rej(tx.error);
      });
    } catch {}
  }

  async function deletePickedFromDB(id) {
    try {
      const db = await openDB();
      await new Promise((res, rej) => {
        const tx = db.transaction("picked", "readwrite");
        tx.objectStore("picked").delete(id);
        tx.oncomplete = res;
        tx.onerror = () => rej(tx.error);
      });
    } catch {}
  }

  async function loadPickedFromDB() {
    try {
      const db = await openDB();
      const rows = await new Promise((res, rej) => {
        const tx = db.transaction("picked", "readonly");
        const req = tx.objectStore("picked").getAll();
        req.onsuccess = () => res(req.result || []);
        req.onerror = () => rej(req.error);
      });
      pickedItems = rows.map((r) => prepareItem({
        id: r.id,
        name: r.name,
        folder: "Picked",
        folderKey: "Picked",
        ext: r.ext,
        type: r.type,
        sizeStr: r.sizeStr,
        isPicked: true,
        url: URL.createObjectURL(r.blob)
      }));
    } catch {} finally {
      pickedLoaded = true;
    }
  }

  function modeItems() {
    const out = [];
    const filterMode = prefs.mode !== "all" ? prefs.mode : "";
    const inProg = !!prefs.inProgressOnly;
    const sources = [pickedItems, items];
    for (let s = 0; s < sources.length; s++) {
      const arr = sources[s];
      for (let i = 0; i < arr.length; i++) {
        const it = arr[i];
        if (isHiddenItem(it)) continue;
        if (filterMode && it.type !== filterMode) continue;
        if (inProg) {
          const pos = positions[it.id];
          if (!pos || !(pos.dur > 0) || pos.cur <= 2 || pos.cur >= pos.dur - 5) continue;
        }
        out.push(it);
      }
    }
    return out;
  }

  function sortItemsList(list) {
    const arr = list.length ? [...list] : [];
    if (prefs.sortBy === "recent") {
      arr.sort((a, b) => (b.dateModifiedMs || 0) - (a.dateModifiedMs || 0) || COLLATOR.compare(a.name, b.name));
    } else if (prefs.sortBy === "size") {
      arr.sort((a, b) => parseSizeBytes(b) - parseSizeBytes(a) || COLLATOR.compare(a.name, b.name));
    } else {
      arr.sort((a, b) => COLLATOR.compare(a.name, b.name));
    }
    return arr;
  }

  function renderFolderCrumb(folderList) {
    const crumb = DOM.folderCrumb;
    if (!activeFolderKey || searchQuery.trim()) {
      if (crumb.style.display !== "none") crumb.style.display = "none";
      return;
    }
    const sample = folderList[0];
    const title = sample ? sample.folder : getFolderSub(activeFolderKey);
    crumb.style.display = "flex";
    crumb.innerHTML = `
      <button class="back-btn tap-rim" id="backFoldersBtn">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><polyline points="15 18 9 12 15 6"/></svg>
        <span>Folders</span>
      </button>
      <div class="crumb-name">${esc(title)}</div>`;
    el("backFoldersBtn").onclick = () => {
      activeFolderKey = null;
      render();
    };
  }

  function saveLastState(wasPlaying) {
    if (!currentItem) return;
    const now = Date.now();
    lastState = { id: currentItem.id, wasPlaying: !!wasPlaying, at: now };
    saveJson(LAST_KEY, lastState);
    const fk = getFolderKey(currentItem);
    lastScopes.modes[currentItem.type] = { id: currentItem.id, at: now };
    lastScopes.folders[fk] = { id: currentItem.id, at: now };
    lastScopes.folderModes[`${fk}::${currentItem.type}`] = { id: currentItem.id, at: now };
    saveJson(LAST_SCOPES_KEY, lastScopes);
  }

  function updateScopedLastId(oldId, newItem) {
    let changed = false;
    if (lastState?.id === oldId) {
      lastState = newItem ? { ...lastState, id: newItem.id } : null;
      saveJson(LAST_KEY, lastState);
    }
    ["modes", "folders", "folderModes"].forEach((bucket) => {
      const map = lastScopes[bucket] || {};
      for (const k of Object.keys(map)) {
        if (map[k]?.id === oldId) {
          if (newItem) map[k].id = newItem.id;
          else delete map[k];
          changed = true;
        }
      }
    });
    if (changed) saveJson(LAST_SCOPES_KEY, lastScopes);
  }

  function getScopedLastEntry() {
    const q = searchQuery.trim();
    if (activeFolderKey && !q) {
      if (prefs.mode !== "all") {
        const fm = lastScopes.folderModes[`${activeFolderKey}::${prefs.mode}`];
        if (fm?.id) return { id: fm.id, label: prefs.mode === "video" ? "Last Video Here" : "Last Sound Here" };
      }
      const f = lastScopes.folders[activeFolderKey];
      if (f?.id) return { id: f.id, label: "Last Played Here" };
      return null;
    }
    if (prefs.mode === "video") {
      const m = lastScopes.modes.video;
      return m?.id ? { id: m.id, label: "Last Video Played" } : null;
    }
    if (prefs.mode === "audio") {
      const m = lastScopes.modes.audio;
      return m?.id ? { id: m.id, label: "Last Sound Played" } : null;
    }
    return lastState?.id ? { id: lastState.id, label: "Last Played" } : null;
  }

  function getItemThumbHtml(it) {
    const tKey = it.type === "video" ? getThumbCacheKey(it) : "";
    let thumbSrc = tKey ? (thumbMemCache.get(tKey) || "") : "";
    if (!thumbSrc) {
      if (it.type === "video") queueSmartThumb(it);
      thumbSrc = resolveThumbUrl(it);
    }
    return {
      tKey,
      thumbTag: thumbSrc
        ? `<img class="row-thumb" loading="lazy" decoding="async" src="${esc(thumbSrc)}" alt="">`
        : ""
    };
  }

  function renderResumeCard() {
    const slot = DOM.resumeSlot;
    const scoped = getScopedLastEntry();
    if (!scoped?.id) {
      if (slot.firstChild) slot.innerHTML = "";
      return;
    }
    if (currentItem && (currentItem.id === scoped.id || (activeFolderKey === null && prefs.mode === "all"))) {
      if (slot.firstChild) slot.innerHTML = "";
      return;
    }
    const it = itemById.get(scoped.id);
    if (!it || isHiddenItem(it) || (prefs.mode !== "all" && it.type !== prefs.mode) || (activeFolderKey && !searchQuery.trim() && getFolderKey(it) !== activeFolderKey)) {
      if (slot.firstChild) slot.innerHTML = "";
      return;
    }
    const pos = positions[it.id];
    const durSec = it.dur > 0 ? it.dur : (pos && pos.dur > 0 ? pos.dur : 0);
    const pct = pos && pos.dur > 0 ? Math.min(100, Math.round((pos.cur / pos.dur) * 100)) : 0;
    const timeInfo = pos && pos.dur > 0 ? `${fmtTime(pos.cur)} / ${fmtTime(pos.dur)}` : "";
    const { tKey, thumbTag } = getItemThumbHtml(it);
    const durTag = durSec > 0 ? `<span class="dur-badge">${fmtTime(durSec)}</span>` : "";
    const stageClosed = !stageWrap.classList.contains("open");
    const showFolder = !(activeFolderKey && !searchQuery.trim());

    slot.innerHTML = `
      <div class="resume-card tap-rim ${stageClosed ? "comet-rim" : ""}" id="resumeHeroBtn" data-id="${esc(it.id)}">
        <div class="resume-thumb ${it.type === "audio" ? "aud" : ""}" ${tKey ? `data-tkey="${esc(tKey)}"` : ""}>
          ${it.type === "video" ? VID_ICON : AUD_ICON}${thumbTag}
          <span class="resume-play-badge">${MINI_PLAY_SVG}</span>
          ${durTag}
        </div>
        <div class="row-body">
          <div class="resume-tag">
            <svg width="10" height="10" viewBox="0 0 24 24" fill="currentColor"><polygon points="6 4 20 12 6 20 6 4"/></svg>
            <span>${esc(scoped.label)}</span>
          </div>
          <div class="row-title">${esc(it.name)}</div>
          <div class="row-meta">
            <span class="ext-tag">${esc(it.ext || it.type)}</span>
            ${showFolder ? `<span dir="auto" style="unicode-bidi:isolate;">${esc(it.folder)}</span>` : ""}
            ${timeInfo ? `${showFolder ? `<span aria-hidden="true">·</span>` : ""}<span dir="ltr" style="unicode-bidi:isolate;">${esc(timeInfo)}</span>` : ""}
          </div>
          ${pct > 1 ? `<div class="resume-inline-bar"><div class="resume-inline-fill" style="width:${pct}%"></div></div>` : ""}
        </div>
      </div>`;
    el("resumeHeroBtn").onclick = () => jumpToAndPlay(it);
  }

  function jumpToAndPlay(it) {
    if (!it) return;
    activeFolderKey = getFolderKey(it);
    render();
    const idx = currentQueue.findIndex((x) => x.id === it.id);
    if (idx >= 0) playItem(currentQueue[idx], idx);
    else {
      currentQueue = [it];
      playItem(it, 0);
    }
  }

  function getPendingMoveList() {
    if (!pendingMove) return [];
    return Array.isArray(pendingMove) ? pendingMove : [pendingMove];
  }

  function renderMoveBanner() {
    const slot = DOM.moveSlot;
    const list = getPendingMoveList();
    if (!list.length) {
      if (slot.firstChild) slot.innerHTML = "";
      return;
    }
    const canPasteHere = activeFolderKey && activeFolderKey !== "Picked" && list.some((x) => getFolderKey(x) !== activeFolderKey);
    const label = list.length === 1 ? `Move: ${list[0].name}` : `Move ${list.length} files`;
    slot.innerHTML = `
      <div class="move-bar">
        <div class="move-info">${esc(label)}</div>
        <div class="move-actions">
          ${canPasteHere ? `<button class="back-btn tap-rim" id="pasteHereBtn" style="background:var(--well);border-color:var(--accent-border);color:var(--accent);">Paste</button>` : ""}
          <button class="back-btn tap-rim" id="chooseDestBtn">To Folder</button>
          <button class="back-btn tap-rim" id="cancelMoveBtn">Cancel</button>
        </div>
      </div>`;
    if (el("pasteHereBtn")) el("pasteHereBtn").onclick = () => executeMove(list, activeFolderKey);
    el("chooseDestBtn").onclick = openMoveDestSheet;
    el("cancelMoveBtn").onclick = () => { pendingMove = null; renderMoveBanner(); };
  }

  function exitSelectMode() {
    selectMode = false;
    selectedIds.clear();
    multiDeleteArmed = false;
    syncMultiBar();
  }

  function syncMultiBar() {
    const bar = DOM.multiBar;
    const nowBar = DOM.bottomBar;
    if (!bar) return;
    if (!selectMode) {
      bar.style.display = "none";
      if (nowBar && currentItem && !stageWrap.classList.contains("open")) nowBar.style.display = "block";
      return;
    }
    bar.style.display = "block";
    if (nowBar) nowBar.style.display = "none";
    const cnt = selectedIds.size;
    DOM.multiCount.textContent = `${cnt} selected`;
    const allSelected = currentQueue.length > 0 && currentQueue.every((x) => selectedIds.has(x.id));
    DOM.multiAllBtn.textContent = allSelected ? "Clear All" : "Select All";
    DOM.multiDelBtn.classList.toggle("danger-armed", multiDeleteArmed);
    DOM.multiDelBtn.textContent = multiDeleteArmed ? `Confirm (${cnt})` : "Delete";
  }

  function syncBottomDock() {
    const inSubView = activeFolderKey !== null || !!searchQuery.trim() || prefs.inProgressOnly;
    const btBack = DOM.btBackBtn;
    const btAct = DOM.btActionBtn;
    const btFil = DOM.btFilterBtn;
    const btSet = DOM.btSettingsBtn;
    if (!btBack) return;

    const sig = `${inSubView ? 1 : 0}|${selectMode ? 1 : 0}|${reorderMode ? 1 : 0}|${prefs.mode}`;
    if (sig !== lastDockSig) {
      lastDockSig = sig;
      if (inSubView) {
        btBack.className = "btab tap-rim back-ready";
        btBack.title = "Back";
        btBack.setAttribute("aria-label", "Back");
        btBack.innerHTML = `<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><polyline points="15 18 9 12 15 6"/></svg>`;
        if (btAct) {
          btAct.style.display = "inline-flex";
          btAct.className = `btab tap-rim ${selectMode ? "active" : ""}`;
          btAct.title = selectMode ? "Done" : "Select";
          btAct.setAttribute("aria-label", btAct.title);
          btAct.innerHTML = `<svg width="19" height="19" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="3" width="18" height="18" rx="5"/><path d="m9 12 2 2 4-4"/></svg>`;
        }
      } else {
        btBack.className = "btab tap-rim active";
        btBack.title = "Folders";
        btBack.setAttribute("aria-label", "Folders");
        btBack.innerHTML = `<svg width="19" height="19" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z"/></svg>`;
        if (btAct) btAct.style.display = "none";
      }

      const modeLbl = prefs.mode === "video" ? "Videos" : (prefs.mode === "audio" ? "Sounds" : "All");
      btFil.className = `btab tap-rim ${prefs.mode !== "all" ? "active" : ""}`;
      btFil.title = `Filter: ${modeLbl}`;
      btFil.setAttribute("aria-label", btFil.title);
      btFil.innerHTML = `<svg width="19" height="19" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="22 3 2 3 10 12.46 10 19 14 21 14 12.46 22 3"/></svg>`;
      if (btSet) btSet.style.display = "none";
    }
    syncMultiBar();
    if (typeof syncDockPillToActive === "function") requestAnimationFrame(() => syncDockPillToActive(false));
  }

  function disconnectListObserver() {
    if (listObserver) {
      listObserver.disconnect();
      listObserver = null;
    }
  }

  function buildMediaRowHtml(it, idx, opts) {
    const { useVideoGrid, useAudioBare } = opts;
    const isPlaying = currentItem && currentItem.id === it.id;
    const pos = positions[it.id];
    const durSec = it.dur > 0 ? it.dur : (pos && pos.dur > 0 ? pos.dur : 0);
    const pct = pos && pos.dur > 0 ? Math.min(100, Math.round((pos.cur / pos.dur) * 100)) : 0;
    const metaParts = useVideoGrid ? [] : [`<span dir="auto" style="unicode-bidi:isolate;">${esc(it.folder)}</span>`];
    if (it.sizeStr) metaParts.push(`<span dir="ltr" style="unicode-bidi:isolate;">${esc(it.sizeStr)}</span>`);
    if (durSec > 0 && useAudioBare) metaParts.push(`<span dir="ltr" style="unicode-bidi:isolate;">${fmtTime(durSec)}</span>`);
    if (pos && pos.dur > 0 && pct > 2 && pct < 98) metaParts.push(`<span dir="ltr" style="unicode-bidi:isolate;">${fmtTime(pos.cur)} / ${fmtTime(pos.dur)}</span>`);

    const { tKey, thumbTag } = getItemThumbHtml(it);
    const durTag = durSec > 0 ? `<span class="dur-badge">${fmtTime(durSec)}</span>` : "";
    const thumbProgress = useVideoGrid && pct > 2 ? `<div class="resume-bar"><div class="resume-fill" style="width:${pct}%"></div></div>` : "";
    const hasSrt = it.type === "video" && it.id.startsWith("/") && srtBaseSet.has(it.id.replace(/\.[^.]+$/, "").toLowerCase());
    const leadVisual = useAudioBare
      ? (thumbTag
          ? `<div class="type-box aud-art"><span class="track-num">${String(idx + 1).padStart(2, "0")}</span>${thumbTag}</div>`
          : `<span class="track-num">${String(idx + 1).padStart(2, "0")}</span>`)
      : `<div class="type-box ${it.type === "video" ? "vid-thumb" : ""}" ${tKey ? `data-tkey="${esc(tKey)}"` : ""}>${it.type === "video" ? VID_ICON : AUD_ICON}${thumbTag}${durTag}${thumbProgress}</div>`;

    const isSel = selectMode && selectedIds.has(it.id);
    const vidStatsRight = pct >= 98
      ? `<span class="done-tag">✓ Done</span>`
      : (pos && pos.dur > 0 && pct > 2 ? `<span>${fmtTime(pos.cur)} / ${fmtTime(pos.dur)}</span>` : "");
    return `
      <div class="media-row tap-rim ${isPlaying ? "playing" : ""} ${isSel ? "selected" : ""}" data-idx="${idx}" data-id="${esc(it.id)}">
        ${leadVisual}
        <div class="row-body">
          <div class="row-title">${esc(it.name)}</div>
          <div class="row-meta">
            <span class="ext-tag">${esc(it.ext || it.type)}</span>
            ${hasSrt ? '<span class="ext-tag srt-tag">SRT</span>' : ""}
            ${useVideoGrid ? "" : metaParts.join('<span aria-hidden="true">·</span>')}
          </div>
          ${useVideoGrid ? `<div class="row-sub-stats"><span>${esc(it.sizeStr || "")}</span>${vidStatsRight}</div>` : ""}
        </div>
        ${selectMode
          ? `<span class="sel-check">${isSel ? CHECK_SVG : ""}</span>`
          : (it.isPicked
              ? `<button class="row-act tap-rim" data-del="${esc(it.id)}" title="Remove" aria-label="Remove">${REMOVE_SVG}</button>`
              : `<button class="row-act tap-rim" data-file-menu="${idx}" title="Options" aria-label="File options">${MORE_SVG}</button>`)}
        ${!useVideoGrid && pct > 2 ? `<div class="resume-bar"><div class="resume-fill" style="width:${pct}%"></div></div>` : ""}
      </div>`;
  }

  function appendMediaChunk(limitCount) {
    if (renderedCount >= renderedList.length) {
      const oldSent = el("listSentinel");
      if (oldSent) oldSent.remove();
      disconnectListObserver();
      return;
    }
    const end = Math.min(renderedList.length, limitCount || (renderedCount + CHUNK_SIZE));
    const parts = [];
    for (let i = renderedCount; i < end; i++) {
      parts.push(buildMediaRowHtml(renderedList[i], i, renderedOpts));
    }
    renderedCount = end;

    const oldSent = el("listSentinel");
    if (oldSent) oldSent.remove();

    const tpl = document.createElement("template");
    tpl.innerHTML = parts.join("");
    DOM.mediaList.appendChild(tpl.content);

    if (renderedCount < renderedList.length) {
      const sent = document.createElement("div");
      sent.id = "listSentinel";
      sent.style.cssText = "height:2px;grid-column:1/-1;";
      DOM.mediaList.appendChild(sent);
      if (listObserver) listObserver.observe(sent);
    } else {
      disconnectListObserver();
    }
    updateScrubberVisibility();
  }

  function ensureRenderedUpToRatio(frac) {
    if (renderedCount >= renderedList.length) return;
    const targetCount = Math.min(renderedList.length, Math.ceil(renderedList.length * Math.max(0.1, frac)) + CHUNK_SIZE);
    if (targetCount > renderedCount) appendMediaChunk(targetCount);
  }

  function updatePlayingRowInPlace(prevId, nextId) {
    if (prevId === nextId) return;
    const rows = DOM.mediaList.children;
    for (let i = 0; i < rows.length; i++) {
      const r = rows[i];
      if (!r.dataset || !r.dataset.id) continue;
      if (r.dataset.id === prevId) r.classList.remove("playing");
      else if (r.dataset.id === nextId) r.classList.add("playing");
    }
  }

  function toggleRowSelectionInPlace(row, it) {
    if (selectedIds.has(it.id)) selectedIds.delete(it.id);
    else selectedIds.add(it.id);
    multiDeleteArmed = false;
    const isSel = selectedIds.has(it.id);
    row.classList.toggle("selected", isSel);
    const chk = row.querySelector(".sel-check");
    if (chk) chk.innerHTML = isSel ? CHECK_SVG : "";
    syncMultiBar();
  }

  function syncVisibleSelectionInPlace() {
    const rows = DOM.mediaList.children;
    for (let i = 0; i < rows.length; i++) {
      const r = rows[i];
      const id = r.dataset?.id;
      if (!id) continue;
      const isSel = selectedIds.has(id);
      r.classList.toggle("selected", isSel);
      const chk = r.querySelector(".sel-check");
      if (chk) chk.innerHTML = isSel ? CHECK_SVG : "";
    }
    syncMultiBar();
  }

  function render() {
    disconnectListObserver();
    renderResumeCard();
    renderMoveBanner();
    renderUndoSlot();
    syncBottomDock();

    const q = searchQuery.trim().toLowerCase();
    const byMode = modeItems();
    const container = DOM.mediaList;
    const reorderBtn = DOM.reorderBtn;

    // Search view OR Inside-folder view OR In-Progress view
    if (q || activeFolderKey !== null || prefs.inProgressOnly) {
      if (reorderBtn) reorderBtn.style.display = "none";
      const filtered = [];
      for (let i = 0; i < byMode.length; i++) {
        const it = byMode[i];
        if (q) {
          if (it._nameLower.includes(q) || it._folderLower.includes(q)) filtered.push(it);
        } else if (activeFolderKey !== null) {
          if (getFolderKey(it) === activeFolderKey) filtered.push(it);
        } else {
          filtered.push(it);
        }
      }
      const list = sortItemsList(filtered);

      if (!q && !prefs.inProgressOnly && !list.length) {
        activeFolderKey = null;
        render();
        return;
      }

      if (DOM.searchCount) {
        DOM.searchCount.textContent = q ? `${list.length} ${list.length === 1 ? "match" : "matches"}` : "";
      }

      renderFolderCrumb(list);
      currentQueue = list;
      DOM.countPill.textContent = `${list.length} ${list.length === 1 ? "file" : "files"}`;

      if (!list.length) {
        renderedList = [];
        renderedCount = 0;
        container.className = "media-list";
        container.innerHTML = `
          <div class="empty">
            <div class="empty-title">${prefs.inProgressOnly ? "Nothing in progress" : "No matching files"}</div>
            <div class="empty-sub">${prefs.inProgressOnly ? "Videos and sounds you pause mid-way appear here." : "Try clearing your search or switching filters."}</div>
            <button class="icon-btn tap-rim" id="emptyResetBtn">${prefs.inProgressOnly ? "Show All Files" : "Clear Search"}</button>
          </div>`;
        if (el("emptyResetBtn")) el("emptyResetBtn").onclick = () => {
          if (prefs.inProgressOnly) {
            prefs.inProgressOnly = false;
            saveJson(PREFS_KEY, prefs);
            syncTabs();
          }
          searchQuery = ""; DOM.searchInput.value = ""; DOM.clearSearchBtn.classList.remove("show");
          render();
        };
        updateScrubberVisibility();
        return;
      }

      const allAudio = list.every((x) => x.type === "audio");
      const hasVideo = list.some((x) => x.type === "video");
      const useVideoGrid = !selectMode && hasVideo && !allAudio;
      const useAudioBare = !selectMode && allAudio;
      container.className = useVideoGrid ? "media-list video-grid" : (useAudioBare ? "media-list audio-bare" : "media-list");

      renderedList = list;
      renderedCount = 0;
      renderedOpts = { useVideoGrid, useAudioBare };
      container.innerHTML = "";

      if (list.length > CHUNK_SIZE && "IntersectionObserver" in window) {
        listObserver = new IntersectionObserver((entries) => {
          if (entries.some((en) => en.isIntersecting)) appendMediaChunk();
        }, { rootMargin: "420px 0px" });
      }
      appendMediaChunk(CHUNK_SIZE);
      return;
    }

    // Root Folder-First View
    renderedList = [];
    renderedCount = 0;
    if (DOM.searchCount) DOM.searchCount.textContent = "";
    container.className = "media-list folder-grid";
    DOM.folderCrumb.style.display = "none";

    const folderMap = new Map();
    for (let i = 0; i < byMode.length; i++) {
      const it = byMode[i];
      const key = getFolderKey(it);
      let grp = folderMap.get(key);
      if (!grp) {
        grp = { key, name: it.folder || "Storage", sub: getFolderSub(key), vids: 0, auds: 0, total: 0, bytes: 0, latestMs: 0, _vidTop: [], _audTop: [] };
        folderMap.set(key, grp);
      }
      grp.total++;
      grp.bytes += parseSizeBytes(it);
      const itMs = it.dateModifiedMs || 0;
      if (itMs > grp.latestMs) grp.latestMs = itMs;
      if (it.type === "video") {
        grp.vids++;
        if (grp._vidTop.length < 3) {
          grp._vidTop.push(it);
          grp._vidTop.sort((a, b) => (b.dateModifiedMs || 0) - (a.dateModifiedMs || 0));
        } else if (itMs > (grp._vidTop[2].dateModifiedMs || 0)) {
          grp._vidTop[2] = it;
          grp._vidTop.sort((a, b) => (b.dateModifiedMs || 0) - (a.dateModifiedMs || 0));
        }
      } else {
        grp.auds++;
        if (grp._audTop.length < 3) {
          grp._audTop.push(it);
          grp._audTop.sort((a, b) => (b.dateModifiedMs || 0) - (a.dateModifiedMs || 0));
        } else if (itMs > (grp._audTop[2].dateModifiedMs || 0)) {
          grp._audTop[2] = it;
          grp._audTop.sort((a, b) => (b.dateModifiedMs || 0) - (a.dateModifiedMs || 0));
        }
      }
    }

    const orderIdx = new Map(folderOrder.map((k, i) => [k, i]));
    const folders = Array.from(folderMap.values()).sort((a, b) => {
      const ia = orderIdx.has(a.key) ? orderIdx.get(a.key) : 999999;
      const ib = orderIdx.has(b.key) ? orderIdx.get(b.key) : 999999;
      if (ia !== ib) return ia - ib;
      if (a.key === "Picked") return -1;
      if (b.key === "Picked") return 1;
      if (prefs.sortBy === "recent") return b.latestMs - a.latestMs || COLLATOR.compare(a.name, b.name);
      if (prefs.sortBy === "size") return b.bytes - a.bytes || COLLATOR.compare(a.name, b.name);
      return COLLATOR.compare(a.name, b.name);
    });

    if (reorderBtn) {
      reorderBtn.style.display = folders.length > 1 ? "inline-flex" : "none";
      reorderBtn.classList.toggle("primary", reorderMode);
    }
    if (folders.length <= 1) reorderMode = false;

    DOM.countPill.textContent = `${folders.length} ${folders.length === 1 ? "folder" : "folders"} · ${byMode.length} files`;

    if (!folders.length) {
      const hasAny = pickedItems.length + items.length > 0;
      container.innerHTML = `
        <div class="empty">
          <div class="empty-title">${hasAny ? "No visible files" : "No local media loaded yet"}</div>
          <div class="empty-sub">${hasAny ? "Switch tabs, unhide items, or scan again." : "Scan visible storage folders (respects .nomedia) or pick local files."}</div>
          ${hasAny
            ? '<button class="icon-btn tap-rim" id="emptyAllBtn">Show All</button>'
            : '<button class="icon-btn primary tap-rim" id="emptyScanBtn">Scan Device Media</button>'}
        </div>`;
      if (el("emptyAllBtn")) el("emptyAllBtn").onclick = () => { prefs.mode = "all"; prefs.inProgressOnly = false; saveJson(PREFS_KEY, prefs); syncTabs(); render(); };
      if (el("emptyScanBtn")) el("emptyScanBtn").onclick = scanDevice;
      updateScrubberVisibility();
      return;
    }

    // Identify the most recently played folder (if any) for subtle LAST pill
    let lastFolderKey = "";
    let lastFolderAt = 0;
    if (lastScopes && lastScopes.folders) {
      for (const fk in lastScopes.folders) {
        const rec = lastScopes.folders[fk];
        if (rec && (rec.at || 0) > lastFolderAt) {
          lastFolderAt = rec.at || 0;
          lastFolderKey = fk;
        }
      }
    }

    renderedFolderKeys = folders.map((f) => f.key);
    container.innerHTML = folders.map((f, fIdx) => {
      const counts = [];
      if (f.vids) counts.push(`${f.vids} ${f.vids === 1 ? "video" : "videos"}`);
      if (f.auds) counts.push(`${f.auds} ${f.auds === 1 ? "audio" : "audios"}`);
      const sizeTxt = fmtBytes(f.bytes);
      if (sizeTxt) counts.push(sizeTxt);
      const isLast = !!(lastFolderKey && f.key === lastFolderKey);
      const previewItems = f._vidTop.length ? f._vidTop.slice(0, 3) : f._audTop.slice(0, 3);
      let folderVisualHtml = `<div class="folder-icon">${FLD_ICON}</div>`;
      if (previewItems.length) {
        const renderLayer = (it, cls, showIcon) => {
          const { tKey, thumbTag } = getItemThumbHtml(it);
          return `<div class="fstack-card ${cls}" data-id="${esc(it.id)}"${tKey ? ` data-tkey="${esc(tKey)}"` : ""}>${showIcon ? FLD_ICON : ""}${thumbTag}</div>`;
        };
        const layers = [];
        layers.push(renderLayer(previewItems[0], "fstack-front", true));
        if (previewItems.length === 2) {
          layers.push(renderLayer(previewItems[1], "fstack-back-r", true));
        } else if (previewItems.length >= 3) {
          layers.push(renderLayer(previewItems[1], "fstack-back-r", true));
          layers.push(renderLayer(previewItems[2], "fstack-back-l", true));
        }
        folderVisualHtml = `<div class="folder-thumb-stack count-${Math.min(3, previewItems.length)}">${layers.join("")}</div>`;
      }
      return `
        <div class="folder-card tap-rim${isLast ? " is-last-folder" : ""}" data-folder-key="${esc(f.key)}">
          ${isLast ? '<span class="folder-badge-last">LAST</span>' : ""}
          <div class="folder-shell">
            <div class="folder-hero">
              ${!reorderMode && f.key !== "Picked" ? `<button class="folder-menu-fab tap-rim" data-folder-menu="${esc(f.key)}" data-folder-name="${esc(f.name)}" title="Folder options" aria-label="Folder options">${MORE_SVG}</button>` : ""}
              ${folderVisualHtml}
            </div>
            <div class="folder-card-info">
              <div class="folder-title-row">
                <span class="folder-title-ico">${FLD_ICON}</span>
                <span class="folder-name" dir="auto" style="unicode-bidi:isolate;">${esc(f.name)}</span>
              </div>
              <div class="folder-meta" dir="ltr" style="unicode-bidi:isolate;">${counts.join(" · ")}</div>
              ${reorderMode
                ? `<div class="folder-reorder-row">
                    <button class="row-act tap-rim" data-move-folder="-1" data-fidx="${fIdx}" ${fIdx === 0 ? 'disabled style="opacity:0.3"' : ""} title="Move earlier" aria-label="Move earlier">${UP_SVG}</button>
                    <button class="row-act tap-rim" data-move-folder="1" data-fidx="${fIdx}" ${fIdx === folders.length - 1 ? 'disabled style="opacity:0.3"' : ""} title="Move later" aria-label="Move later">${DOWN_SVG}</button>
                  </div>`
                : ""}
            </div>
          </div>
        </div>`;
    }).join("");
    updateScrubberVisibility();
  }

  function syncTabs() {
    document.querySelectorAll(".mode-pill").forEach((b) => {
      b.classList.toggle("active", b.dataset.mode === prefs.mode);
    });
    document.querySelectorAll("[data-sort]").forEach((b) => {
      b.classList.toggle("active", b.dataset.sort === prefs.sortBy);
    });
    if (DOM.inProgressBtn) {
      DOM.inProgressBtn.classList.toggle("active", !!prefs.inProgressOnly);
    }
  }

  // Unified rAF-Coalesced Scroll Controller (Fast-Scroll Scrubber + Smart Scroll-Reveal Chrome)
  let scrubWakeTimer = null;
  let scrubberDragging = false;
  let scrollRafPending = false;
  let lastFastScrollY = 0;
  let lastFastScrollAt = 0;

  const scrollChrome = {
    lastY: Math.max(0, window.scrollY || 0),
    lastTs: performance.now(),
    downAccum: 0,
    upAccum: 0,
    hidden: false,
    suppressUntil: 0
  };

  function updateScrubberVisibility() {
    const sc = DOM.fastScrubber;
    if (!sc) return;
    if (document.documentElement.scrollHeight <= window.innerHeight * 2.5) {
      sc.classList.remove("awake", "dragging");
    }
  }

  function positionFastThumb(curY, maxScroll) {
    const sc = DOM.fastScrubber;
    const th = DOM.fastThumb;
    const bd = DOM.fastBadge;
    if (!sc || !th) return;
    const frac = Math.max(0, Math.min(1, curY / Math.max(1, maxScroll)));
    const trackH = Math.max(44, sc.clientHeight - 44);
    th.style.transform = `translate3d(0, ${Math.round(frac * trackH)}px, 0)`;
    if (bd) bd.textContent = `${Math.round(frac * 100)}%`;
  }

  function applyChrome(nextHidden, curY) {
    const hdr = DOM.topHeader;
    const dock = DOM.bottomDock;
    const scrolled = curY > 12;
    if (hdr) {
      hdr.classList.toggle("scrolled", scrolled);
      hdr.classList.toggle("chrome-hidden", nextHidden);
    }
    if (dock) {
      dock.classList.toggle("chrome-hidden", nextHidden);
    }
    if (scrollChrome.hidden !== nextHidden) {
      scrollChrome.suppressUntil = performance.now() + 580;
      scrollChrome.downAccum = 0;
      scrollChrome.upAccum = 0;
    }
    document.body.classList.toggle("chrome-hidden", nextHidden);
    scrollChrome.hidden = nextHidden;
  }

  function processScrollFrame() {
    scrollRafPending = false;
    const rawY = window.scrollY || 0;
    const winH = window.innerHeight;
    const docH = document.documentElement.scrollHeight;
    const maxScroll = Math.max(0, docH - winH);
    const curY = Math.max(0, Math.min(maxScroll, rawY));
    const now = performance.now();

    const sc = DOM.fastScrubber;
    if (sc && !scrubberDragging) {
      if (docH <= winH * 2.5) {
        sc.classList.remove("awake");
      } else {
        const dyFast = Math.abs(rawY - lastFastScrollY);
        const dtFast = Math.max(16, now - lastFastScrollAt);
        lastFastScrollY = rawY;
        lastFastScrollAt = now;
        if (dyFast / dtFast > 0.7 || sc.classList.contains("awake")) {
          sc.classList.add("awake");
          positionFastThumb(curY, maxScroll);
          clearTimeout(scrubWakeTimer);
          scrubWakeTimer = setTimeout(() => {
            if (!scrubberDragging) sc.classList.remove("awake");
          }, 1300);
        }
      }
    }

    if (DOM.topHeader) DOM.topHeader.classList.toggle("scrolled", curY > 12);
    const sheetOpen = DOM.sheetBackdrop.classList.contains("open");
    if (sheetOpen || document.body.classList.contains("in-pip") || document.fullscreenElement || now < scrollChrome.suppressUntil) {
      scrollChrome.lastY = curY;
      scrollChrome.lastTs = now;
      scrollChrome.downAccum = 0;
      scrollChrome.upAccum = 0;
      return;
    }

    if (maxScroll <= 40 || curY <= 16) {
      if (scrollChrome.hidden) applyChrome(false, curY);
      scrollChrome.lastY = curY;
      scrollChrome.lastTs = now;
      scrollChrome.downAccum = 0;
      scrollChrome.upAccum = 0;
      return;
    }

    const dt = Math.max(8, now - (scrollChrome.lastTs || now));
    const dy = curY - scrollChrome.lastY;
    scrollChrome.lastY = curY;
    scrollChrome.lastTs = now;
    if (dy === 0) return;

    if (dy > 0) {
      scrollChrome.upAccum = 0;
      scrollChrome.downAccum += dy;
      if (!scrollChrome.hidden && scrollChrome.downAccum >= 18 && curY > 28) {
        applyChrome(true, curY);
        scrollChrome.downAccum = 0;
      }
    } else {
      scrollChrome.downAccum = 0;
      const upStep = -dy;
      const upVelocity = upStep / dt;
      scrollChrome.upAccum += upStep;
      const revealDist = curY >= maxScroll - 12 ? 96 : 72;
      const fastEnough = upVelocity >= 0.45 || upStep >= 12;
      if (scrollChrome.hidden && ((scrollChrome.upAccum >= revealDist && fastEnough) || scrollChrome.upAccum >= 160)) {
        applyChrome(false, curY);
        scrollChrome.upAccum = 0;
      }
    }
  }

  window.addEventListener("scroll", () => {
    if (!scrollRafPending) {
      scrollRafPending = true;
      requestAnimationFrame(processScrollFrame);
    }
  }, { passive: true });

  if (DOM.fastScrubber) {
    const sc = DOM.fastScrubber;
    const scrubToY = (clientY) => {
      const rect = sc.getBoundingClientRect();
      const frac = Math.max(0, Math.min(1, (clientY - rect.top) / Math.max(1, rect.height)));
      ensureRenderedUpToRatio(frac);
      const maxScroll = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
      const targetY = Math.round(frac * maxScroll);
      window.scrollTo(0, targetY);
      positionFastThumb(targetY, maxScroll);
    };
    sc.addEventListener("touchstart", (e) => {
      if (!sc.classList.contains("awake") || e.touches.length !== 1) return;
      scrubberDragging = true;
      sc.classList.add("dragging");
      clearTimeout(scrubWakeTimer);
      scrubToY(e.touches[0].clientY);
      e.preventDefault();
    }, { passive: false });
    sc.addEventListener("touchmove", (e) => {
      if (!scrubberDragging || e.touches.length !== 1) return;
      scrubToY(e.touches[0].clientY);
      e.preventDefault();
    }, { passive: false });
    ["touchend", "touchcancel"].forEach((ev) => {
      sc.addEventListener(ev, () => {
        if (!scrubberDragging) return;
        scrubberDragging = false;
        sc.classList.remove("dragging");
        clearTimeout(scrubWakeTimer);
        scrubWakeTimer = setTimeout(() => sc.classList.remove("awake"), 1000);
      });
    });
  }

  // Web Audio DSP (declarative presets, zero redundant re-wiring)
  function ensureDSP() {
    if (dsp) return dsp;
    const AC = window.AudioContext || window.webkitAudioContext;
    if (!AC) return null;
    try {
      const ctx = new AC({ latencyHint: "playback" });
      const src = ctx.createMediaElementSource(player);
      const hp = ctx.createBiquadFilter();
      hp.type = "highpass";
      const low = ctx.createBiquadFilter();
      low.type = "lowshelf";
      low.frequency.value = 150;
      const mid = ctx.createBiquadFilter();
      mid.type = "peaking";
      mid.frequency.value = 2300;
      mid.Q.value = 0.85;
      const comp = ctx.createDynamicsCompressor();
      const gain = ctx.createGain();
      dsp = { ctx, src, hp, low, mid, comp, gain };
      return dsp;
    } catch { return null; }
  }

  function applyAudioDSP() {
    const mode = getDspMode();
    if (inlineExo.active) {
      const b = getBridge();
      const preset = DSP_PRESETS[mode];
      if (!preset || mode === "off") {
        b?.inlinePlayerSetAudioDsp?.(JSON.stringify({ enabled: false }));
      } else if (typeof b?.inlinePlayerSetAudioDsp === "function" && preset.exo) {
        b.inlinePlayerSetAudioDsp(JSON.stringify(Object.assign({ enabled: true }, preset.exo)));
      } else {
        const exoPreset = mode === "night" ? "night" : (mode === "cinema" ? "cinema" : (mode === "bass" ? "bass" : "voice"));
        b?.inlinePlayerSetAudioPreset?.(exoPreset);
      }
      appliedDspMode = mode;
      return;
    }
    if (mode === "off" && !dsp) {
      appliedDspMode = "off";
      return;
    }
    const node = ensureDSP();
    if (!node) {
      if (mode !== "off") {
        setDspMode("off");
        saveJson(PREFS_KEY, prefs);
        showStageNote("Audio filter blocked by WebView");
      }
      return;
    }
    const { ctx, src, hp, low, mid, comp, gain } = node;
    if (ctx.state === "suspended") ctx.resume().catch(() => {});
    if (mode === appliedDspMode) return;
    appliedDspMode = mode;

    try { src.disconnect(); hp.disconnect(); low.disconnect(); mid.disconnect(); comp.disconnect(); gain.disconnect(); } catch {}

    const preset = DSP_PRESETS[mode];
    if (!preset) {
      gain.gain.value = 1;
      src.connect(gain);
      gain.connect(ctx.destination);
      return;
    }

    hp.frequency.value = preset.hp;
    low.gain.value = preset.low;
    mid.gain.value = preset.mid;
    comp.threshold.value = preset.thresh;
    comp.knee.value = preset.knee;
    comp.ratio.value = preset.ratio;
    comp.attack.value = preset.atk;
    comp.release.value = preset.rel;
    gain.gain.value = preset.gain;

    src.connect(hp);
    hp.connect(low);
    low.connect(mid);
    mid.connect(comp);
    comp.connect(gain);
    gain.connect(ctx.destination);
  }

  let lastMediaPosSyncAt = 0;
  function syncMediaPositionState(force = false) {
    if (!currentItem || !("mediaSession" in navigator) || typeof navigator.mediaSession.setPositionState !== "function") return;
    const now = Date.now();
    if (!force && now - lastMediaPosSyncAt < 1500) return;
    const dur = inlineExo.active ? ((inlineExo.durationMs || 0) / 1000) : (player.duration || 0);
    const cur = inlineExo.active ? ((inlineExo.positionMs || 0) / 1000) : (player.currentTime || 0);
    if (!Number.isFinite(dur) || dur <= 0 || !Number.isFinite(cur)) return;
    lastMediaPosSyncAt = now;
    try {
      navigator.mediaSession.setPositionState({
        duration: dur,
        playbackRate: Math.max(0.25, Math.min(4, SPEEDS[prefs.speedIdx] || 1)),
        position: Math.max(0, Math.min(dur, cur))
      });
    } catch {}
  }

  // System MediaSession
  function syncMediaSession() {
    if (!currentItem || !("mediaSession" in navigator)) return;
    clearTimeout(mediaSyncTimer);
    mediaSyncTimer = setTimeout(() => {
      if (!currentItem) return;
      try {
        navigator.mediaSession.metadata = new MediaMetadata({
          title: currentItem.name,
          artist: currentItem.folder || "MX Lite",
          album: currentItem.type === "audio" ? "Local Audio" : "Local Video"
        });
        const isPaused = inlineExo.active ? !inlineExo.isPlaying : player.paused;
        navigator.mediaSession.playbackState = isPaused ? "paused" : "playing";
        syncMediaPositionState(true);
        navigator.mediaSession.setActionHandler("play", () => {
          if (inlineExo.active) getBridge()?.inlinePlayerPlay?.();
          else player.play().catch(() => {});
        });
        navigator.mediaSession.setActionHandler("pause", () => {
          if (inlineExo.active) getBridge()?.inlinePlayerPause?.();
          else player.pause();
        });
        navigator.mediaSession.setActionHandler("previoustrack", () => stepQueue(-1));
        navigator.mediaSession.setActionHandler("nexttrack", () => stepQueue(1));
        navigator.mediaSession.setActionHandler("seekbackward", () => seekBy(-10, "left"));
        navigator.mediaSession.setActionHandler("seekforward", () => seekBy(10, "right"));
        navigator.mediaSession.setActionHandler("seekto", (d) => {
          if (!d || !Number.isFinite(d.seekTime)) return;
          if (inlineExo.active && inlineExo.durationMs > 0) {
            const nextMs = Math.max(0, Math.min(inlineExo.durationMs, Math.floor(d.seekTime * 1000)));
            inlineExo.positionMs = nextMs;
            inlineExo.seekFreezeUntil = Date.now() + 900;
            getBridge()?.inlinePlayerSeek?.(nextMs);
          } else if (Number.isFinite(player.duration)) {
            player.currentTime = Math.max(0, Math.min(player.duration, d.seekTime));
          }
        });
      } catch {}
    }, 140);
  }

  // Subtitle Parser & Loader (.srt / .vtt)
  function toSec(ts) {
    const parts = ts.replace(",", ".").trim().split(":");
    if (parts.length === 3) return (+parts[0]) * 3600 + (+parts[1]) * 60 + (+parts[2]);
    if (parts.length === 2) return (+parts[0]) * 60 + (+parts[1]);
    return 0;
  }

  function parseSrt(raw) {
    const clean = String(raw || "").replace(/^\uFEFF/, "").replace(/\r\n/g, "\n").replace(/\r/g, "\n");
    const blocks = clean.split(/\n{2,}/);
    const cues = [];
    for (let i = 0; i < blocks.length; i++) {
      const b = blocks[i];
      if (!b || b.startsWith("WEBVTT") || b.startsWith("NOTE") || b.startsWith("STYLE")) continue;
      const lines = b.split("\n").map((l) => l.trimEnd()).filter(Boolean);
      const timeIdx = lines.findIndex((l) => l.includes("-->"));
      if (timeIdx < 0) continue;
      const m = lines[timeIdx].match(/(\d{1,2}:?\d{2}:\d{2}[.,]\d{1,3}|\d{1,2}:\d{2}[.,]\d{1,3})\s*-->\s*(\d{1,2}:?\d{2}:\d{2}[.,]\d{1,3}|\d{1,2}:\d{2}[.,]\d{1,3})/);
      if (!m) continue;
      const text = lines.slice(timeIdx + 1).join("\n").replace(/<[^>]+>|\{\\[^}]+\}/g, "").trim();
      if (text) {
        const start = toSec(m[1]);
        const end = toSec(m[2]);
        if (end >= start) cues.push({ start, end, text });
      }
    }
    for (let i = 1; i < cues.length; i++) {
      if (cues[i].start < cues[i - 1].start) {
        cues.sort((a, b) => a.start - b.start);
        break;
      }
    }
    return cues;
  }

  async function readSrtText(path) {
    const b = getBridge();
    if (b && typeof b.readFile === "function") {
      try {
        const direct = b.readFile(path);
        if (direct && direct.includes("-->")) return direct;
      } catch {}
    }
    if (b && typeof b.runShizukuAsync === "function" && getDeviceCaps().shizukuReady) {
      try {
        const out = await b.runShizukuAsync(`cat ${shQuote(path)}`);
        const txt = unpackOut(out);
        if (txt.includes("-->")) return txt;
      } catch {}
    }
    try {
      const r = await fetch(toFileUrl(path));
      if (r.ok) return await r.text();
    } catch {}
    return "";
  }

  function clearSubtitle() {
    activeCues = [];
    activeSubLabel = "";
    lastCueText = "";
    subLineEl.textContent = "";
    subLineEl.hidden = true;
    DOM.subBtn.classList.remove("active");
    if (inlineExo.active) {
      const b = getBridge();
      b?.inlinePlayerSelectTrack?.("subtitle", -1, -1);
    }
  }

  async function loadSubtitlePath(path, label, silent = false) {
    const raw = await readSrtText(path);
    const cues = parseSrt(raw);
    if (!cues.length) {
      if (!silent) showStageNote("Could not read subtitle");
      return false;
    }
    if (inlineExo.active) {
      const b = getBridge();
      b?.inlinePlayerSelectTrack?.("subtitle", -1, -1);
    }
    activeCues = cues;
    activeSubLabel = label;
    lastCueText = "";
    DOM.subBtn.classList.add("active");
    updateSubtitleOverlay(inlineExo.active ? (inlineExo.positionMs / 1000) : (player.currentTime || 0));
    if (!silent) showStageNote(`Sub: ${label}`);
    return true;
  }

  function updateSubtitleOverlay(cur) {
    if (!activeCues.length || currentItem?.type !== "video") {
      if (lastCueText) {
        lastCueText = "";
        subLineEl.textContent = "";
        subLineEl.hidden = true;
      }
      return;
    }
    const adj = (cur - subOffset) * subRate;
    let lo = 0, hi = activeCues.length - 1, found = "";
    while (lo <= hi) {
      const mid = (lo + hi) >> 1;
      const c = activeCues[mid];
      if (adj < c.start) hi = mid - 1;
      else if (adj > c.end) lo = mid + 1;
      else { found = c.text; break; }
    }
    if (found !== lastCueText) {
      lastCueText = found;
      subLineEl.textContent = found;
      subLineEl.hidden = !found;
    }
  }

  function saveSubSync() {
    if (!currentItem) return;
    if (subOffset === 0 && subRate === 1) delete subSyncMap[currentItem.id];
    else subSyncMap[currentItem.id] = { offset: subOffset, rate: subRate };
    saveJson(SUB_SYNC_KEY, subSyncMap);
  }

  function shQuote(s) {
    return "'" + String(s).replace(/'/g, "'\\''") + "'";
  }

  function unpackOut(raw) {
    if (!raw) return "";
    if (typeof raw === "object") return String(raw.stdout || raw.output || raw.result || raw.stderr || "");
    const p = parseBridgeJson(raw);
    if (p && typeof p === "object") return String(p.stdout || p.output || p.result || p.stderr || raw);
    return String(raw);
  }

  async function runTermuxCmd(cmd, legacyOutName = "termux_tmp.txt", timeoutMs = 15000) {
    const b = getBridge();
    if (!b) return "";
    if (typeof b.runTermuxAsync === "function") {
      try {
        const res = parseBridgeJson(await b.runTermuxAsync(`${TERMUX_ENV} ${cmd}`));
        return res ? String(res.stdout || res.output || "") : "";
      } catch { return ""; }
    }
    if (typeof b.runTermux !== "function") return "";
    const marker = "__TMX_DONE_" + Date.now() + "__";
    const outPath = `${getDataDir()}/${legacyOutName}`;
    if (typeof b.mkdirAsync === "function") await b.mkdirAsync(getDataDir()).catch(() => {});
    try { b.runTermux(`${TERMUX_ENV} mkdir -p ${shQuote(getDataDir())}; (${cmd}; echo "${marker}") > ${shQuote(outPath)} 2>&1`); } catch { return ""; }
    const steps = Math.ceil(timeoutMs / 300);
    for (let i = 0; i < steps; i++) {
      await new Promise((r) => setTimeout(r, 300));
      let txt = "";
      try { if (typeof b.readFile === "function") txt = b.readFile(outPath) || ""; } catch {}
      if (!txt && typeof b.runShizukuAsync === "function" && getDeviceCaps().shizukuReady) {
        try { txt = unpackOut(await b.runShizukuAsync(`cat ${shQuote(outPath)} 2>/dev/null`)); } catch {}
      }
      if (txt && txt.includes(marker)) return txt;
    }
    return "";
  }

  function openSheet(title, hint = "Tap outside or drag down") {
    syncFullscreenOverlays();
    DOM.sheetTitle.textContent = title;
    DOM.sheetHint.textContent = hint;
    DOM.sheetBox.style.transform = "";
    DOM.sheetBackdrop.classList.add("open");
  }

  function closeSheet() {
    DOM.sheetBackdrop.classList.remove("open");
    DOM.sheetBox.style.transform = "";
  }

  // Drag handle swipe-down to dismiss floating sheet
  (() => {
    const dz = DOM.sheetDragZone;
    const box = DOM.sheetBox;
    if (!dz || !box) return;
    let startY = 0, dy = 0, dragging = false;
    dz.addEventListener("touchstart", (e) => {
      if (e.touches.length !== 1) return;
      startY = e.touches[0].clientY;
      dy = 0;
      dragging = true;
      box.style.transition = "none";
    }, { passive: true });
    dz.addEventListener("touchmove", (e) => {
      if (!dragging || e.touches.length !== 1) return;
      dy = Math.max(0, e.touches[0].clientY - startY);
      box.style.transform = `translateY(${dy}px)`;
    }, { passive: true });
    const endDrag = () => {
      if (!dragging) return;
      dragging = false;
      box.style.transition = "transform 180ms var(--ease-snap)";
      if (dy > 64) closeSheet();
      else box.style.transform = "";
    };
    dz.addEventListener("touchend", endDrag);
    dz.addEventListener("touchcancel", endDrag);
  })();

  async function openAudioTrackSheet() {
    if (!currentItem || currentItem.type !== "video") return;
    const list = DOM.sheetList;
    const nativeTracks = player.audioTracks;
    if (nativeTracks && nativeTracks.length > 1) {
      let html = "";
      for (let i = 0; i < nativeTracks.length; i++) {
        const t = nativeTracks[i];
        const label = t.label || t.language || `Track ${i + 1}`;
        html += `<button class="sheet-item tap-rim ${t.enabled ? "active" : ""}" data-native-atrack="${i}"><span class="sheet-item-name">${esc(label)}</span><span class="ext-tag">${esc(t.language || "AUD")}</span></button>`;
      }
      list.innerHTML = html;
      openSheet("Audio Tracks");
      return;
    }

    if (currentItem.isPicked || !currentItem.id.startsWith("/")) {
      list.innerHTML = `<div class="calm-note">Multi-track switch requires scanning the file from storage.</div>`;
      openSheet("Audio Tracks");
      return;
    }

    if (inlineExo.active) {
      const b = getBridge();
      const tracks = b?.inlinePlayerGetTracksObj?.()?.audio || [];
      if (!tracks.length) {
        list.innerHTML = `<div class="calm-note">Single audio track detected.</div>`;
      } else {
        list.innerHTML = tracks.map((t, idx) => {
          const name = [t.label || `Audio Track ${idx + 1}`, (t.language || "").toUpperCase()].filter(Boolean).join(" · ");
          return `<button class="sheet-item tap-rim ${t.selected ? "active" : ""}" data-exo-agroup="${t.groupIndex}" data-exo-atrack="${t.trackIndex}"><span class="sheet-item-name">${esc(name)}</span><span class="ext-tag">#${idx + 1}</span></button>`;
        }).join("");
      }
      openSheet("Audio Tracks");
      return;
    }

    list.innerHTML = `<div class="calm-note">Checking embedded audio tracks...</div>`;
    openSheet("Audio Tracks");

    if (!probedTracks.length) {
      const out = await runTermuxCmd(
        `ffprobe -v quiet -print_format json -show_entries stream=index,codec_name,channels:stream_tags=language,title -select_streams a ${shQuote(currentItem.id)}`,
        "probe_res.txt",
        12000
      );
      try {
        const m = out.match(/\{[\s\S]*\}/);
        const parsed = m ? JSON.parse(m[0]) : null;
        probedTracks = Array.isArray(parsed?.streams) ? parsed.streams : [];
      } catch { probedTracks = []; }
    }

    if (!probedTracks.length) {
      list.innerHTML = `<div class="calm-note">Single audio track detected (or ffprobe unavailable).</div>`;
      return;
    }

    list.innerHTML = probedTracks.map((st, idx) => {
      const lang = (st.tags?.language || "").toUpperCase();
      const title = st.tags?.title || "";
      const codec = (st.codec_name || "").toUpperCase();
      const ch = st.channels ? `${st.channels}ch` : "";
      const name = [title || `Audio Track ${idx + 1}`, lang, codec, ch].filter(Boolean).join(" · ");
      return `<button class="sheet-item tap-rim ${activeAudioTrackIdx === idx ? "active" : ""}" data-remux-atrack="${idx}"><span class="sheet-item-name">${esc(name)}</span><span class="ext-tag">#${idx + 1}</span></button>`;
    }).join("");
  }

  function attachSeekRestore(token, resumeAt, wasPaused) {
    player.addEventListener("loadedmetadata", () => {
      if (token !== playSessionToken) return;
      if (resumeAt > 1 && Number.isFinite(player.duration)) {
        player.currentTime = Math.min(player.duration - 0.2, resumeAt);
      }
      if (!wasPaused) player.play().catch(() => {});
    }, { once: true });
  }

  async function switchRemuxAudioTrack(idx) {
    if (!currentItem || !currentItem.id.startsWith("/")) return;
    closeSheet();
    if (idx === activeAudioTrackIdx && player.src.includes("track_cache.")) {
      showStageNote(`Track ${idx + 1} active`);
      return;
    }
    const token = ++playSessionToken;
    if (idx === 0) {
      const resumeAt = player.currentTime || 0;
      const wasPaused = player.paused;
      activeAudioTrackIdx = 0;
      player.src = currentItem.url;
      attachSeekRestore(token, resumeAt, wasPaused);
      syncPlayerUI();
      showStageNote("Track 1 active");
      return;
    }

    setScanLoading(true);
    showStageNote(`Switching to Track ${idx + 1}...`, 8000);
    const ext = (currentItem.ext === "mp4" || currentItem.ext === "m4v" || currentItem.ext === "mov") ? "mp4" : "mkv";
    const cacheDir = getDataDir();
    const cacheFile = `${cacheDir}/track_cache.${ext}`;
    const marker = "__REMUX_OK__";
    const cmd = `mkdir -p ${shQuote(cacheDir)} && rm -f ${shQuote(cacheDir)}/track_cache.* && ffmpeg -y -v error -i ${shQuote(currentItem.id)} -map 0:v:0 -map 0:a:${idx} -c copy ${shQuote(cacheFile)} && echo "${marker}"`;
    const out = await runTermuxCmd(cmd, "remux_res.txt", 25000);
    setScanLoading(false);
    if (token !== playSessionToken) return;
    if (!out.includes(marker)) {
      showStageNote("Track switch failed");
      return;
    }
    const resumeAt = player.currentTime || 0;
    const wasPaused = player.paused;
    activeAudioTrackIdx = idx;
    player.src = toFileUrl(cacheFile) + "?t=" + Date.now();
    attachSeekRestore(token, resumeAt, wasPaused);
    syncPlayerUI();
    showStageNote(`Track ${idx + 1} active`);
  }

  function autoMatchSubtitle(it) {
    clearSubtitle();
    const sSync = it && subSyncMap[it.id];
    subOffset = sSync ? (Number(sSync.offset) || 0) : 0;
    subRate = sSync ? (Number(sSync.rate) || 1) : 1;
    if (prefs.subtitlesOff) return;
    if (!it || it.type !== "video" || !it.id.startsWith("/")) return;
    const base = it.id.replace(/\.[^.]+$/, "").toLowerCase();
    const match = srtByBase.get(base);
    if (match) loadSubtitlePath(match.path, match.name, false);
  }

  function openSubSheet() {
    if (!currentItem) return;
    const list = DOM.sheetList;
    const folderKey = getFolderKey(currentItem);
    const nearby = srtsByFolder.get(folderKey) || [];

    let html = "";
    if (activeCues.length) {
      const offSign = subOffset > 0 ? "+" : "";
      html += `
        <div class="sub-sync-card">
          <div class="sub-sync-row">
            <span class="sub-sync-lbl">Timing</span>
            <div class="sub-sync-btns">
              <button class="sub-step tap-rim" data-sub-delay="-2">-2s</button>
              <button class="sub-step tap-rim" data-sub-delay="-0.5">-0.5s</button>
              <button class="sub-step val tap-rim" id="subOffsetVal" data-sub-delay="reset">${offSign}${subOffset.toFixed(1)}s</button>
              <button class="sub-step tap-rim" data-sub-delay="0.5">+0.5s</button>
              <button class="sub-step tap-rim" data-sub-delay="2">+2s</button>
            </div>
          </div>
          <div class="sub-sync-row">
            <span class="sub-sync-lbl">Speed</span>
            <div class="sub-sync-btns">
              <button class="sub-step tap-rim" data-sub-rate="-0.02">-2%</button>
              <button class="sub-step tap-rim" data-sub-rate="-0.005">-0.5%</button>
              <button class="sub-step val tap-rim" id="subRateVal" data-sub-rate="reset">${subRate.toFixed(3)}x</button>
              <button class="sub-step tap-rim" data-sub-rate="0.005">+0.5%</button>
              <button class="sub-step tap-rim" data-sub-rate="0.02">+2%</button>
            </div>
          </div>
        </div>`;
    }

    html += `<button class="sheet-item tap-rim" data-sub-online="1"><span class="sheet-item-name">Find Online Subtitles (.srt)</span><span class="ext-tag">WEB</span></button>`;
    html += `<button class="sheet-item tap-rim ${!activeCues.length && !activeSubLabel ? "active" : ""}" data-sub-off="1"><span class="sheet-item-name">Off</span></button>`;
    if (inlineExo.active) {
      const exoSubs = getBridge()?.inlinePlayerGetTracksObj?.()?.subtitles || [];
      for (const t of exoSubs) {
        const name = [t.label || "Embedded Subtitle", (t.language || "").toUpperCase()].filter(Boolean).join(" · ");
        html += `<button class="sheet-item tap-rim ${t.selected ? "active" : ""}" data-exo-sgroup="${t.groupIndex}" data-exo-strack="${t.trackIndex}"><span class="sheet-item-name">${esc(name)}</span><span class="ext-tag">EMB</span></button>`;
      }
    }
    for (let i = 0; i < nearby.length; i++) {
      const s = nearby[i];
      const isAct = activeSubLabel === s.name;
      html += `<button class="sheet-item tap-rim ${isAct ? "active" : ""}" data-sub-path="${esc(s.path)}" data-sub-name="${esc(s.name)}"><span class="sheet-item-name">${esc(s.name)}</span><span class="ext-tag srt-tag">${s.name.toLowerCase().endsWith(".vtt") ? "VTT" : "SRT"}</span></button>`;
    }
    html += `<button class="sheet-item tap-rim" data-sub-pick="1"><span class="sheet-item-name">Pick .srt/.vtt file from device...</span><span class="ext-tag">+</span></button>`;
    list.innerHTML = html;
    openSheet("Subtitles");
  }

  function guessQueryFromFile(name) {
    let clean = String(name || "").replace(/\.[^.]+$/, "");
    let season = null, episode = null;
    const se = clean.match(/[sS](\d{1,2})[\s._-]*[eE](\d{1,3})|(\d{1,2})[xX](\d{1,3})/);
    if (se) {
      season = Number(se[1] || se[3]);
      episode = Number(se[2] || se[4]);
      clean = clean.slice(0, se.index);
    } else {
      const ep = clean.match(/(?:\bE|\bEP|Episode)[\s._-]*(\d{1,3})\b/i);
      if (ep) {
        season = 1;
        episode = Number(ep[1]);
        clean = clean.slice(0, ep.index);
      }
    }
    clean = clean.replace(/\[[^\]]*\]|\([^)]*\)/g, " ")
      .replace(/\b(1080p|720p|2160p|4k|x264|x265|hevc|10bit|web[-_. ]?dl|webrip|bluray|bdrip|aac|opus|hdr|sdr|dubbed)\b/gi, " ")
      .replace(/[._-]+/g, " ")
      .replace(/\s+/g, " ")
      .trim();
    return { title: clean, season, episode };
  }

  const SUB_LANG_MAP = [
    { iso2: "ar", iso3: "ara", label: "Arabic", aliases: ["ar", "ara", "arb", "arabic", "عربي", "عەرەبی"] },
    { iso2: "en", iso3: "eng", label: "English", aliases: ["en", "eng", "english", "ئینگلیزی"] },
    { iso2: "ku", iso3: "kur", label: "Kurdish", aliases: ["ku", "kur", "ckb", "kmr", "kurdish", "کوردی"] },
    { iso2: "es", iso3: "spa", label: "Spanish", aliases: ["es", "spa", "spanish", "espanol", "ئیسپانی"] },
    { iso2: "tr", iso3: "tur", label: "Turkish", aliases: ["tr", "tur", "turkish", "تورکی"] },
    { iso2: "fr", iso3: "fra", label: "French", aliases: ["fr", "fra", "fre", "french", "فەرەنسی"] },
    { iso2: "de", iso3: "deu", label: "German", aliases: ["de", "deu", "ger", "german", "ئەڵمانی"] },
    { iso2: "fa", iso3: "fas", label: "Persian", aliases: ["fa", "fas", "per", "persian", "farsi", "فارسی"] },
    { iso2: "it", iso3: "ita", label: "Italian", aliases: ["it", "ita", "italian"] },
    { iso2: "pt", iso3: "por", label: "Portuguese", aliases: ["pt", "por", "pob", "portuguese"] },
    { iso2: "ru", iso3: "rus", label: "Russian", aliases: ["ru", "rus", "russian"] },
    { iso2: "ja", iso3: "jpn", label: "Japanese", aliases: ["ja", "jpn", "japanese"] },
    { iso2: "ko", iso3: "kor", label: "Korean", aliases: ["ko", "kor", "korean"] },
    { iso2: "zh", iso3: "zho", label: "Chinese", aliases: ["zh", "zho", "chi", "chinese"] },
    { iso2: "hi", iso3: "hin", label: "Hindi", aliases: ["hi", "hin", "hindi"] },
    { iso2: "id", iso3: "ind", label: "Indonesian", aliases: ["id", "ind", "indonesian"] },
    { iso2: "nl", iso3: "nld", label: "Dutch", aliases: ["nl", "nld", "dut", "dutch"] },
    { iso2: "pl", iso3: "pol", label: "Polish", aliases: ["pl", "pol", "polish"] },
    { iso2: "sv", iso3: "swe", label: "Swedish", aliases: ["sv", "swe", "swedish"] },
    { iso2: "el", iso3: "ell", label: "Greek", aliases: ["el", "ell", "gre", "greek"] },
    { iso2: "uk", iso3: "ukr", label: "Ukrainian", aliases: ["uk", "ukr", "ukrainian"] },
    { iso2: "cs", iso3: "ces", label: "Czech", aliases: ["cs", "ces", "cze", "czech"] },
    { iso2: "ro", iso3: "ron", label: "Romanian", aliases: ["ro", "ron", "rum", "romanian"] },
    { iso2: "hu", iso3: "hun", label: "Hungarian", aliases: ["hu", "hun", "hungarian"] },
    { iso2: "th", iso3: "tha", label: "Thai", aliases: ["th", "tha", "thai"] },
    { iso2: "vi", iso3: "vie", label: "Vietnamese", aliases: ["vi", "vie", "vietnamese"] },
    { iso2: "he", iso3: "heb", label: "Hebrew", aliases: ["he", "heb", "hebrew"] },
    { iso2: "ur", iso3: "urd", label: "Urdu", aliases: ["ur", "urd", "urdu"] }
  ];
  const SUB_QUICK_LANGS = ["en", "ar", "ku", "es", "tr", "fr", "de", "fa", "all"];

  function resolveSubLang(raw) {
    const q = String(raw || "").trim().toLowerCase();
    if (!q || q === "all" || q === "*") return { iso2: "all", iso3: "all", label: "All", isAll: true };
    const hit = SUB_LANG_MAP.find((l) => l.aliases.includes(q) || l.label.toLowerCase() === q);
    if (hit) return { ...hit, isAll: false };
    // Prefix fallback (e.g. "span" -> Spanish, "arab" -> Arabic)
    const pre = q.length >= 3 ? SUB_LANG_MAP.find((l) => l.label.toLowerCase().startsWith(q)) : null;
    if (pre) return { ...pre, isAll: false };
    // Raw 2-3 letter ISO code fallback
    const code = q.replace(/[^a-z]/g, "");
    if (code.length === 2 || code.length === 3) {
      return { iso2: code.slice(0, 2), iso3: code, label: code.toUpperCase(), isAll: false };
    }
    return { iso2: "all", iso3: "all", label: raw.trim(), isAll: true, unmatched: q };
  }

  function openOnlineSubSheet() {
    if (!currentItem) return;
    const g = guessQueryFromFile(currentItem.name);
    const pre = g.season ? `${g.title} S${String(g.season).padStart(2,"0")}E${String(g.episode).padStart(2,"0")}` : g.title;
    const savedLang = resolveSubLang(prefs.subLang || "en");
    const chips = SUB_QUICK_LANGS.map((code) => {
      const info = resolveSubLang(code);
      const act = (code === "all" && savedLang.isAll) || (!savedLang.isAll && savedLang.iso2 === info.iso2);
      return `<button class="preset-chip tap-rim ${act ? "active" : ""}" data-sub-lang-chip="${esc(code)}">${esc(info.label)}</button>`;
    }).join("");
    DOM.sheetList.innerHTML = `
      <div class="mkdir-row">
        <input type="text" id="onlineSubQuery" value="${esc(pre)}" placeholder="Movie or Show S01E01...">
        <button class="back-btn tap-rim" id="onlineSubGoBtn" style="height:38px;">Search</button>
      </div>
      <div class="mkdir-row" style="margin-top:6px;">
        <input type="text" id="onlineSubLang" value="${savedLang.isAll ? "" : esc(savedLang.label)}" placeholder="Language (e.g. English, Spanish, ar, ku)...">
      </div>
      <div class="preset-grid" style="grid-template-columns:repeat(auto-fill,minmax(68px,1fr));gap:6px;margin:6px 0 8px;">${chips}</div>
      <div id="onlineSubResults" class="sheet-list" style="padding-bottom:0;"></div>`;
    openSheet("Online Subtitles");
    if (pre) runOnlineSubSearch(pre, savedLang.isAll ? "all" : savedLang.iso2);
  }

  async function fetchJson(url) {
    const b = getBridge();
    if (b && typeof b.fetchAsync === "function") {
      try {
        const res = parseBridgeJson(await b.fetchAsync(url, { timeoutMs: 12000 }));
        if (res && res.ok && res.text) return JSON.parse(res.text);
      } catch {}
    }
    const r = await fetch(url);
    if (!r.ok) throw new Error("http " + r.status);
    return await r.json();
  }

  async function runOnlineSubSearch(rawQuery, rawLang) {
    const box = el("onlineSubResults");
    if (!box) return;
    const token = ++onlineSubSearchToken;
    const parsed = guessQueryFromFile(rawQuery);
    const langInput = rawLang !== undefined ? rawLang : (el("onlineSubLang")?.value || "all");
    const lang = resolveSubLang(langInput);
    prefs.subLang = lang.isAll ? "all" : lang.iso2;
    saveJson(PREFS_KEY, prefs);
    document.querySelectorAll("[data-sub-lang-chip]").forEach((btn) => {
      const c = btn.dataset.subLangChip;
      btn.classList.toggle("active", (c === "all" && lang.isAll) || (!lang.isAll && c === lang.iso2));
    });
    if (!parsed.title) { box.innerHTML = `<div class="calm-note">Type a movie or series name above.</div>`; return; }
    box.innerHTML = `<div class="calm-note">Searching OpenSubtitles (${esc(lang.label)})...</div>`;
    onlineSubResults = [];

    try {
      const qEnc = encodeURIComponent(parsed.title);
      const isSeries = parsed.season !== null;
      let meta = null;
      if (isSeries) {
        const d = await fetchJson(`https://v3-cinemeta.strem.io/catalog/series/top/search=${qEnc}.json`).catch(() => null);
        meta = d?.metas?.[0];
      } else {
        const d1 = await fetchJson(`https://v3-cinemeta.strem.io/catalog/movie/top/search=${qEnc}.json`).catch(() => null);
        meta = d1?.metas?.[0];
        if (!meta) {
          const d2 = await fetchJson(`https://v3-cinemeta.strem.io/catalog/series/top/search=${qEnc}.json`).catch(() => null);
          meta = d2?.metas?.[0];
        }
      }
      if (token !== onlineSubSearchToken) return;

      if (!meta?.imdb_id) {
        box.innerHTML = `<div class="calm-note">Title not matched on IMDb. Try shortening the query.</div>`;
        return;
      }

      const type = meta.type === "series" ? "series" : "movie";
      const subId = type === "series" ? `${meta.imdb_id}:${parsed.season || 1}:${parsed.episode || 1}` : meta.imdb_id;

      let subs = [];
      try {
        const os = await fetchJson(`https://opensubtitles-v3.strem.io/subtitles/${type}/${subId}.json`);
        const allOs = os?.subtitles || [];
        if (lang.isAll && !lang.unmatched) {
          subs = allOs;
        } else if (lang.unmatched) {
          subs = allOs.filter((s) => String(s.lang || "").toLowerCase().includes(lang.unmatched));
        } else {
          subs = allOs.filter((s) => {
            const sl = String(s.lang || "").toLowerCase();
            return sl === lang.iso3 || sl === lang.iso2 || sl.startsWith(lang.iso2) || sl.startsWith(lang.iso3);
          });
        }
      } catch {}

      if (!subs.length && !lang.isAll) {
        try {
          const cfg = encodeURIComponent(JSON.stringify({ languages: [lang.iso2] }));
          const ss = await fetchJson(`https://subsense.nepiraw.com/a1b2c3d4-${cfg}/subtitles/${type}/${subId}.json`);
          subs = (ss?.subtitles || []).filter((s) => {
            const u = String(s.url || "").toLowerCase();
            return !u.endsWith(".ass") && !u.endsWith(".ssa");
          });
        } catch {}
      }
      if (token !== onlineSubSearchToken) return;

      if (!subs.length) {
        box.innerHTML = `<div class="calm-note">No ${esc(lang.isAll ? "" : lang.label + " ")}.srt subtitles found for ${esc(meta.name)}.</div>`;
        return;
      }

      onlineSubResults = subs.slice(0, 20).map((s) => {
        const sl = String(s.lang || lang.iso2 || "").toUpperCase();
        return {
          url: s.url,
          lang: sl,
          name: s.subtitleFileName || s.fileName || s.movieReleaseName || `${meta.name}.${sl.toLowerCase() || "sub"}.srt`,
          fps: s.fpsMilli ? `${(s.fpsMilli / 1000).toFixed(3).replace(/\.?0+$/, "")}fps` : ""
        };
      });

      const langDesc = lang.isAll ? "subtitles" : `${lang.label} .srt`;
      box.innerHTML = `<div class="calm-note">${esc(meta.name)} (${esc(meta.releaseInfo || "")}) · ${onlineSubResults.length} ${esc(langDesc)}</div>` +
        onlineSubResults.map((s, idx) => `
          <button class="sheet-item tap-rim" data-dl-sub="${idx}">
            <span class="sheet-item-name">${esc(s.name)}</span>
            <span class="ext-tag">${esc(lang.isAll && s.lang ? s.lang : (s.fps || "SRT"))}</span>
          </button>`).join("");
    } catch {
      if (token === onlineSubSearchToken) {
        box.innerHTML = `<div class="calm-note">Online search failed. Check connection and retry.</div>`;
      }
    }
  }

  function bytesToBase64(str) {
    const bytes = new TextEncoder().encode(str);
    let bin = "";
    for (let i = 0; i < bytes.length; i += 8192) {
      bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192));
    }
    return btoa(bin);
  }

  async function applyOnlineSub(idx, triggerBtn) {
    const sub = onlineSubResults[idx];
    if (!sub) return;
    if (triggerBtn) triggerBtn.querySelector(".ext-tag").textContent = "...";
    let raw = "";
    const b = getBridge();
    if (b && typeof b.fetchAsync === "function") {
      try {
        const res = parseBridgeJson(await b.fetchAsync(sub.url, { timeoutMs: 12000 }));
        if (res && res.ok && res.text) raw = res.text;
      } catch {}
    }
    if (!raw || !raw.includes("-->")) {
      try {
        const r = await fetch(sub.url);
        if (r.ok) raw = await r.text();
      } catch {}
    }
    if ((!raw || !raw.includes("-->")) && b) {
      const out = await runTermuxCmd(`curl -sL ${shQuote(sub.url)}`, "dl_sub.txt", 12000);
      if (out && out.includes("-->")) raw = out.replace(/__TMX_DONE_\d+__[\s\S]*$/, "");
    }
    const cues = parseSrt(raw);
    if (!cues.length) {
      if (triggerBtn) triggerBtn.querySelector(".ext-tag").textContent = "Failed";
      return;
    }

    activeCues = cues;
    activeSubLabel = sub.name;
    lastCueText = "";
    prefs.subtitlesOff = false;
    saveJson(PREFS_KEY, prefs);
    DOM.subBtn.classList.add("active");
    updateSubtitleOverlay(inlineExo.active ? (inlineExo.positionMs / 1000) : (player.currentTime || 0));
    syncPlayerUI();
    closeSheet();

    if (currentItem && currentItem.id.startsWith("/") && b) {
      const srtPath = currentItem.id.replace(/\.[^.]+$/, "") + ".srt";
      let savedNative = false;
      if (typeof b.writeFile === "function") {
        try {
          b.writeFile(srtPath, raw);
          const check = typeof b.readFile === "function" ? b.readFile(srtPath) : "";
          if (check && check.includes("-->")) savedNative = true;
        } catch {}
      }
      if (!savedNative && prefs.allowShellFallback) {
        try {
          const b64 = bytesToBase64(raw);
          const res = await runFsCmd(`printf '%s' ${shQuote(b64)} | base64 -d > ${shQuote(srtPath)} && [ -s ${shQuote(srtPath)} ] && echo "__SAVED__"`);
          savedNative = res.includes("__SAVED__");
        } catch {}
      }
      if (savedNative) {
        const fk = getFolderKey(currentItem);
        const sName = srtPath.split("/").pop();
        const base = srtPath.slice(0, -4).toLowerCase();
        if (!srtFiles.some((x) => x.path === srtPath)) {
          srtFiles.push({ path: srtPath, name: sName, folderKey: fk, base });
          buildIndexes();
          saveLibraryToDB(items, srtFiles, lastMediaVersions);
        }
        showStageNote(`Saved ${sName}`);
        return;
      }
    }
    showStageNote(`Sub: ${sub.name}`);
  }

  function openSettingsSheet() {
    const hiddenTotal = hidden.folders.length + hidden.files.length;
    DOM.sheetList.innerHTML = `
      <button class="sheet-item tap-rim" data-act-scan="1">
        <span class="sheet-item-name">Scan Device Media</span>
        <span class="ext-tag" id="scanTag">${items.length} files</span>
      </button>
      <button class="sheet-item tap-rim" data-act-pick="1">
        <span class="sheet-item-name">Pick Local Video or Sound...</span>
        <span class="ext-tag">+</span>
      </button>
      <button class="sheet-item tap-rim" data-act-hidden="1">
        <span class="sheet-item-name">Hidden Folders & Files</span>
        <span class="ext-tag">${hiddenTotal}</span>
      </button>`;
    openSheet("Settings & Library");
  }

  function openHiddenSheet() {
    const list = DOM.sheetList;
    if (!hidden.folders.length && !hidden.files.length) {
      closeSheet();
      return;
    }
    let html = "";
    for (const fk of hidden.folders) {
      const name = fk.split("/").pop() || fk;
      html += `<div class="sheet-item"><span class="sheet-item-name">${esc(name)} <span style="color:var(--dim);font-weight:500;">(${esc(getFolderSub(fk))})</span></span><button class="back-btn tap-rim" data-unhide-folder="${esc(fk)}">Unhide</button></div>`;
    }
    for (const id of hidden.files) {
      const name = id.split("/").pop() || id;
      html += `<div class="sheet-item"><span class="sheet-item-name">${esc(name)}</span><button class="back-btn tap-rim" data-unhide-file="${esc(id)}">Unhide</button></div>`;
    }
    html += `<button class="sheet-item tap-rim" data-unhide-all="1"><span class="sheet-item-name" style="color:var(--accent);">Unhide Everything</span></button>`;
    list.innerHTML = html;
    openSheet("Hidden Folders & Files");
  }

  async function runFsCmd(cmd) {
    const b = getBridge();
    if (b && typeof b.runShizukuAsync === "function" && getDeviceCaps().shizukuReady) {
      try {
        const res = await b.runShizukuAsync(cmd);
        return unpackOut(res);
      } catch {}
    }
    if (b && (typeof b.runTermuxAsync === "function" || typeof b.runTermux === "function")) {
      return await runTermuxCmd(cmd, "fs_res.txt", 5000);
    }
    return "";
  }

  function mediaScanPath(p, usedShell) {
    if (!usedShell || !prefs.allowShellFallback) return;
    runFsCmd(`am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d ${shQuote(toFileUrl(p))} >/dev/null 2>&1`).catch(() => {});
  }

  function openFileActionSheet(it) {
    if (!it || it.isPicked) return;
    activeFileActionItem = it;
    deleteConfirmId = "";
    DOM.sheetList.innerHTML = `
      <button class="sheet-item tap-rim" data-fa-rename="1">
        <span class="sheet-item-name">Rename file</span>
        <span class="ext-tag">REN</span>
      </button>
      <button class="sheet-item tap-rim" data-fa-move="1">
        <span class="sheet-item-name">Move to another folder</span>
        <span class="ext-tag">MV</span>
      </button>
      <button class="sheet-item tap-rim" data-fa-hide="1">
        <span class="sheet-item-name">Hide from MX Lite</span>
        <span class="ext-tag">HIDE</span>
      </button>
      <button class="sheet-item danger tap-rim" id="delFileBtn" data-fa-del="1">
        <span class="sheet-item-name">Delete from phone storage</span>
        <span class="ext-tag">DEL</span>
      </button>`;
    openSheet(it.name);
  }

  function openFolderActionSheet(folderKey, folderName) {
    if (!folderKey || folderKey === "Picked") return;
    deleteConfirmId = "";
    activeFolderAction = { key: folderKey, name: folderName || folderKey.split("/").pop() };
    DOM.sheetList.innerHTML = `
      <button class="sheet-item tap-rim" data-fld-rename="1">
        <span class="sheet-item-name">Rename folder</span>
        <span class="ext-tag">REN</span>
      </button>
      <button class="sheet-item tap-rim" data-fld-hide="1">
        <span class="sheet-item-name">Hide folder from MX Lite</span>
        <span class="ext-tag">HIDE</span>
      </button>
      <button class="sheet-item danger tap-rim" id="delFolderBtn" data-fld-del="1">
        <span class="sheet-item-name">Delete folder from phone storage</span>
        <span class="ext-tag">DEL</span>
      </button>`;
    openSheet(activeFolderAction.name);
  }

  function openRenameSheet(kind, target) {
    renameContext = { kind, target };
    DOM.sheetList.innerHTML = `
      <div class="mkdir-row">
        <input type="text" id="renameInput" value="${esc(target.name)}" placeholder="New name...">
        <button class="back-btn tap-rim" id="renameConfirmBtn" style="height:38px;background:var(--accent-bg);border-color:var(--accent-border);color:#FFF4DF;">Save</button>
      </div>
      <div class="calm-note" id="renameNote">Matching .srt/.vtt subtitle files are renamed automatically.</div>`;
    openSheet(kind === "folder" ? "Rename Folder" : "Rename File");
    setTimeout(() => {
      const inp = el("renameInput");
      if (inp) {
        inp.focus();
        const dot = kind === "file" ? inp.value.lastIndexOf(".") : -1;
        inp.setSelectionRange(0, dot > 0 ? dot : inp.value.length);
      }
    }, 60);
  }

  async function executeRenameFile(it, rawNewName) {
    const newName = String(rawNewName || "").trim().replace(/[/\\]+/g, "_");
    if (!newName || newName === it.name) { closeSheet(); return; }
    const btn = el("renameConfirmBtn");
    const dir = getFolderKey(it);
    const newPath = `${dir}/${newName}`;
    const baseOld = it.id.replace(/\.[^.]+$/, "").toLowerCase();
    const matchSrt = srtByBase.get(baseOld);
    const subExt = matchSrt ? (matchSrt.path.match(SUB_RE)?.[0] || ".srt") : ".srt";
    const newSrtName = newName.replace(/\.[^.]+$/, "") + subExt;
    let ok = false;
    let usedShell = false;
    const b = getBridge();

    if (b && typeof b.renameFileAsync === "function") {
      try {
        const r = parseBridgeJson(await b.renameFileAsync(it.id, newName));
        ok = !!(r && r.ok);
        if (ok && matchSrt) {
          await b.renameFileAsync(matchSrt.path, newSrtName).catch(() => {});
        }
      } catch { ok = false; }
    } else if (prefs.allowShellFallback) {
      usedShell = true;
      const srtPart = matchSrt ? `; [ -e ${shQuote(matchSrt.path)} ] && mv ${shQuote(matchSrt.path)} ${shQuote(dir + "/" + newSrtName)}` : "";
      const out = await runFsCmd(`[ ! -e ${shQuote(newPath)} ] && mv ${shQuote(it.id)} ${shQuote(newPath)} && echo "__RN_OK__"${srtPart}`);
      ok = out.includes("__RN_OK__");
    }

    if (!ok) {
      if (el("renameNote")) el("renameNote").textContent = "Rename failed — a file with that name may already exist.";
      return;
    }

    const oldId = it.id;
    it.id = newPath;
    it.name = newName;
    it.ext = getExt(newName);
    it.url = toFileUrl(newPath);
    prepareItem(it);

    if (positions[oldId]) { positions[newPath] = positions[oldId]; delete positions[oldId]; saveJson(POS_KEY, positions); }
    if (subSyncMap[oldId]) { subSyncMap[newPath] = subSyncMap[oldId]; delete subSyncMap[oldId]; saveJson(SUB_SYNC_KEY, subSyncMap); }
    updateScopedLastId(oldId, it);
    if (matchSrt) {
      matchSrt.path = `${dir}/${newSrtName}`;
      matchSrt.name = newSrtName;
      matchSrt.base = matchSrt.path.replace(SUB_RE, "").toLowerCase();
    }
    if (currentItem?.id === oldId) {
      currentItem = it;
      DOM.stageTitle.textContent = it.name;
      DOM.audioTitle.textContent = it.name;
      DOM.nowTitle.textContent = it.name;
    }
    buildIndexes();
    saveLibraryToDB(items, srtFiles, lastMediaVersions);
    mediaScanPath(oldId, usedShell);
    mediaScanPath(newPath, usedShell);
    render();
    if (btn) btn.textContent = "Saved ✓";
    setTimeout(closeSheet, 320);
  }

  async function executeRenameFolder(oldDir, oldName, rawNewName) {
    const newName = String(rawNewName || "").trim().replace(/[/\\]+/g, "_");
    if (!newName || newName === oldName) { closeSheet(); return; }
    const btn = el("renameConfirmBtn");
    const slash = oldDir.lastIndexOf("/");
    const parent = slash > 0 ? oldDir.slice(0, slash) : "";
    const newDir = `${parent}/${newName}`;
    let ok = false;
    const b = getBridge();

    if (b && typeof b.renameFileAsync === "function") {
      try {
        const r = parseBridgeJson(await b.renameFileAsync(oldDir, newName));
        ok = !!(r && r.ok);
      } catch { ok = false; }
    } else if (prefs.allowShellFallback) {
      const out = await runFsCmd(`[ ! -e ${shQuote(newDir)} ] && mv ${shQuote(oldDir)} ${shQuote(newDir)} && echo "__RN_OK__"`);
      ok = out.includes("__RN_OK__");
    }

    if (!ok) {
      if (el("renameNote")) el("renameNote").textContent = "Folder rename failed.";
      return;
    }

    const prefix = oldDir + "/";
    for (let i = 0; i < items.length; i++) {
      const it = items[i];
      if (it.id.startsWith(prefix)) {
        const oldId = it.id;
        const newId = newDir + oldId.slice(oldDir.length);
        it.id = newId;
        it.folderKey = newDir + getFolderKey(it).slice(oldDir.length);
        if (it.folderKey === newDir) it.folder = newName;
        it.url = toFileUrl(newId);
        prepareItem(it);
        if (positions[oldId]) { positions[newId] = positions[oldId]; delete positions[oldId]; }
        if (subSyncMap[oldId]) { subSyncMap[newId] = subSyncMap[oldId]; delete subSyncMap[oldId]; }
        updateScopedLastId(oldId, it);
        if (currentItem?.id === oldId) currentItem = it;
      }
    }
    for (let i = 0; i < srtFiles.length; i++) {
      const s = srtFiles[i];
      if (s.path.startsWith(prefix)) {
        s.path = newDir + s.path.slice(oldDir.length);
        s.folderKey = newDir + s.folderKey.slice(oldDir.length);
        s.base = s.path.replace(SUB_RE, "").toLowerCase();
      }
    }
    folderOrder = folderOrder.map((k) => (k === oldDir ? newDir : (k.startsWith(prefix) ? newDir + k.slice(oldDir.length) : k)));
    hidden.folders = hidden.folders.map((k) => (k === oldDir ? newDir : (k.startsWith(prefix) ? newDir + k.slice(oldDir.length) : k)));
    if (activeFolderKey === oldDir) activeFolderKey = newDir;
    else if (activeFolderKey && activeFolderKey.startsWith(prefix)) activeFolderKey = newDir + activeFolderKey.slice(oldDir.length);

    buildIndexes();
    saveLibraryToDB(items, srtFiles, lastMediaVersions);
    saveJson(POS_KEY, positions);
    saveJson(SUB_SYNC_KEY, subSyncMap);
    saveJson(FOLDER_ORDER_KEY, folderOrder);
    saveJson(HIDDEN_KEY, hidden);
    render();
    if (btn) btn.textContent = "Saved ✓";
    setTimeout(closeSheet, 320);
  }

  function openMoveDestSheet() {
    const list = getPendingMoveList();
    if (!list.length) return;
    const singleOrigin = list.length === 1 ? getFolderKey(list[0]) : "";
    const dirs = new Map();
    for (let i = 0; i < items.length; i++) {
      const it = items[i];
      const k = getFolderKey(it);
      if (k && k.startsWith("/") && k !== singleOrigin) {
        dirs.set(k, it.folder || k.split("/").pop());
      }
    }
    for (const base of ["/sdcard/Movies", "/sdcard/Download", "/sdcard/Music", "/sdcard/Download/media"]) {
      if (base !== singleOrigin && !dirs.has(base)) dirs.set(base, base.split("/").pop());
    }
    let html = `
      <div class="mkdir-row">
        <input type="text" id="newFolderInput" placeholder="New folder name in /sdcard/Download/...">
        <button class="back-btn tap-rim" id="mkdirGoBtn" style="height:38px;">Move</button>
      </div>`;
    for (const [dir, name] of Array.from(dirs.entries()).sort((a, b) => COLLATOR.compare(a[1], b[1]))) {
      html += `<button class="sheet-item tap-rim" data-dest-dir="${esc(dir)}"><span class="sheet-item-name">${esc(name)} <span style="color:var(--dim);font-weight:500;">(${esc(getFolderSub(dir))})</span></span><span class="ext-tag">Paste</span></button>`;
    }
    DOM.sheetList.innerHTML = html;
    openSheet(list.length === 1 ? "Move to Folder" : `Move ${list.length} Files to...`);
  }

  async function executeMove(targetOrList, destDir) {
    const list = Array.isArray(targetOrList) ? targetOrList : (targetOrList ? [targetOrList] : []);
    if (!list.length || !destDir || destDir === "Picked") return;
    closeSheet();
    const cleanDir = destDir.replace(/\/+$/, "");
    const newFolder = cleanDir.split("/").pop() || "Storage";
    const b = getBridge();
    if (b && typeof b.mkdirAsync === "function") {
      await b.mkdirAsync(cleanDir).catch(() => {});
    }

    let movedCount = 0;
    for (const it of list) {
      if (!it || it.isPicked) continue;
      const newPath = `${cleanDir}/${it.name}`;
      if (newPath === it.id) continue;

      const baseOld = it.id.replace(/\.[^.]+$/, "").toLowerCase();
      const matchSrt = srtByBase.get(baseOld);
      let movedOk = false;
      let usedShell = false;

      if (b && typeof b.moveFileAsync === "function") {
        try {
          const mvRes = parseBridgeJson(await b.moveFileAsync(it.id, newPath));
          movedOk = !!(mvRes && mvRes.ok);
          if (movedOk && matchSrt) {
            await b.moveFileAsync(matchSrt.path, `${cleanDir}/${matchSrt.name}`).catch(() => {});
          }
        } catch { movedOk = false; }
      } else if (prefs.allowShellFallback) {
        usedShell = true;
        const srtPart = matchSrt ? `; [ -e ${shQuote(matchSrt.path)} ] && mv ${shQuote(matchSrt.path)} ${shQuote(cleanDir + "/" + matchSrt.name)}` : "";
        const cmd = `mkdir -p ${shQuote(cleanDir)} && [ ! -e ${shQuote(newPath)} ] && mv ${shQuote(it.id)} ${shQuote(newPath)} && echo "__MV_OK__"${srtPart}`;
        const out = await runFsCmd(cmd);
        movedOk = out.includes("__MV_OK__");
      }

      if (!movedOk) continue;

      const oldId = it.id;
      it.id = newPath;
      it.folder = newFolder;
      it.folderKey = cleanDir;
      it.url = toFileUrl(newPath);
      prepareItem(it);

      if (positions[oldId]) { positions[newPath] = positions[oldId]; delete positions[oldId]; }
      if (subSyncMap[oldId]) { subSyncMap[newPath] = subSyncMap[oldId]; delete subSyncMap[oldId]; }
      updateScopedLastId(oldId, it);
      if (matchSrt) {
        matchSrt.path = `${cleanDir}/${matchSrt.name}`;
        matchSrt.folderKey = cleanDir;
        matchSrt.base = matchSrt.path.replace(SUB_RE, "").toLowerCase();
      }
      if (currentItem?.id === oldId) currentItem = it;
      mediaScanPath(oldId, usedShell);
      mediaScanPath(newPath, usedShell);
      movedCount++;
    }

    if (!movedCount) {
      showStageNote("Move failed");
      return;
    }

    buildIndexes();
    saveLibraryToDB(items, srtFiles, lastMediaVersions);
    saveJson(POS_KEY, positions);
    saveJson(SUB_SYNC_KEY, subSyncMap);
    pendingMove = null;
    exitSelectMode();
    activeFolderKey = cleanDir;
    render();
  }

  async function deleteStorageItem(it) {
    const oldId = it.id;
    let deletedOk = false;
    let usedShell = false;
    const b = getBridge();

    if (b && typeof b.deleteFileAsync === "function") {
      try {
        const delRes = parseBridgeJson(await b.deleteFileAsync(oldId, false));
        deletedOk = !!(delRes && delRes.ok);
      } catch { deletedOk = false; }
    } else if (prefs.allowShellFallback) {
      usedShell = true;
      const out = await runFsCmd(`rm -f ${shQuote(oldId)} && [ ! -e ${shQuote(oldId)} ] && echo "__RM_OK__"`);
      deletedOk = out.includes("__RM_OK__");
    }
    if (!deletedOk) return false;

    delete positions[oldId];
    delete subSyncMap[oldId];
    deleteSmartThumb(it);
    updateScopedLastId(oldId, null);
    if (currentItem?.id === oldId) {
      if (inlineExo.active) {
        try { getBridge()?.inlinePlayerStopEx?.(); } catch (_) {}
        inlineExo.active = false;
        inlineExo.isFullscreen = false;
        inlineExo.isPlaying = false;
        document.documentElement.classList.remove("inline-exo-active");
        document.body.classList.remove("inline-exo-active");
      }
      player.pause();
      player.removeAttribute("src");
      player.load();
      currentItem = null;
      stageWrap.classList.remove("open");
      DOM.bottomBar.style.display = "none";
    }
    mediaScanPath(oldId, usedShell);
    return true;
  }

  async function executeDelete(it) {
    if (!it || it.isPicked) return;
    closeSheet();
    const ok = await deleteStorageItem(it);
    if (!ok) {
      showStageNote("Delete failed");
      return;
    }
    items = items.filter((x) => x.id !== it.id);
    buildIndexes();
    saveLibraryToDB(items, srtFiles, lastMediaVersions);
    saveJson(POS_KEY, positions);
    saveJson(SUB_SYNC_KEY, subSyncMap);
    render();
  }

  async function executeDeleteFolder(folderKey) {
    if (!folderKey || folderKey === "Picked") return;
    closeSheet();
    let deletedOk = false;
    let usedShell = false;
    const b = getBridge();

    if (b && typeof b.deleteFileAsync === "function") {
      try {
        const delRes = parseBridgeJson(await b.deleteFileAsync(folderKey, true));
        deletedOk = !!(delRes && delRes.ok);
      } catch { deletedOk = false; }
    } else if (prefs.allowShellFallback) {
      usedShell = true;
      const out = await runFsCmd(`rm -rf ${shQuote(folderKey)} && [ ! -e ${shQuote(folderKey)} ] && echo "__RM_OK__"`);
      deletedOk = out.includes("__RM_OK__");
    }
    if (!deletedOk) {
      showStageNote("Delete folder failed");
      return;
    }

    const prefix = folderKey + "/";
    const affected = items.filter((x) => x.folderKey === folderKey || (x.folderKey && x.folderKey.startsWith(prefix)) || x.id.startsWith(prefix));
    for (const it of affected) {
      delete positions[it.id];
      delete subSyncMap[it.id];
      deleteSmartThumb(it);
      updateScopedLastId(it.id, null);
      if (currentItem?.id === it.id) {
        if (inlineExo.active) {
          try { getBridge()?.inlinePlayerStopEx?.(); } catch (_) {}
          inlineExo.active = false;
          inlineExo.isFullscreen = false;
          inlineExo.isPlaying = false;
          document.documentElement.classList.remove("inline-exo-active");
          document.body.classList.remove("inline-exo-active");
        }
        player.pause();
        player.removeAttribute("src");
        player.load();
        currentItem = null;
        stageWrap.classList.remove("open");
        DOM.bottomBar.style.display = "none";
      }
    }
    items = items.filter((x) => !(x.folderKey === folderKey || (x.folderKey && x.folderKey.startsWith(prefix)) || x.id.startsWith(prefix)));
    if (activeFolderKey === folderKey || (activeFolderKey && activeFolderKey.startsWith(prefix))) {
      activeFolderKey = null;
    }
    mediaScanPath(folderKey, usedShell);
    buildIndexes();
    saveLibraryToDB(items, srtFiles, lastMediaVersions);
    saveJson(POS_KEY, positions);
    saveJson(SUB_SYNC_KEY, subSyncMap);
    render();
  }

  function syncAbBtn() {
    const label = (abA !== null && abB !== null) ? "A-B ✓" : (abA !== null ? `A ${fmtTime(abA)}` : "A-B");
    const active = abA !== null;
    [DOM.abLoopBtn, DOM.vAbLoopBtn].forEach((b) => {
      if (!b) return;
      b.textContent = label;
      b.classList.toggle("active", active);
    });
  }

  function playItem(it, idx, autoResuming = false) {
    if (!it) return;
    // Persist the outgoing item's exact position before switching currentItem
    if (currentItem && currentItem.id !== it.id) {
      persistNow();
    }
    const prevId = currentItem?.id || "";
    const token = ++playSessionToken;
    currentItem = it;
    currentIndex = idx;
    abA = null;
    abB = null;
    syncAbBtn();

    const b = getBridge();
    const rawSource = (it.id && it.id.startsWith("/")) ? it.id : (it.url || "");
    const isAudio = it.type === "audio";
    const canUseExo = (it.type === "video" || isAudio) && rawSource && !rawSource.startsWith("blob:")
      && b && (typeof b.inlinePlayerStartEx === "function" || typeof b.inlinePlayerStart === "function");

    if (canUseExo) {
      try { player.pause(); } catch (_) {}
      // NOTE: Do NOT call inlinePlayerStopEx() before inlinePlayerStartEx()!
      // InlineExoPlayerController.start() replaces the player seamlessly without emitting
      // an async "stopped" event that would trigger __miniAppInlineUi.teardown(true) and
      // turn the new video screen solid black.
      if (isAudio && inlineExo.isFullscreen) {
        try { b?.inlinePlayerSetFullscreen?.(false, "auto"); } catch (_) {}
        inlineExo.isFullscreen = false;
      }

      errorBanner.classList.remove("show");
      DOM.errorMsg.textContent = "";
      DOM.openExtBtn.style.display = "none";

      stageWrap.classList.add("open");
      DOM.bottomBar.style.display = "none";
      videoBox.classList.toggle("audio-mode", isAudio);
      if (isAudio) videoBox.classList.remove("cinema-full");
      videoBox.classList.remove("locked", "controls-hidden");
      videoBox.classList.toggle("cover", !!prefs.cover);
      document.documentElement.classList.add("inline-exo-active");
      document.body.classList.add("inline-exo-active");
      try { stageWrap.scrollIntoView({ behavior: "instant", block: "nearest" }); } catch (_) {}
      // Force layout so #videoBox has valid non-zero bounds before native sync
      try { videoBox.getBoundingClientRect(); } catch (_) {}

      DOM.stageTitle.textContent = it.name;
      DOM.nowTitle.textContent = it.name;
      if (isAudio) {
        DOM.audioTitle.textContent = it.name;
        DOM.audioSub.innerHTML = `<span dir="auto" style="unicode-bidi:isolate;">${esc(it.folder)}</span>${it.sizeStr ? `<span aria-hidden="true">·</span><span dir="ltr" style="unicode-bidi:isolate;">${esc(it.sizeStr)}</span>` : ""}`;
        if (DOM.audioBadge) {
          const oldImg = DOM.audioBadge.querySelector("img.row-thumb");
          if (oldImg) oldImg.remove();
          const art = resolveThumbUrl(it);
          if (art) {
            const img = document.createElement("img");
            img.className = "row-thumb";
            img.decoding = "async";
            img.alt = "";
            img.src = art;
            DOM.audioBadge.appendChild(img);
          }
        }
      }

      clearSubtitle();
      if (!isAudio) autoMatchSubtitle(it);

      activeAudioTrackIdx = 0;
      probedTracks = [];

      const saved = positions[it.id];
      const resumeMs = (saved && saved.cur > 2 && (!saved.dur || saved.cur < saved.dur - 5))
        ? Math.floor(saved.cur * 1000)
        : 0;
      const estDurSec = it.dur > 0 ? it.dur : (saved && saved.dur > 0 ? saved.dur : 0);

      lastShownCurSec = -1;
      lastShownDurSec = -1;
      lastScrubVal = -1;
      lastSaveSec = -1;
      syncTimeDisplay(resumeMs / 1000, estDurSec, true);

      const keepFullscreen = !isAudio && !!inlineExo.isFullscreen;
      const keepOrient = keepFullscreen
        ? (window.innerWidth > window.innerHeight ? "landscape" : "portrait")
        : "";
      videoBox.classList.toggle("cinema-full", keepFullscreen);

      inlineExo = {
        active: true,
        isPlaying: true,
        isFullscreen: keepFullscreen,
        positionMs: resumeMs,
        durationMs: estDurSec * 1000,
        itemId: it.id,
        sessionToken: token,
        resumeMs,
        seekFreezeUntil: resumeMs > 0 ? (Date.now() + 2500) : 0,
        hasReachedTarget: resumeMs <= 0,
        subsDisabledApplied: false
      };
      const exoOpts = {
        title: it.name,
        ...(!isAudio ? { slotElement: "#videoBox", uiElement: "#videoBox" } : {}),
        ...(keepFullscreen ? { fullscreen: true, orientation: keepOrient } : {}),
        ...(resumeMs > 0 ? { startPositionMs: resumeMs } : {}),
        autoPlay: true,
        speed: SPEEDS[prefs.speedIdx] || 1,
        loop: !!prefs.loop,
        resizeMode: (typeof getFitModeObj === "function" ? getFitModeObj().exo : (prefs.cover ? "zoom" : "fit"))
      };
      if (typeof b.inlinePlayerStartEx === "function") b.inlinePlayerStartEx(rawSource, exoOpts);
      else b.inlinePlayerStart(rawSource, JSON.stringify(exoOpts));
      if (!isAudio) {
        [120, 320, 650].forEach((delay) => {
          setTimeout(() => {
            if (inlineExo.active && inlineExo.sessionToken === token && !inlineExo.isFullscreen && currentItem?.type === "video") {
              document.documentElement.classList.add("inline-exo-active");
              document.body.classList.add("inline-exo-active");
              try { b.inlinePlayerSyncElement?.("#videoBox"); } catch (_) {}
            }
          }, delay);
        });
      }
      if (resumeMs > 0 && !autoResuming) showStageNote(`Resumed at ${fmtTime(resumeMs / 1000)}`);

      saveLastState(true);
      syncPlayerUI();
      syncMediaSession();
      updatePlayingRowInPlace(prevId, it.id);
      renderResumeCard();
      scheduleAutoHide();
      return;
    }

    if (inlineExo.active) {
      inlineExo.active = false;
      inlineExo.isFullscreen = false;
      b?.inlinePlayerStopEx?.();
      document.documentElement.classList.remove("inline-exo-active");
      document.body.classList.remove("inline-exo-active");
    }

    errorBanner.classList.remove("show");
    DOM.errorMsg.textContent = "";
    DOM.openExtBtn.style.display = "none";

    stageWrap.classList.add("open");
    DOM.bottomBar.style.display = "none";
    videoBox.classList.toggle("audio-mode", it.type === "audio");
    videoBox.classList.toggle("cover", !!prefs.cover);
    videoBox.classList.remove("locked", "controls-hidden");
    player.style.filter = "";

    DOM.stageTitle.textContent = it.name;
    DOM.audioTitle.textContent = it.name;
    DOM.audioSub.innerHTML = `<span dir="auto" style="unicode-bidi:isolate;">${esc(it.folder)}</span>${it.sizeStr ? `<span aria-hidden="true">·</span><span dir="ltr" style="unicode-bidi:isolate;">${esc(it.sizeStr)}</span>` : ""}`;
    if (DOM.audioBadge) {
      const oldImg = DOM.audioBadge.querySelector("img.row-thumb");
      if (oldImg) oldImg.remove();
      if (it.type === "audio") {
        const art = resolveThumbUrl(it);
        if (art) {
          const img = document.createElement("img");
          img.className = "row-thumb";
          img.decoding = "async";
          img.alt = "";
          img.src = art;
          DOM.audioBadge.appendChild(img);
        }
      }
    }
    DOM.nowTitle.textContent = it.name;

    lastShownCurSec = -1;
    lastShownDurSec = -1;
    lastScrubVal = -1;
    lastSaveSec = -1;
    DOM.curTime.textContent = "0:00";
    DOM.audioClock.textContent = "0:00";
    DOM.durTime.textContent = it.dur > 0 ? fmtTime(it.dur) : "0:00";
    DOM.vCurTime.textContent = "0:00";
    DOM.vRemTime.textContent = it.dur > 0 ? fmtTime(it.dur) : "0:00";
    scrub.value = 0;
    vScrub.value = 0;

    activeAudioTrackIdx = 0;
    probedTracks = [];
    autoMatchSubtitle(it);

    player.src = it.url;
    player.playbackRate = SPEEDS[prefs.speedIdx] || 1;
    player.loop = !!prefs.loop;

    const saved = positions[it.id];
    player.addEventListener("loadedmetadata", () => {
      if (token !== playSessionToken) return;
      abA = null; abB = null; syncAbBtn();
      if (saved && saved.cur > 2 && saved.dur > 0 && saved.cur < saved.dur - 5) {
        player.currentTime = saved.cur;
        if (!autoResuming) showStageNote(`Resumed at ${fmtTime(saved.cur)}`);
      }
      const dur = Number.isFinite(player.duration) ? player.duration : 0;
      const cur = player.currentTime || 0;
      lastShownDurSec = Math.floor(dur);
      DOM.durTime.textContent = fmtTime(dur);
      DOM.vRemTime.textContent = dur > 0 ? fmtTime(dur) : "0:00";
      syncMediaSession();
    }, { once: true });

    if (dsp && dsp.ctx && dsp.ctx.state === "suspended") {
      dsp.ctx.resume().catch(() => {});
    }
    player.play().catch(() => {});
    saveLastState(true);
    syncPlayerUI();
    syncMediaSession();
    updatePlayingRowInPlace(prevId, it.id);
    renderResumeCard();
    scheduleAutoHide();
  }

  let inlineExo = {
    active: false, isPlaying: false, isFullscreen: false,
    positionMs: 0, durationMs: 0, itemId: "", sessionToken: 0,
    resumeMs: 0, seekFreezeUntil: 0, hasReachedTarget: true,
    subsDisabledApplied: false
  };

  window.addEventListener("miniapp_inline_fullscreen", (e) => {
    inlineExo.isFullscreen = !!e.detail?.fullscreen;
    if (inlineExo.active) {
      videoBox.classList.toggle("cinema-full", inlineExo.isFullscreen);
      syncFullscreenOverlays();
      if (inlineExo.isFullscreen) syncDeviceGestureLevels();
      else getBridge()?.setScreenBrightness?.(-1);
      syncPlayerUI();
    }
  });

  window.addEventListener("miniapp_inline_player", (e) => {
    const s = e.detail;
    if (!s || !inlineExo.active || !currentItem) return;
    if (inlineExo.itemId && currentItem.id !== inlineExo.itemId) return;
    const now = Date.now();
    const rawPosMs = s.positionMs !== undefined ? (Number(s.positionMs) || 0) : null;

    if (s.durationMs !== undefined && Number(s.durationMs) > 0) {
      inlineExo.durationMs = Number(s.durationMs);
    }
    if (typeof s.isPlaying === "boolean") inlineExo.isPlaying = s.isPlaying;

    // Guard against stale 0 / pre-seek positions emitted while ExoPlayer prepares/seeks
    let posFrozen = false;
    if (rawPosMs !== null) {
      if (inlineExo.resumeMs > 0 && !inlineExo.hasReachedTarget) {
        if (Math.abs(rawPosMs - inlineExo.resumeMs) <= 4000 || rawPosMs >= inlineExo.resumeMs - 2000) {
          inlineExo.hasReachedTarget = true;
          inlineExo.seekFreezeUntil = 0;
        } else if (now < inlineExo.seekFreezeUntil) {
          posFrozen = true;
        } else {
          inlineExo.hasReachedTarget = true;
        }
      } else if (now < inlineExo.seekFreezeUntil && rawPosMs < 1500 && inlineExo.positionMs > 4000) {
        posFrozen = true;
      }
      if (!posFrozen) inlineExo.positionMs = rawPosMs;
    }

    if (s.type === "playing" || s.type === "paused" || s.type === "ready" || s.type === "tracks") {
      if (s.type === "ready" && inlineExo.seekFreezeUntil > now + 600) {
        inlineExo.seekFreezeUntil = now + 600;
      }
      if (prefs.subtitlesOff && !activeCues.length && !activeSubLabel && !inlineExo.subsDisabledApplied) {
        inlineExo.subsDisabledApplied = true;
        getBridge()?.inlinePlayerSelectTrack?.("subtitle", -1, -1);
      }
      if (s.type === "tracks") return;
      if (s.type === "ready" || s.type === "playing") {
        applyAudioDSP();
        if (!inlineExo.isFullscreen && currentItem?.type === "video") {
          document.documentElement.classList.add("inline-exo-active");
          document.body.classList.add("inline-exo-active");
          try { getBridge()?.inlinePlayerSyncElement?.("#videoBox"); } catch (_) {}
        }
      }
      if (s.type === "paused") {
        persistNow();
      }
      if (s.type === "playing" || s.type === "ready") {
        saveLastState(inlineExo.isPlaying);
      }
      setBgKeepAlive(inlineExo.isPlaying);
      syncPlayerUI();
      syncMediaSession();
      scheduleAutoHide();
    } else if (s.type === "timeupdate") {
      const cur = inlineExo.positionMs / 1000;
      const dur = inlineExo.durationMs / 1000;
      if (abA !== null && abB !== null && cur >= abB && now - (inlineExo.abSeekAt || 0) > 850) {
        const nextMs = Math.floor(abA * 1000);
        inlineExo.positionMs = nextMs;
        inlineExo.abSeekAt = now;
        inlineExo.seekFreezeUntil = now + 700;
        inlineExo.hasReachedTarget = true;
        getBridge()?.inlinePlayerSeek?.(nextMs);
        syncTimeDisplay(abA, dur, true);
        return;
      }
      syncTimeDisplay(cur, dur);
      updateSubtitleOverlay(cur);
      syncMediaPositionState(false);
      const sec = Math.floor(cur);
      const saveGap = document.hidden ? 30 : 12;
      if (!posFrozen && cur > 1 && dur > 5 && Math.abs(sec - lastSaveSec) >= saveGap) {
        lastSaveSec = sec;
        savePosition(cur, dur);
      }
    } else if (s.type === "stopped") {
      persistNow();
    } else if (s.type === "ended") {
      delete positions[currentItem.id];
      saveJson(POS_KEY, positions);
      if (prefs.loop) {
        const b = getBridge();
        inlineExo.positionMs = 0;
        inlineExo.seekFreezeUntil = Date.now() + 700;
        inlineExo.hasReachedTarget = true;
        inlineExo.isPlaying = true;
        lastSaveSec = -1;
        b?.inlinePlayerSeek?.(0);
        b?.inlinePlayerPlay?.();
        syncTimeDisplay(0, inlineExo.durationMs / 1000, true);
        setBgKeepAlive(true);
        saveLastState(true);
        syncPlayerUI();
        syncMediaSession();
      } else if (currentQueue.length > 1) {
        stepQueue(1);
      } else {
        setBgKeepAlive(false);
        saveLastState(false);
        syncPlayerUI();
        syncMediaSession();
      }
    } else if (s.type === "error") {
      DOM.errorMsg.textContent = s.error || "ExoPlayer playback error";
      errorBanner.classList.add("show");
    }
  });

  function syncPlayerUI() {
    const paused = inlineExo.active ? !inlineExo.isPlaying : player.paused;
    DOM.vPlayBtn.innerHTML = paused ? PLAY_SVG : PAUSE_SVG;
    DOM.playBtn.innerHTML = paused ? PLAY_SVG : PAUSE_SVG;
    DOM.miniPlayBtn.innerHTML = paused ? MINI_PLAY_SVG : MINI_PAUSE_SVG;
    DOM.nowState.textContent = paused ? "Paused" : (currentItem?.type === "audio" ? "Playing sound" : "Playing video");
    if (DOM.nowDot) DOM.nowDot.classList.toggle("breathing", !paused && !!currentItem);

    const spdTxt = `${SPEEDS[prefs.speedIdx]}x`;
    if (stageWrap.classList.contains("open")) DOM.bottomBar.style.display = "none";
    DOM.speedBtn.textContent = spdTxt;
    if (DOM.vSpeedBtn) {
      DOM.vSpeedBtn.textContent = spdTxt;
      DOM.vSpeedBtn.classList.toggle("active", SPEEDS[prefs.speedIdx] !== 1);
    }
    DOM.loopBtn.classList.toggle("active", !!prefs.loop);
    if (DOM.vLoopBtn) DOM.vLoopBtn.classList.toggle("active", !!prefs.loop);

    const dspMode = getDspMode();
    const dspPreset = DSP_PRESETS[dspMode];
    DOM.voiceBtn.textContent = dspPreset ? dspPreset.label : "Tone";
    DOM.voiceBtn.classList.toggle("active", dspMode !== "off");
    if (DOM.vVoiceBtn) {
      const tag = dspPreset ? dspPreset.tag : "";
      DOM.vVoiceBtn.innerHTML = `<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round"><path d="M4 14v-4"/><path d="M8 18V6"/><path d="M12 20V4"/><path d="M16 16V8"/><path d="M20 13v-2"/></svg>${tag ? `<span>${tag}</span>` : ""}`;
      DOM.vVoiceBtn.classList.toggle("active", dspMode !== "off");
    }

    const fitObj = typeof getFitModeObj === "function" ? getFitModeObj() : { id: prefs.cover ? "zoom" : "fit", label: prefs.cover ? "Full Screen · Zoom" : "Original · Fit" };
    DOM.fitBtn.classList.toggle("active", fitObj.id !== "fit");
    DOM.fitBtn.title = fitObj.label;
    DOM.fitBtn.setAttribute("aria-label", fitObj.label);
    DOM.fsBtn.classList.toggle("active", videoBox.classList.contains("cinema-full") && !document.fullscreenElement && !inlineExo.isFullscreen);
    DOM.landBtn.classList.toggle("active", inlineExo.active ? !!inlineExo.isFullscreen : !!document.fullscreenElement);

    const isVid = currentItem?.type === "video";
    DOM.deckSubBtn.style.display = isVid ? "inline-flex" : "none";
    DOM.deckSubBtn.classList.toggle("active", activeCues.length > 0);
    DOM.deckAudioBtn.style.display = isVid ? "inline-flex" : "none";
    DOM.deckAudioBtn.classList.toggle("active", activeAudioTrackIdx > 0);
    DOM.audioTrackBtn.classList.toggle("active", activeAudioTrackIdx > 0);
    DOM.pipBtn.style.display = "none";
    const clkCur = inlineExo.active ? ((inlineExo.positionMs || 0) / 1000) : (player.currentTime || 0);
    const clkDur = inlineExo.active ? ((inlineExo.durationMs || 0) / 1000) : (player.duration || 0);
    updateVideoClock(clkCur, clkDur, false);
  }

  function togglePlay() {
    if (!currentItem) return;
    if (currentItem.type === "video" && !inlineExo.active && !player.src) {
      playItem(currentItem, currentIndex);
      return;
    }
    if (inlineExo.active) {
      const b = getBridge();
      if (inlineExo.isPlaying) b?.inlinePlayerPause?.();
      else b?.inlinePlayerPlay?.();
      syncPlayerUI();
      scheduleAutoHide();
      return;
    }
    if (player.paused) player.play().catch(() => {});
    else player.pause();
    syncPlayerUI();
    syncMediaSession();
    scheduleAutoHide();
  }

  function stepQueue(delta) {
    if (!currentQueue.length) return;
    const nextIdx = (currentIndex + delta + currentQueue.length) % currentQueue.length;
    playItem(currentQueue[nextIdx], nextIdx);
  }

  function seekBy(sec, side) {
    if (inlineExo.active) {
      const dur = inlineExo.durationMs / 1000;
      const cur = inlineExo.positionMs / 1000;
      const next = Math.max(0, dur > 0 ? Math.min(dur, cur + sec) : cur + sec);
      const nextMs = Math.floor(next * 1000);
      inlineExo.positionMs = nextMs;
      inlineExo.seekFreezeUntil = Date.now() + 900;
      inlineExo.hasReachedTarget = true;
      getBridge()?.inlinePlayerSeek?.(nextMs);
      syncTimeDisplay(next, dur, true);
      if (dur > 5) { lastSaveSec = Math.floor(next); savePosition(next, dur); }
    } else {
      if (!Number.isFinite(player.duration)) return;
      player.currentTime = Math.max(0, Math.min(player.duration, player.currentTime + sec));
    }
    const t = side === "left" ? DOM.toastLeft : DOM.toastRight;
    t.textContent = sec < 0 ? `${sec}s` : `+${sec}s`;
    t.classList.add("show");
    clearTimeout(t._t);
    t._t = setTimeout(() => t.classList.remove("show"), 650);
    scheduleAutoHide();
  }

  function scheduleAutoHide() {
    clearTimeout(hideTimer);
    const isPaused = inlineExo.active ? !inlineExo.isPlaying : player.paused;
    if (currentItem?.type !== "video" || isPaused || videoBox.classList.contains("locked")) return;
    hideTimer = setTimeout(() => videoBox.classList.add("controls-hidden"), 3000);
  }

  // Landscape Fullscreen Vertical Swipe Gestures (Left = Brightness, Right = System Volume)
  const gestureState = {
    active: false, mode: null, startX: 0, startY: 0, startVal: 0.5,
    bri: 0.5, volMax: 15, volIdx: 8, sysVolReady: false, sysFailed: false, origBriMode: null,
    lastSentVol: -1, lastSentBri: -1, volInFlight: false, volPending: null,
    briInFlight: false, briPending: null, suppressClick: false
  };
  let unlockHideTimer = null;
  let postGestureSyncTimer = null;

  function isLandscapeGestureReady() {
    if (currentItem?.type !== "video") return false;
    if (videoBox.classList.contains("locked")) return false;
    const isFull = !!document.fullscreenElement || videoBox.classList.contains("cinema-full");
    return isFull && window.innerWidth > window.innerHeight;
  }

  async function syncDeviceGestureLevels() {
    const b = getBridge();
    if (!b || gestureState.active) return;
    if (typeof b.getScreenBrightness === "function") {
      try { gestureState.bri = Math.max(0.02, Math.min(1, Number(b.getScreenBrightness()) || 0.5)); } catch {}
    }
    if (typeof b.getSystemVolume === "function") {
      try { gestureState.exoVol = Math.max(0, Math.min(1, Number(b.getSystemVolume()))); } catch {}
      return;
    }
    if (typeof b.runShizukuAsync !== "function" || !getDeviceCaps().shizukuReady) return;
    try {
      const raw = await b.runShizukuAsync("echo 'BRI:'$(settings get system screen_brightness); echo 'BMODE:'$(settings get system screen_brightness_mode); echo 'VOL:'$(cmd media_session volume --stream 3 --get 2>&1 || media volume --stream 3 --get 2>&1)");
      if (gestureState.active) return;
      const parsed = unpackOut(raw);
      const briM = parsed.match(/BRI:(\d+)/);
      const modeM = parsed.match(/BMODE:(\d+)/);
      const volM = parsed.match(/volume\s+is\s+(\d+)\s+in\s+range\s+\[(\d+)\.\.(\d+)\]/i);
      if (briM) gestureState.bri = Math.max(0.02, Math.min(1, Number(briM[1]) / 255));
      if (modeM && gestureState.origBriMode === null) gestureState.origBriMode = Number(modeM[1]);
      if (volM) {
        gestureState.volIdx = Number(volM[1]);
        gestureState.volMax = Math.max(1, Number(volM[3]));
        gestureState.lastSentVol = gestureState.volIdx;
        gestureState.sysVolReady = true;
        if (player.volume !== 1) player.volume = 1;
      }
      gestureState.sysFailed = false;
    } catch {
      gestureState.sysFailed = true;
    }
  }

  async function flushSysVol() {
    const b = getBridge();
    if (!b || gestureState.volInFlight || gestureState.volPending === null) return;
    gestureState.volInFlight = true;
    try {
      while (gestureState.volPending !== null) {
        const idx = gestureState.volPending;
        gestureState.volPending = null;
        if (idx === gestureState.lastSentVol) continue;
        const prev = gestureState.lastSentVol >= 0 ? gestureState.lastSentVol : idx;
        const diff = idx - prev;
        gestureState.lastSentVol = idx;
        if (diff === 0) continue;
        const key = diff > 0 ? 24 : 25;
        const steps = Math.min(20, Math.abs(diff));
        const keys = Array(steps).fill(key).join(" ");
        await b.runShizukuAsync(`input keyevent ${keys}`).catch(() => { gestureState.sysFailed = true; });
      }
    } finally { gestureState.volInFlight = false; }
  }

  async function flushSysBri() {
    const b = getBridge();
    if (!b || gestureState.briInFlight || gestureState.briPending === null) return;
    gestureState.briInFlight = true;
    try {
      while (gestureState.briPending !== null) {
        const val = gestureState.briPending;
        gestureState.briPending = null;
        if (val === gestureState.lastSentBri) continue;
        gestureState.lastSentBri = val;
        const prefix = gestureState.origBriMode === 1 ? "settings put system screen_brightness_mode 0; " : "";
        await b.runShizukuAsync(`${prefix}settings put system screen_brightness ${val}`).catch(() => { gestureState.sysFailed = true; });
      }
    } finally { gestureState.briInFlight = false; }
  }

  function showGestureHud(mode, pct) {
    const hud = DOM.gestureHud;
    const clamped = Math.max(0, Math.min(100, Math.round(pct)));
    DOM.gestureHudLbl.textContent = mode === "bri" ? "Brightness" : "Volume";
    DOM.gestureHudVal.textContent = `${clamped}%`;
    DOM.gestureHudFill.style.width = `${clamped}%`;
    hud.classList.add("show");
    clearTimeout(hud._t);
    hud._t = setTimeout(() => hud.classList.remove("show"), 550);
  }

  function applyGestureStep(mode, frac) {
    const b = getBridge();
    const canSys = getDeviceCaps().shizukuReady && !gestureState.sysFailed;
    if (mode === "bri") {
      gestureState.bri = Math.max(0.02, Math.min(1, frac));
      showGestureHud("bri", gestureState.bri * 100);
      if (b && typeof b.setScreenBrightness === "function") {
        b.setScreenBrightness(gestureState.bri);
      } else if (canSys) {
        const sysVal = Math.max(3, Math.min(255, Math.round(gestureState.bri * 255)));
        gestureState.briPending = sysVal;
        flushSysBri();
      } else {
        player.style.filter = `brightness(${(0.25 + gestureState.bri * 0.75).toFixed(2)})`;
      }
    } else if (mode === "vol") {
      const clamped = Math.max(0, Math.min(1, frac));
      if (b && typeof b.setSystemVolume === "function") {
        b.setSystemVolume(clamped);
        gestureState.exoVol = clamped;
        showGestureHud("vol", clamped * 100);
      } else if (canSys && gestureState.sysVolReady) {
        const targetIdx = Math.max(0, Math.min(gestureState.volMax, Math.round(clamped * gestureState.volMax)));
        gestureState.volIdx = targetIdx;
        if (player.volume !== 1) player.volume = 1;
        showGestureHud("vol", (targetIdx / gestureState.volMax) * 100);
        gestureState.volPending = targetIdx;
        flushSysVol();
      } else {
        if (inlineExo.active) b?.inlinePlayerSetVolume?.(clamped);
        else player.volume = clamped;
        gestureState.exoVol = clamped;
        showGestureHud("vol", clamped * 100);
      }
    }
  }

  videoBox.addEventListener("touchstart", (e) => {
    if (!isLandscapeGestureReady() || e.touches.length !== 1) return;
    if (e.target.closest("button, #vScrubRow, #sheetBackdrop")) return;
    clearTimeout(postGestureSyncTimer);
    const t = e.touches[0];
    gestureState.active = true;
    gestureState.mode = null;
    gestureState.startX = t.clientX;
    gestureState.startY = t.clientY;
    gestureState.suppressClick = false;
  }, { passive: true });

  videoBox.addEventListener("touchmove", (e) => {
    if (!gestureState.active || e.touches.length !== 1) return;
    const t = e.touches[0];
    const dx = t.clientX - gestureState.startX;
    const dy = t.clientY - gestureState.startY;
    if (!gestureState.mode) {
      if (Math.abs(dy) < 8 || Math.abs(dy) < Math.abs(dx) * 1.15) return;
      const rect = videoBox.getBoundingClientRect();
      const relX = gestureState.startX - rect.left;
      const relY = gestureState.startY - rect.top;
      const ratioX = rect.width > 0 ? (relX / rect.width) : 0.5;
      // 3-zone split: left 33% = brightness, middle 34% = dead zone (safe for notification shade), right 33% = volume
      if (relY < 28 || (ratioX > 0.33 && ratioX < 0.67)) {
        gestureState.active = false;
        return;
      }
      gestureState.mode = ratioX <= 0.33 ? "bri" : "vol";
      gestureState.startVal = gestureState.mode === "bri"
        ? gestureState.bri
        : (typeof getBridge()?.getSystemVolume === "function"
          ? (gestureState.exoVol ?? Number(getBridge().getSystemVolume()))
          : (gestureState.sysVolReady ? (gestureState.volIdx / gestureState.volMax) : (inlineExo.active ? (gestureState.exoVol ?? 1) : player.volume)));
      gestureState.suppressClick = true;
    }
    e.preventDefault();
    const span = Math.max(120, videoBox.clientHeight * 0.58);
    const delta = -dy / span;
    applyGestureStep(gestureState.mode, gestureState.startVal + delta);
  }, { passive: false });

  function endGestureTouch() {
    if (!gestureState.active) return;
    gestureState.active = false;
    gestureState.mode = null;
    clearTimeout(postGestureSyncTimer);
    postGestureSyncTimer = setTimeout(() => { syncDeviceGestureLevels(); }, 450);
  }
  videoBox.addEventListener("touchend", endGestureTouch, { passive: true });
  videoBox.addEventListener("touchcancel", endGestureTouch, { passive: true });

  videoBox.addEventListener("click", (e) => {
    if (e.target.closest("#sheetBackdrop")) return;
    if (gestureState.suppressClick) { gestureState.suppressClick = false; return; }
    if (currentItem?.type !== "video") return;
    if (videoBox.classList.contains("locked")) {
      if (e.target.closest("#unlockBtn")) return;
      videoBox.classList.add("show-unlock");
      clearTimeout(unlockHideTimer);
      unlockHideTimer = setTimeout(() => videoBox.classList.remove("show-unlock"), 2200);
      return;
    }
    if (e.target.closest("button, #vScrubRow")) return;

    const rect = videoBox.getBoundingClientRect();
    const x = e.clientX - rect.left;
    const side = x < rect.width * 0.35 ? "left" : (x > rect.width * 0.65 ? "right" : "mid");
    const now = Date.now();

    if (side !== "mid" && now - lastTap.time < 260 && lastTap.side === side) {
      clearTimeout(singleTapTimer);
      lastTap.time = 0;
      seekBy(side === "left" ? -10 : 10, side);
      return;
    }
    lastTap = { time: now, side };

    if (side === "mid") {
      clearTimeout(singleTapTimer);
      videoBox.classList.toggle("controls-hidden");
      if (!videoBox.classList.contains("controls-hidden")) scheduleAutoHide();
    } else {
      clearTimeout(singleTapTimer);
      singleTapTimer = setTimeout(() => {
        videoBox.classList.toggle("controls-hidden");
        if (!videoBox.classList.contains("controls-hidden")) scheduleAutoHide();
      }, 220);
    }
  });

  function setBgKeepAlive(active) {
    const b = getBridge();
    if (b && typeof b.setKeepAlive === "function") {
      try { b.setKeepAlive(!!active); } catch {}
    }
  }

  function savePosition(cur, dur) {
    if (!currentItem || !Number.isFinite(dur) || dur <= 0) return;
    positions[currentItem.id] = {
      cur: Math.round((cur || 0) * 10) / 10,
      dur: Math.round(dur * 10) / 10,
      ts: Date.now()
    };
    saveJson(POS_KEY, positions);
  }

  function persistNow() {
    if (!currentItem) return;
    if (inlineExo.active) {
      const cur = (inlineExo.positionMs || 0) / 1000;
      const dur = (inlineExo.durationMs || 0) / 1000;
      if (Number.isFinite(dur) && dur > 0 && cur > 0) {
        savePosition(cur, dur);
      }
      saveLastState(!!inlineExo.isPlaying);
      return;
    }
    if (!Number.isFinite(player.duration) || player.duration <= 0) return;
    savePosition(player.currentTime || 0, player.duration);
    saveLastState(!player.paused);
  }

  let lastClockKey = "";
  function updateVideoClock(cur, dur, force) {
    const pill = DOM.vClockPill;
    if (!pill) return;
    if (!currentItem || currentItem.type !== "video") {
      if (!pill.hidden) pill.hidden = true;
      return;
    }
    if (!force && videoBox.classList.contains("controls-hidden")) return;
    const now = new Date();
    const speed = Math.max(0.25, Math.min(4, SPEEDS[prefs.speedIdx] || 1));
    const remSec = Number.isFinite(dur) && dur > 0 ? Math.max(0, (dur - Math.max(0, cur)) / speed) : -1;
    const fmtClock = (d) => d.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
    const nowTxt = fmtClock(now);
    const endTxt = remSec >= 0 ? fmtClock(new Date(now.getTime() + remSec * 1000)) : "";
    const key = `${nowTxt}|${endTxt}`;
    if (key === lastClockKey && !pill.hidden) return;
    lastClockKey = key;
    pill.innerHTML = endTxt
      ? `<strong>${esc(nowTxt)}</strong><span class="v-clock-sep">→</span><span>${esc(endTxt)}</span>`
      : `<strong>${esc(nowTxt)}</strong>`;
    pill.hidden = false;
  }

  function syncTimeDisplay(cur, dur, forceOverlay) {
    const curSec = Math.floor(cur);
    const durSec = Math.floor(dur);
    if (curSec !== lastShownCurSec) {
      lastShownCurSec = curSec;
      const txt = fmtTime(cur);
      DOM.curTime.textContent = txt;
      if (DOM.audioClock) DOM.audioClock.textContent = txt;
      if (forceOverlay || (!videoBox.classList.contains("controls-hidden") && !videoBox.classList.contains("audio-mode"))) {
        DOM.vCurTime.textContent = txt;
        DOM.vRemTime.textContent = dur > 0 ? fmtTime(dur) : "0:00";
        updateVideoClock(cur, dur, !!forceOverlay);
      }
    }
    if (durSec !== lastShownDurSec) {
      lastShownDurSec = durSec;
      DOM.durTime.textContent = fmtTime(dur);
      if (forceOverlay || (!videoBox.classList.contains("controls-hidden") && !videoBox.classList.contains("audio-mode"))) {
        DOM.vRemTime.textContent = dur > 0 ? fmtTime(dur) : "0:00";
        updateVideoClock(cur, dur, !!forceOverlay);
      }
    }
    if (dur > 0 && !scrub._dragging && !vScrub._dragging) {
      const v = Math.round((cur / dur) * 1000);
      if (v !== lastScrubVal) {
        lastScrubVal = v;
        const pctCss = (v / 10).toFixed(1) + "%";
        scrub.value = v;
        scrub.style.setProperty("--scrub-pct", pctCss);
        if (forceOverlay || !videoBox.classList.contains("controls-hidden")) {
          vScrub.value = v;
          vScrub.style.setProperty("--scrub-pct", pctCss);
        }
      }
    }
  }

  player.addEventListener("play", () => {
    setBgKeepAlive(true);
    applyAudioDSP();
    saveLastState(true);
    syncPlayerUI();
    syncMediaSession();
  });

  player.addEventListener("pause", () => {
    setBgKeepAlive(false);
    persistNow();
    syncPlayerUI();
    syncMediaSession();
  });

  player.addEventListener("seeked", syncMediaSession);

  player.addEventListener("ended", () => {
    if (currentItem) {
      delete positions[currentItem.id];
      saveJson(POS_KEY, positions);
    }
    if (!player.loop && currentQueue.length > 1) stepQueue(1);
    else { setBgKeepAlive(false); saveLastState(false); syncPlayerUI(); syncMediaSession(); }
  });

  player.addEventListener("timeupdate", () => {
    const cur = player.currentTime || 0;
    if (abA !== null && abB !== null && cur >= abB) {
      player.currentTime = abA;
      return;
    }
    const dur = player.duration || 0;
    const sec = Math.floor(cur);
    const saveGap = document.hidden ? 30 : 12;
    if (currentItem && dur > 5 && Math.abs(sec - lastSaveSec) >= saveGap) {
      lastSaveSec = sec;
      savePosition(cur, dur);
    }
    if (document.hidden) {
      syncMediaPositionState(false);
      return;
    }
    syncTimeDisplay(cur, dur, false);
    updateSubtitleOverlay(cur);
    syncMediaPositionState(false);
  });

  window.addEventListener("pagehide", persistNow);
  document.addEventListener("visibilitychange", () => {
    if (document.hidden) {
      persistNow();
    } else {
      if (inlineExo.active) {
        syncTimeDisplay((inlineExo.positionMs || 0) / 1000, (inlineExo.durationMs || 0) / 1000, true);
        if (!inlineExo.isFullscreen && currentItem?.type === "video") {
          try { getBridge()?.inlinePlayerSyncElement?.("#videoBox"); } catch (_) {}
        }
      } else {
        if (dsp && dsp.ctx.state === "suspended" && !player.paused) dsp.ctx.resume().catch(() => {});
        syncTimeDisplay(player.currentTime || 0, player.duration || 0, true);
      }
      autoScanNative(false);
    }
  });

  player.addEventListener("error", () => {
    DOM.errorMsg.textContent = "Codec unsupported by WebView (e.g. AC3/DTS/MKV).";
    const b = getBridge();
    const canExt = currentItem && !currentItem.isPicked && currentItem.id.startsWith("/") && b && typeof b.openFile === "function";
    DOM.openExtBtn.style.display = canExt ? "inline-flex" : "none";
    errorBanner.classList.add("show");
  });
  DOM.openExtBtn.onclick = () => {
    const b = getBridge();
    if (currentItem?.id && b && typeof b.openFile === "function") b.openFile(currentItem.id);
  };

  scrub.addEventListener("input", () => {
    scrub._dragging = true;
    scrub.style.setProperty("--scrub-pct", (scrub.value / 10).toFixed(1) + "%");
    const dur = inlineExo.active ? (inlineExo.durationMs / 1000) : player.duration;
    if (Number.isFinite(dur) && dur > 0) {
      const t = fmtTime((scrub.value / 1000) * dur);
      DOM.curTime.textContent = t;
      if (DOM.audioClock) DOM.audioClock.textContent = t;
    }
  });
  scrub.addEventListener("change", () => {
    scrub._dragging = false;
    if (inlineExo.active && inlineExo.durationMs > 0) {
      const nextMs = Math.floor((scrub.value / 1000) * inlineExo.durationMs);
      inlineExo.positionMs = nextMs;
      inlineExo.seekFreezeUntil = Date.now() + 900;
      inlineExo.hasReachedTarget = true;
      getBridge()?.inlinePlayerSeek?.(nextMs);
      if (inlineExo.durationMs > 5000) { lastSaveSec = Math.floor(nextMs / 1000); savePosition(nextMs / 1000, inlineExo.durationMs / 1000); }
    } else if (Number.isFinite(player.duration)) {
      player.currentTime = (scrub.value / 1000) * player.duration;
    }
    scheduleAutoHide();
  });

  DOM.vScrubRow.addEventListener("click", (e) => e.stopPropagation());
  vScrub.addEventListener("input", (e) => {
    e.stopPropagation();
    vScrub._dragging = true;
    vScrub.style.setProperty("--scrub-pct", (vScrub.value / 10).toFixed(1) + "%");
    clearTimeout(hideTimer);
    const dur = inlineExo.active ? (inlineExo.durationMs / 1000) : player.duration;
    if (Number.isFinite(dur) && dur > 0) {
      const t = (vScrub.value / 1000) * dur;
      DOM.vCurTime.textContent = fmtTime(t);
      DOM.vRemTime.textContent = fmtTime(dur);
    }
  });
  vScrub.addEventListener("change", (e) => {
    e.stopPropagation();
    vScrub._dragging = false;
    if (inlineExo.active && inlineExo.durationMs > 0) {
      const nextMs = Math.floor((vScrub.value / 1000) * inlineExo.durationMs);
      inlineExo.positionMs = nextMs;
      inlineExo.seekFreezeUntil = Date.now() + 900;
      inlineExo.hasReachedTarget = true;
      getBridge()?.inlinePlayerSeek?.(nextMs);
      if (inlineExo.durationMs > 5000) { lastSaveSec = Math.floor(nextMs / 1000); savePosition(nextMs / 1000, inlineExo.durationMs / 1000); }
    } else if (Number.isFinite(player.duration)) {
      player.currentTime = (vScrub.value / 1000) * player.duration;
    }
    scheduleAutoHide();
  });

  DOM.vPlayBtn.onclick = (e) => { e.stopPropagation(); togglePlay(); };
  DOM.playBtn.onclick = togglePlay;
  DOM.miniPlayBtn.onclick = togglePlay;
  DOM.vPrevBtn.onclick = (e) => { e.stopPropagation(); stepQueue(-1); };
  DOM.vNextBtn.onclick = (e) => { e.stopPropagation(); stepQueue(1); };
  DOM.vRewBtn.onclick = (e) => { e.stopPropagation(); seekBy(-10, "left"); };
  DOM.vFwdBtn.onclick = (e) => { e.stopPropagation(); seekBy(10, "right"); };
  DOM.rewBtn.onclick = () => seekBy(-10, "left");
  DOM.fwdBtn.onclick = () => seekBy(10, "right");
  DOM.deckSubBtn.onclick = openSubSheet;
  DOM.deckAudioBtn.onclick = openAudioTrackSheet;
  DOM.audioTrackBtn.onclick = (e) => { e.stopPropagation(); openAudioTrackSheet(); };
  DOM.prevBtn.onclick = () => stepQueue(-1);
  DOM.nextBtn.onclick = () => stepQueue(1);
  DOM.miniNextBtn.onclick = () => stepQueue(1);

  DOM.speedBtn.onclick = () => {
    prefs.speedIdx = (prefs.speedIdx + 1) % SPEEDS.length;
    const spd = SPEEDS[prefs.speedIdx];
    player.playbackRate = spd;
    if (inlineExo.active) getBridge()?.inlinePlayerSetSpeed?.(spd);
    saveJson(PREFS_KEY, prefs);
    syncPlayerUI();
  };

  DOM.loopBtn.onclick = () => {
    prefs.loop = !prefs.loop;
    player.loop = prefs.loop;
    saveJson(PREFS_KEY, prefs);
    syncPlayerUI();
  };

  function getLiveCurSec() {
    if (inlineExo.active) {
      try {
        const st = getBridge()?.inlinePlayerGetStateObj?.();
        if (st && st.active && Number.isFinite(Number(st.positionMs))) {
          const ms = Number(st.positionMs);
          if (ms > 0 || (inlineExo.positionMs || 0) === 0) return ms / 1000;
        }
      } catch (_) {}
      return (inlineExo.positionMs || 0) / 1000;
    }
    return player.currentTime || 0;
  }

  DOM.abLoopBtn.onclick = () => {
    if (!currentItem) return;
    const cur = getLiveCurSec();
    if (abA === null) {
      abA = cur;
      abB = null;
      showStageNote(`Point A: ${fmtTime(abA)}`);
    } else if (abB === null) {
      if (cur <= abA + 0.5) {
        showStageNote("Point B must be after Point A");
        return;
      }
      abB = cur;
      if (inlineExo.active) {
        const nextMs = Math.floor(abA * 1000);
        inlineExo.positionMs = nextMs;
        inlineExo.abSeekAt = Date.now();
        inlineExo.seekFreezeUntil = Date.now() + 700;
        inlineExo.hasReachedTarget = true;
        getBridge()?.inlinePlayerSeek?.(nextMs);
        syncTimeDisplay(abA, inlineExo.durationMs / 1000, true);
      } else {
        player.currentTime = abA;
      }
      showStageNote(`Looping ${fmtTime(abA)} → ${fmtTime(abB)}`);
    } else {
      abA = null;
      abB = null;
      showStageNote("A-B loop cleared");
    }
    syncAbBtn();
  };

  // Sleep Timer
  const SLEEP_PRESETS = [0, 15, 30, 45, 60, 90];
  let sleepEndAt = 0;
  let sleepTicker = null;

  function updateSleepBtn() {
    const remMin = sleepEndAt ? Math.ceil(Math.max(0, sleepEndAt - Date.now()) / 60000) : 0;
    const label = sleepEndAt ? `${remMin}m` : "Sleep";
    [DOM.sleepBtn, DOM.vSleepBtn].forEach((b) => {
      if (!b) return;
      b.textContent = label;
      b.classList.toggle("active", !!sleepEndAt);
    });
  }

  function applySleepMinutes(rawMins) {
    let mins = parseInt(rawMins, 10);
    let clampedNote = "";
    if (!Number.isFinite(mins) || mins <= 0) mins = 0;
    else if (mins > 360) { mins = 360; clampedNote = "Adjusted to max 360m"; }
    clearInterval(sleepTicker);
    sleepTicker = null;
    if (!mins) {
      sleepEndAt = 0;
      updateSleepBtn();
      showStageNote("Sleep timer off");
      return;
    }
    prefs.lastSleepMin = mins;
    saveJson(PREFS_KEY, prefs);
    sleepEndAt = Date.now() + mins * 60000;
    updateSleepBtn();
    showStageNote(clampedNote ? `${clampedNote} · ${mins}m` : `Sleep timer: ${mins}m`);
    sleepTicker = setInterval(() => {
      if (Date.now() >= sleepEndAt) {
        clearInterval(sleepTicker);
        sleepTicker = null;
        sleepEndAt = 0;
        updateSleepBtn();
        persistNow();
        try {
          if (inlineExo.active) getBridge()?.inlinePlayerPause?.();
          else player.pause();
        } catch {}
        const b = getBridge();
        if (b && typeof b.closeApp === "function") b.closeApp();
        else if (b && typeof b.close === "function") b.close();
        else if (b && typeof b.finish === "function") b.finish();
        else window.close();
      } else {
        updateSleepBtn();
      }
    }, 30000);
  }

  function openSleepSheet() {
    const activeRem = sleepEndAt ? Math.ceil(Math.max(0, sleepEndAt - Date.now()) / 60000) : 0;
    const chips = SLEEP_PRESETS.map((m) => {
      const lbl = m === 0 ? "Off" : `${m}m`;
      const isAct = (m === 0 && !sleepEndAt) || (m > 0 && activeRem === m);
      return `<button class="preset-chip tap-rim ${isAct ? "active" : ""}" data-sleep-min="${m}">${lbl}</button>`;
    }).join("");
    DOM.sheetList.innerHTML = `
      <div class="preset-grid">${chips}</div>
      <div class="mkdir-row">
        <input type="number" id="customSleepInput" min="1" max="360" inputmode="numeric" value="${prefs.lastSleepMin > 0 ? prefs.lastSleepMin : 20}" placeholder="Minutes (1–360)">
        <button class="back-btn tap-rim" id="customSleepBtn" style="height:38px;background:var(--accent-bg);border-color:var(--accent-border);color:#FFF4DF;">Start</button>
      </div>
      <div class="calm-note">Pauses playback and exits MX Lite when the timer ends. Values over 360m auto-adjust cleanly.</div>`;
    openSheet("Sleep Timer");
  }
  DOM.sleepBtn.onclick = openSleepSheet;

  function cycleAudioDSP() {
    const cur = getDspMode();
    const next = DSP_MODES[(DSP_MODES.indexOf(cur) + 1) % DSP_MODES.length];
    setDspMode(next);
    saveJson(PREFS_KEY, prefs);
    applyAudioDSP();
    syncPlayerUI();
  }

  DOM.voiceBtn.onclick = cycleAudioDSP;
  DOM.vVoiceBtn.onclick = (e) => { e.stopPropagation(); cycleAudioDSP(); scheduleAutoHide(); };


  const FIT_MODES = [
    { id: "fit", label: "Original · Fit", exo: "fit", cover: false },
    { id: "zoom", label: "Full Screen · Zoom", exo: "zoom", cover: true }
  ];
  let aspectToastTimer = null;

  function getFitModeObj() {
    const id = prefs.fitMode || (prefs.cover ? "zoom" : "fit");
    return FIT_MODES.find((m) => m.id === id) || FIT_MODES[0];
  }

  function showAspectToast(text) {
    const elToast = DOM.aspectToast;
    if (!elToast) return;
    elToast.textContent = text;
    elToast.classList.add("show");
    clearTimeout(aspectToastTimer);
    aspectToastTimer = setTimeout(() => elToast.classList.remove("show"), 1350);
  }

  DOM.fitBtn.onclick = (e) => {
    e.stopPropagation();
    const cur = getFitModeObj();
    const next = FIT_MODES[(FIT_MODES.findIndex((m) => m.id === cur.id) + 1) % FIT_MODES.length];
    prefs.fitMode = next.id;
    prefs.cover = next.cover;
    videoBox.classList.toggle("cover", next.cover);
    if (inlineExo.active) getBridge()?.inlinePlayerSetResizeMode?.(next.exo);
    saveJson(PREFS_KEY, prefs);
    syncPlayerUI();
    showAspectToast(next.label);
    scheduleAutoHide();
  };

  DOM.lockBtn.onclick = (e) => {
    e.stopPropagation();
    clearTimeout(unlockHideTimer);
    videoBox.classList.add("locked");
    videoBox.classList.remove("show-unlock");
  };
  DOM.unlockBtn.onclick = (e) => {
    e.stopPropagation();
    clearTimeout(unlockHideTimer);
    videoBox.classList.remove("locked", "show-unlock", "controls-hidden");
    scheduleAutoHide();
  };

  DOM.fsBtn.onclick = (e) => {
    e.stopPropagation();
    if (inlineExo.active) {
      const nextFs = !inlineExo.isFullscreen;
      inlineExo.isFullscreen = nextFs;
      videoBox.classList.toggle("cinema-full", nextFs);
      syncFullscreenOverlays();
      getBridge()?.inlinePlayerSetFullscreen?.(nextFs, nextFs ? "portrait" : "auto");
      if (nextFs) syncDeviceGestureLevels();
      syncPlayerUI();
      scheduleAutoHide();
      return;
    }
    if (document.fullscreenElement) {
      document.exitFullscreen().catch(() => {});
      videoBox.classList.add("cinema-full");
      syncPlayerUI();
      return;
    }
    videoBox.classList.toggle("cinema-full");
    syncPlayerUI();
  };
  DOM.landBtn.onclick = (e) => {
    e.stopPropagation();
    if (inlineExo.active) {
      const nextFs = !inlineExo.isFullscreen;
      inlineExo.isFullscreen = nextFs;
      videoBox.classList.toggle("cinema-full", nextFs);
      syncFullscreenOverlays();
      getBridge()?.inlinePlayerSetFullscreen?.(nextFs, nextFs ? "landscape" : "auto");
      syncPlayerUI();
      scheduleAutoHide();
      return;
    }
    if (document.fullscreenElement) {
      document.exitFullscreen().catch(() => {});
      videoBox.classList.remove("cinema-full");
      syncPlayerUI();
      return;
    }
    videoBox.classList.add("cinema-full");
    if (videoBox.requestFullscreen) {
      videoBox.requestFullscreen().catch(() => showStageNote("Landscape fullscreen unavailable"));
    }
    syncPlayerUI();
  };
  document.addEventListener("fullscreenchange", () => {
    syncFullscreenOverlays();
    if (!document.fullscreenElement) {
      videoBox.classList.remove("cinema-full");
      player.style.filter = "";
      const b = getBridge();
      if (gestureState.origBriMode === 1 && gestureState.lastSentBri !== -1 && b?.runShizukuAsync && getDeviceCaps().shizukuReady) {
        b.runShizukuAsync("settings put system screen_brightness_mode 1").catch(() => {});
        gestureState.lastSentBri = -1;
      }
    } else {
      syncDeviceGestureLevels();
      syncTimeDisplay(
        inlineExo.active ? ((inlineExo.positionMs || 0) / 1000) : (player.currentTime || 0),
        inlineExo.active ? ((inlineExo.durationMs || 0) / 1000) : (player.duration || 0),
        true
      );
    }
    syncPlayerUI();
  });
  DOM.pipBtn.onclick = (e) => {
    e.stopPropagation();
    const b = getBridge();
    if (b && typeof b.enterPiP === "function") b.enterPiP(16, 9);
  };
  window.addEventListener("miniapp_pip_changed", (e) => {
    document.body.classList.toggle("in-pip", !!e.detail?.isInPictureInPictureMode);
  });

  if (DOM.vSpeedBtn) DOM.vSpeedBtn.onclick = (e) => { e.stopPropagation(); DOM.speedBtn.click(); };
  if (DOM.vLoopBtn) DOM.vLoopBtn.onclick = (e) => { e.stopPropagation(); DOM.loopBtn.click(); };
  if (DOM.vAbLoopBtn) DOM.vAbLoopBtn.onclick = (e) => { e.stopPropagation(); DOM.abLoopBtn.click(); };
  if (DOM.vSleepBtn) DOM.vSleepBtn.onclick = (e) => { e.stopPropagation(); DOM.sleepBtn.click(); };
  if (DOM.vHideBtn) DOM.vHideBtn.onclick = (e) => { e.stopPropagation(); DOM.closeStageBtn.click(); };
  const aHideBtn = el("aHideBtn");
  if (aHideBtn) aHideBtn.onclick = (e) => { e.stopPropagation(); DOM.closeStageBtn.click(); };

  DOM.closeStageBtn.onclick = () => {
    persistNow();
    if (inlineExo.active) {
      const b = getBridge();
      if (inlineExo.isFullscreen) b?.inlinePlayerSetFullscreen?.(false, "auto");
      b?.inlinePlayerStopEx?.();
      inlineExo.active = false;
      inlineExo.isFullscreen = false;
      inlineExo.isPlaying = false;
      syncFullscreenOverlays();
      document.documentElement.classList.remove("inline-exo-active");
      document.body.classList.remove("inline-exo-active");
    }
    if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    videoBox.classList.remove("cinema-full");
    stageWrap.classList.remove("open");
    if (currentItem) DOM.bottomBar.style.display = "block";
    renderResumeCard();
    syncPlayerUI();
  };
  DOM.nowMini.onclick = () => {
    if (currentItem) {
      if ((currentItem.type === "video" || currentItem.type === "audio") && !inlineExo.active && !player.src) {
        playItem(currentItem, currentIndex);
        return;
      }
      stageWrap.classList.add("open");
      DOM.bottomBar.style.display = "none";
      renderResumeCard();
      stageWrap.scrollIntoView({ behavior: "smooth", block: "nearest" });
      if (inlineExo.active && !inlineExo.isFullscreen && currentItem.type === "video") {
        setTimeout(() => { try { getBridge()?.inlinePlayerSyncElement?.("#videoBox"); } catch (_) {} }, 120);
      }
    }
  };

  if (DOM.searchToggleBtn) {
    DOM.searchToggleBtn.onclick = () => {
      const well = DOM.searchWell;
      const opening = !well.classList.contains("open");
      well.classList.toggle("open", opening);
      DOM.searchToggleBtn.classList.toggle("active", opening);
      if (opening) {
        setTimeout(() => DOM.searchInput.focus(), 40);
      } else if (searchQuery) {
        clearTimeout(searchDebounceTimer);
        searchQuery = "";
        DOM.searchInput.value = "";
        DOM.clearSearchBtn.classList.remove("show");
        render();
      }
    };
  }

  DOM.searchInput.addEventListener("input", (e) => {
    searchQuery = e.target.value;
    DOM.clearSearchBtn.classList.toggle("show", searchQuery.length > 0);
    clearTimeout(searchDebounceTimer);
    if (items.length <= 250) render();
    else searchDebounceTimer = setTimeout(render, 65);
  });
  DOM.clearSearchBtn.onclick = () => {
    clearTimeout(searchDebounceTimer);
    searchQuery = "";
    DOM.searchInput.value = "";
    DOM.clearSearchBtn.classList.remove("show");
    render();
  };

  document.querySelectorAll(".mode-pill").forEach((b) => {
    b.onclick = () => {
      prefs.mode = b.dataset.mode;
      saveJson(PREFS_KEY, prefs);
      syncTabs();
      render();
    };
  });

  document.querySelectorAll("[data-sort]").forEach((b) => {
    b.onclick = () => {
      prefs.sortBy = b.dataset.sort;
      saveJson(PREFS_KEY, prefs);
      syncTabs();
      render();
    };
  });
  if (DOM.inProgressBtn) {
    DOM.inProgressBtn.onclick = () => {
      prefs.inProgressOnly = !prefs.inProgressOnly;
      saveJson(PREFS_KEY, prefs);
      syncTabs();
      render();
    };
  }

  DOM.subBtn.onclick = (e) => { e.stopPropagation(); openSubSheet(); };
  DOM.reorderBtn.onclick = () => { reorderMode = !reorderMode; render(); };
  DOM.settingsBtn.onclick = openSettingsSheet;
  DOM.sheetBackdrop.addEventListener("click", (e) => {
    if (e.target === DOM.sheetBackdrop) closeSheet();
  });

  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape" && DOM.sheetBackdrop.classList.contains("open")) {
      closeSheet();
    } else if (e.key === "Enter" && DOM.sheetBackdrop.classList.contains("open")) {
      const aid = document.activeElement?.id;
      if (aid === "renameInput") el("renameConfirmBtn")?.click();
      else if (aid === "onlineSubQuery" || aid === "onlineSubLang") el("onlineSubGoBtn")?.click();
      else if (aid === "newFolderInput") el("mkdirGoBtn")?.click();
      else if (aid === "customSleepInput") el("customSleepBtn")?.click();
    }
  });

  DOM.sheetList.addEventListener("click", async (e) => {
    const scanBtn = e.target.closest("[data-act-scan]");
    if (scanBtn) {
      const tag = el("scanTag");
      if (tag) tag.textContent = "Scanning...";
      await scanDevice();
      const afterTag = el("scanTag");
      if (afterTag) afterTag.textContent = "Scanned ✓";
      setTimeout(closeSheet, 360);
      return;
    }
    if (e.target.closest("[data-act-pick]")) { closeSheet(); DOM.fileInput.click(); return; }
    if (e.target.closest("[data-act-hidden]")) {
      if (!(hidden.folders.length + hidden.files.length)) {
        const tg = e.target.closest("[data-act-hidden]").querySelector(".ext-tag");
        if (tg) flipButtonText(tg, "Empty", "0");
        return;
      }
      openHiddenSheet();
      return;
    }
    const loopRow = e.target.closest("[data-act-loop]");
    if (loopRow) {
      prefs.loop = !prefs.loop; player.loop = prefs.loop; saveJson(PREFS_KEY, prefs); syncPlayerUI();
      loopRow.classList.toggle("active", prefs.loop);
      loopRow.querySelector(".ext-tag").textContent = prefs.loop ? "ON" : "OFF";
      return;
    }
    const fitRow = e.target.closest("[data-act-fit]");
    if (fitRow) {
      prefs.cover = !prefs.cover; videoBox.classList.toggle("cover", prefs.cover); saveJson(PREFS_KEY, prefs); syncPlayerUI();
      fitRow.classList.toggle("active", prefs.cover);
      fitRow.querySelector(".ext-tag").textContent = prefs.cover ? "FILL" : "FIT";
      return;
    }
    const fbRow = e.target.closest("[data-act-fallback]");
    if (fbRow) {
      prefs.allowShellFallback = !prefs.allowShellFallback; saveJson(PREFS_KEY, prefs);
      fbRow.classList.toggle("active", prefs.allowShellFallback);
      fbRow.querySelector(".ext-tag").textContent = prefs.allowShellFallback ? "ON" : "OFF";
      return;
    }

    const sleepChip = e.target.closest("[data-sleep-min]");
    if (sleepChip) {
      applySleepMinutes(Number(sleepChip.dataset.sleepMin));
      closeSheet();
      return;
    }
    if (e.target.closest("#customSleepBtn")) {
      applySleepMinutes(el("customSleepInput")?.value);
      closeSheet();
      return;
    }

    const delayBtn = e.target.closest("[data-sub-delay]");
    if (delayBtn) {
      const v = delayBtn.dataset.subDelay;
      subOffset = v === "reset" ? 0 : Math.round((subOffset + Number(v)) * 10) / 10;
      saveSubSync();
      updateSubtitleOverlay(inlineExo.active ? ((inlineExo.positionMs || 0) / 1000) : (player.currentTime || 0));
      const valEl = el("subOffsetVal");
      if (valEl) valEl.textContent = `${subOffset > 0 ? "+" : ""}${subOffset.toFixed(1)}s`;
      return;
    }
    const rateBtn = e.target.closest("[data-sub-rate]");
    if (rateBtn) {
      const v = rateBtn.dataset.subRate;
      subRate = v === "reset" ? 1 : Math.max(0.85, Math.min(1.15, Math.round((subRate + Number(v)) * 1000) / 1000));
      saveSubSync();
      updateSubtitleOverlay(inlineExo.active ? ((inlineExo.positionMs || 0) / 1000) : (player.currentTime || 0));
      const valEl = el("subRateVal");
      if (valEl) valEl.textContent = `${subRate.toFixed(3)}x`;
      return;
    }
    if (e.target.closest("[data-sub-online]")) { openOnlineSubSheet(); return; }
    const langChip = e.target.closest("[data-sub-lang-chip]");
    if (langChip) {
      const code = langChip.dataset.subLangChip;
      const info = resolveSubLang(code);
      const langInputEl = el("onlineSubLang");
      if (langInputEl) langInputEl.value = info.isAll ? "" : info.label;
      runOnlineSubSearch(el("onlineSubQuery")?.value || "", code);
      return;
    }
    if (e.target.closest("#onlineSubGoBtn")) {
      runOnlineSubSearch(el("onlineSubQuery")?.value || "", el("onlineSubLang")?.value || "all");
      return;
    }
    const dlSub = e.target.closest("[data-dl-sub]");
    if (dlSub) { await applyOnlineSub(Number(dlSub.dataset.dlSub), dlSub); return; }

    if (e.target.closest("[data-sub-off]")) {
      prefs.subtitlesOff = true;
      saveJson(PREFS_KEY, prefs);
      inlineExo.subsDisabledApplied = true;
      clearSubtitle();
      syncPlayerUI();
      closeSheet();
      showStageNote("Subtitles off");
      return;
    }
    if (e.target.closest("[data-sub-pick]")) { closeSheet(); DOM.subInput.click(); return; }

    const subItem = e.target.closest("[data-sub-path]");
    if (subItem) {
      closeSheet();
      prefs.subtitlesOff = false;
      saveJson(PREFS_KEY, prefs);
      await loadSubtitlePath(subItem.dataset.subPath, subItem.dataset.subName, false);
      syncPlayerUI();
      return;
    }

    const exoSub = e.target.closest("[data-exo-strack]");
    if (exoSub) {
      prefs.subtitlesOff = false;
      saveJson(PREFS_KEY, prefs);
      clearSubtitle();
      activeSubLabel = exoSub.querySelector(".sheet-item-name")?.textContent || "Embedded";
      getBridge()?.inlinePlayerSelectTrack?.("subtitle", Number(exoSub.dataset.exoSgroup), Number(exoSub.dataset.exoStrack));
      DOM.subBtn.classList.add("active");
      syncPlayerUI();
      closeSheet();
      showStageNote("Subtitle switched");
      return;
    }

    const exoAudio = e.target.closest("[data-exo-atrack]");
    if (exoAudio) {
      getBridge()?.inlinePlayerSelectTrack?.("audio", Number(exoAudio.dataset.exoAgroup), Number(exoAudio.dataset.exoAtrack));
      activeAudioTrackIdx = Number(exoAudio.dataset.exoAtrack) + 1;
      syncPlayerUI();
      closeSheet();
      showStageNote("Audio track switched");
      return;
    }

    const natTrack = e.target.closest("[data-native-atrack]");
    if (natTrack && player.audioTracks) {
      const idx = Number(natTrack.dataset.nativeAtrack);
      for (let i = 0; i < player.audioTracks.length; i++) player.audioTracks[i].enabled = (i === idx);
      activeAudioTrackIdx = idx;
      syncPlayerUI();
      closeSheet();
      showStageNote(`Audio Track ${idx + 1}`);
      return;
    }

    const remuxTrack = e.target.closest("[data-remux-atrack]");
    if (remuxTrack) {
      await switchRemuxAudioTrack(Number(remuxTrack.dataset.remuxAtrack));
      return;
    }

    const uhFolder = e.target.closest("[data-unhide-folder]");
    if (uhFolder) {
      const fk = uhFolder.dataset.unhideFolder;
      hidden.folders = hidden.folders.filter((x) => x !== fk);
      buildIndexes();
      saveJson(HIDDEN_KEY, hidden);
      render();
      openHiddenSheet();
      return;
    }
    const uhFile = e.target.closest("[data-unhide-file]");
    if (uhFile) {
      const id = uhFile.dataset.unhideFile;
      hidden.files = hidden.files.filter((x) => x !== id);
      buildIndexes();
      saveJson(HIDDEN_KEY, hidden);
      render();
      openHiddenSheet();
      return;
    }
    if (e.target.closest("[data-fa-rename]") && activeFileActionItem) { openRenameSheet("file", activeFileActionItem); return; }
    if (e.target.closest("[data-fld-rename]") && activeFolderAction) { openRenameSheet("folder", activeFolderAction); return; }
    if (e.target.closest("[data-fld-hide]") && activeFolderAction) {
      const { key: fk, name: fn } = activeFolderAction;
      closeSheet();
      if (!hidden.folders.includes(fk)) hidden.folders.push(fk);
      buildIndexes();
      saveJson(HIDDEN_KEY, hidden);
      render();
      showInSlotUndo(`Hidden "${fn}"`, () => {
        hidden.folders = hidden.folders.filter((x) => x !== fk);
        buildIndexes();
        saveJson(HIDDEN_KEY, hidden);
        render();
      });
      return;
    }
    if (e.target.closest("[data-fld-del]") && activeFolderAction) {
      if (deleteConfirmId !== activeFolderAction.key) {
        deleteConfirmId = activeFolderAction.key;
        const btn = el("delFolderBtn");
        if (btn) {
          btn.classList.add("danger-confirm");
          btn.querySelector(".sheet-item-name").textContent = "Tap again to permanently delete folder";
        }
        return;
      }
      await executeDeleteFolder(activeFolderAction.key);
      return;
    }
    if (e.target.closest("#renameConfirmBtn") && renameContext) {
      const val = el("renameInput")?.value || "";
      if (renameContext.kind === "folder") await executeRenameFolder(renameContext.target.key, renameContext.target.name, val);
      else await executeRenameFile(renameContext.target, val);
      return;
    }
    if (e.target.closest("[data-fa-move]") && activeFileActionItem) {
      pendingMove = [activeFileActionItem];
      closeSheet();
      renderMoveBanner();
      return;
    }
    if (e.target.closest("[data-fa-hide]") && activeFileActionItem) {
      const it = activeFileActionItem;
      closeSheet();
      if (!hidden.files.includes(it.id)) hidden.files.push(it.id);
      buildIndexes();
      saveJson(HIDDEN_KEY, hidden);
      render();
      showInSlotUndo(`Hidden "${it.name}"`, () => {
        hidden.files = hidden.files.filter((x) => x !== it.id);
        buildIndexes();
        saveJson(HIDDEN_KEY, hidden);
        render();
      });
      return;
    }
    if (e.target.closest("[data-fa-del]") && activeFileActionItem) {
      if (deleteConfirmId !== activeFileActionItem.id) {
        deleteConfirmId = activeFileActionItem.id;
        const btn = el("delFileBtn");
        if (btn) {
          btn.classList.add("danger-confirm");
          btn.querySelector(".sheet-item-name").textContent = "Tap again to permanently delete";
        }
        return;
      }
      await executeDelete(activeFileActionItem);
      return;
    }
    const destBtn = e.target.closest("[data-dest-dir]");
    if (destBtn && pendingMove) {
      await executeMove(pendingMove, destBtn.dataset.destDir);
      return;
    }
    if (e.target.closest("#mkdirGoBtn") && pendingMove) {
      const rawName = (el("newFolderInput")?.value || "").trim().replace(/[/\\]+/g, "_");
      if (!rawName) return;
      await executeMove(pendingMove, `/sdcard/Download/${rawName}`);
      return;
    }

    if (e.target.closest("[data-unhide-all]")) {
      hidden = { folders: [], files: [] };
      buildIndexes();
      saveJson(HIDDEN_KEY, hidden);
      render();
      closeSheet();
    }
  });

  DOM.subInput.addEventListener("change", async (e) => {
    const f = e.target.files?.[0];
    if (!f) return;
    const raw = await f.text();
    const cues = parseSrt(raw);
    if (!cues.length) { showStageNote("No valid cues in subtitle"); e.target.value = ""; return; }
    activeCues = cues;
    activeSubLabel = f.name;
    lastCueText = "";
    prefs.subtitlesOff = false;
    saveJson(PREFS_KEY, prefs);
    DOM.subBtn.classList.add("active");
    updateSubtitleOverlay(inlineExo.active ? (inlineExo.positionMs / 1000) : (player.currentTime || 0));
    showStageNote(`Sub: ${f.name}`);
    e.target.value = "";
  });

  DOM.mediaList.addEventListener("click", async (e) => {
    const delBtn = e.target.closest("[data-del]");
    if (delBtn) {
      e.stopPropagation();
      const id = delBtn.dataset.del;
      const target = pickedItems.find((x) => x.id === id);
      if (target?.url) URL.revokeObjectURL(target.url);
      pickedItems = pickedItems.filter((x) => x.id !== id);
      buildIndexes();
      await deletePickedFromDB(id);
      render();
      return;
    }
    const menuBtn = e.target.closest("[data-file-menu]");
    if (menuBtn) {
      e.stopPropagation();
      openFileActionSheet(currentQueue[Number(menuBtn.dataset.fileMenu)]);
      return;
    }
    const moveBtn = e.target.closest("[data-move-folder]");
    if (moveBtn) {
      e.stopPropagation();
      const idx = Number(moveBtn.dataset.fidx);
      const delta = Number(moveBtn.dataset.moveFolder);
      const keys = [...renderedFolderKeys];
      const targetIdx = idx + delta;
      if (targetIdx >= 0 && targetIdx < keys.length) {
        [keys[idx], keys[targetIdx]] = [keys[targetIdx], keys[idx]];
        const rest = folderOrder.filter((k) => !keys.includes(k));
        folderOrder = [...keys, ...rest];
        saveJson(FOLDER_ORDER_KEY, folderOrder);
        render();
      }
      return;
    }
    const folderMenuBtn = e.target.closest("[data-folder-menu]");
    if (folderMenuBtn) {
      e.stopPropagation();
      openFolderActionSheet(folderMenuBtn.dataset.folderMenu, folderMenuBtn.dataset.folderName);
      return;
    }
    const folderCard = e.target.closest("[data-folder-key]");
    if (folderCard) {
      if (reorderMode) return;
      exitSelectMode();
      activeFolderKey = folderCard.dataset.folderKey;
      render();
      window.scrollTo({ top: 0, behavior: "instant" });
      return;
    }
    const row = e.target.closest("[data-idx]");
    if (!row) return;
    const idx = Number(row.dataset.idx);
    const it = currentQueue[idx];
    if (!it) return;
    if (selectMode) {
      toggleRowSelectionInPlace(row, it);
      return;
    }
    playItem(it, idx);
  });

  // Long-press a media row to enter Multi-Select
  let rowPressTimer = null;
  DOM.mediaList.addEventListener("touchstart", (e) => {
    if (selectMode) return;
    const row = e.target.closest(".media-row[data-idx]");
    if (!row || e.target.closest("button")) return;
    const idx = Number(row.dataset.idx);
    rowPressTimer = setTimeout(() => {
      const it = currentQueue[idx];
      if (!it) return;
      selectMode = true;
      selectedIds.clear();
      selectedIds.add(it.id);
      multiDeleteArmed = false;
      render();
    }, 440);
  }, { passive: true });
  ["touchend", "touchmove", "touchcancel"].forEach((ev) => {
    DOM.mediaList.addEventListener(ev, () => { clearTimeout(rowPressTimer); }, { passive: true });
  });

  // One-handed Bottom Dock handlers
  DOM.btBackBtn.onclick = () => {
    if (activeFolderKey !== null || searchQuery.trim() || prefs.inProgressOnly) {
      exitSelectMode();
      if (searchQuery.trim()) {
        clearTimeout(searchDebounceTimer);
        searchQuery = "";
        DOM.searchInput.value = "";
        DOM.clearSearchBtn.classList.remove("show");
      }
      if (prefs.inProgressOnly) {
        prefs.inProgressOnly = false;
        saveJson(PREFS_KEY, prefs);
        syncTabs();
      }
      activeFolderKey = null;
      render();
      window.scrollTo({ top: 0, behavior: "smooth" });
    } else {
      window.scrollTo({ top: 0, behavior: "smooth" });
    }
  };

  DOM.btActionBtn.onclick = () => {
    const inSubView = activeFolderKey !== null || !!searchQuery.trim() || prefs.inProgressOnly;
    if (inSubView) {
      if (selectMode) {
        exitSelectMode();
        render();
      } else {
        selectMode = true;
        selectedIds.clear();
        multiDeleteArmed = false;
        render();
      }
    } else {
      reorderMode = !reorderMode;
      render();
    }
  };

  DOM.btFilterBtn.onclick = () => {
    const modes = ["all", "video", "audio"];
    prefs.mode = modes[(modes.indexOf(prefs.mode) + 1) % modes.length];
    saveJson(PREFS_KEY, prefs);
    syncTabs();
    render();
  };

  if (DOM.btSettingsBtn) DOM.btSettingsBtn.onclick = openSettingsSheet;

  // Multi-Select Batch Action handlers
  DOM.multiCancelBtn.onclick = () => { exitSelectMode(); render(); };

  DOM.multiAllBtn.onclick = () => {
    const allSel = currentQueue.length > 0 && currentQueue.every((x) => selectedIds.has(x.id));
    if (allSel) selectedIds.clear();
    else currentQueue.forEach((x) => selectedIds.add(x.id));
    multiDeleteArmed = false;
    syncVisibleSelectionInPlace();
  };

  DOM.multiMoveBtn.onclick = () => {
    const targets = currentQueue.filter((x) => selectedIds.has(x.id) && !x.isPicked);
    if (!targets.length) return;
    pendingMove = targets;
    exitSelectMode();
    render();
    openMoveDestSheet();
  };

  DOM.multiHideBtn.onclick = () => {
    const targets = currentQueue.filter((x) => selectedIds.has(x.id) && !x.isPicked);
    if (!targets.length) return;
    const ids = targets.map((x) => x.id);
    for (const id of ids) {
      if (!hidden.files.includes(id)) hidden.files.push(id);
    }
    buildIndexes();
    saveJson(HIDDEN_KEY, hidden);
    exitSelectMode();
    render();
    showInSlotUndo(`Hidden ${ids.length} ${ids.length === 1 ? "file" : "files"}`, () => {
      hidden.files = hidden.files.filter((x) => !ids.includes(x));
      buildIndexes();
      saveJson(HIDDEN_KEY, hidden);
      render();
    });
  };

  DOM.multiDelBtn.onclick = async () => {
    const targets = currentQueue.filter((x) => selectedIds.has(x.id));
    if (!targets.length) return;
    if (!multiDeleteArmed) {
      multiDeleteArmed = true;
      syncMultiBar();
      return;
    }
    multiDeleteArmed = false;
    const removedIds = new Set();
    for (const it of targets) {
      if (it.isPicked) {
        if (it.url) URL.revokeObjectURL(it.url);
        pickedItems = pickedItems.filter((x) => x.id !== it.id);
        await deletePickedFromDB(it.id);
        continue;
      }
      if (await deleteStorageItem(it)) removedIds.add(it.id);
    }
    if (removedIds.size) {
      items = items.filter((x) => !removedIds.has(x.id));
      saveLibraryToDB(items, srtFiles, lastMediaVersions);
      saveJson(POS_KEY, positions);
      saveJson(SUB_SYNC_KEY, subSyncMap);
    }
    buildIndexes();
    exitSelectMode();
    render();
  };

  // Persistent Picked Files via IndexedDB
  DOM.fileInput.addEventListener("change", async (e) => {
    const files = Array.from(e.target.files || []);
    if (!files.length) return;
    const added = [];
    for (const f of files) {
      const ext = getExt(f.name);
      const isAud = f.type.startsWith("audio/") || AUDIO_EXT.has(ext);
      const isVid = f.type.startsWith("video/") || VIDEO_EXT.has(ext);
      if (!isAud && !isVid) continue;
      const rec = {
        id: `pick:${f.name}:${f.size}`,
        name: f.name,
        ext,
        type: isAud ? "audio" : "video",
        sizeStr: fmtBytes(f.size),
        blob: f
      };
      await savePickedToDB(rec);
      pickedItems = pickedItems.filter((x) => x.id !== rec.id);
      added.push(prepareItem({
        id: rec.id,
        name: rec.name,
        folder: "Picked",
        folderKey: "Picked",
        ext: rec.ext,
        type: rec.type,
        sizeStr: rec.sizeStr,
        isPicked: true,
        url: URL.createObjectURL(f)
      }));
    }
    pickedItems = [...added, ...pickedItems];
    buildIndexes();
    activeFolderKey = "Picked";
    render();
    if (added.length) {
      const idx = currentQueue.findIndex((x) => x.id === added[0].id);
      if (idx >= 0) playItem(currentQueue[idx], idx);
    }
    e.target.value = "";
  });

  // Concurrency-limited worker pool
  async function runWithConcurrency(list, limit, worker) {
    const results = new Array(list.length);
    let cursor = 0;
    const runners = Array.from({ length: Math.min(limit, list.length) }, async () => {
      while (cursor < list.length) {
        const idx = cursor++;
        results[idx] = await worker(list[idx], idx);
      }
    });
    await Promise.all(runners);
    return results;
  }

  function extractMediaFromScan(raw) {
    if (!raw) return [];
    const txt = unpackOut(raw);
    const lines = String(txt).split(/\r?\n/);
    const blockedPrefixes = [];
    const mediaPaths = [];
    let readingNomedia = true;

    for (let i = 0; i < lines.length; i++) {
      const line = lines[i].trim();
      if (!line) continue;
      if (line === "__NOMEDIA_END__") { readingNomedia = false; continue; }
      if (line.startsWith("__SCAN_DONE_") || line.startsWith("__TMX_DONE_")) break;
      if (readingNomedia && line.endsWith("/.nomedia")) {
        blockedPrefixes.push(line.slice(0, -".nomedia".length));
      } else if (line.startsWith("/sdcard/") || line.startsWith("/storage/")) {
        mediaPaths.push(line);
      }
    }

    return mediaPaths.filter((p) => {
      if (p.includes("/.")) return false;
      for (let i = 0; i < blockedPrefixes.length; i++) {
        if (p.startsWith(blockedPrefixes[i])) return false;
      }
      return true;
    });
  }

  async function scanViaShizuku(findCmd) {
    const b = getBridge();
    if (!b || typeof b.runShizukuAsync !== "function" || !getDeviceCaps().shizukuReady) return [];
    try {
      return extractMediaFromScan(await b.runShizukuAsync(findCmd));
    } catch { return []; }
  }

  async function scanViaTermuxFile(findCmd) {
    const out = await runTermuxCmd(findCmd, "scan_list.txt", 10000);
    return out ? extractMediaFromScan(out) : [];
  }

  async function queryMediaPaginated(b, type) {
    const all = [];
    let offset = 0;
    const pageSize = 1000;
    const maxItems = 6000;
    while (offset < maxItems) {
      const res = parseBridgeJson(await b.queryMediaAsync({ type, limit: pageSize, offset, sort: "date_desc" }));
      if (!res || !res.ok || !Array.isArray(res.items)) {
        if (offset === 0) return { ok: false, error: res?.error || "MediaStore query failed", items: [] };
        break;
      }
      for (let i = 0; i < res.items.length; i++) all.push(res.items[i]);
      if (!res.hasMore || res.items.length < pageSize) break;
      offset += res.items.length;
    }
    return { ok: true, items: all };
  }

  async function scanSrtInFolders(b, dirs) {
    if (!b || typeof b.listDirectoryAsync !== "function" || !dirs.length) return [];
    const dirResults = await runWithConcurrency(dirs, 6, (d) =>
      b.listDirectoryAsync(d).then(parseBridgeJson).catch(() => null)
    );
    const parsedSrts = [];
    for (let i = 0; i < dirs.length; i++) {
      const res = dirResults[i];
      if (!res?.ok || !Array.isArray(res.entries)) continue;
      const dir = dirs[i];
      for (let j = 0; j < res.entries.length; j++) {
        const ent = res.entries[j];
        if (ent.isDir || !ent.name || !SUB_RE.test(ent.name)) continue;
        const srtPath = ent.path || `${dir}/${ent.name}`;
        parsedSrts.push({
          path: srtPath,
          name: ent.name,
          folderKey: dir,
          base: srtPath.replace(SUB_RE, "").toLowerCase()
        });
      }
    }
    return parsedSrts;
  }

  async function getMediaVersions(b) {
    if (!b || typeof b.getMediaStoreVersionAsync !== "function") return null;
    try {
      const [vv, av] = await Promise.all([
        b.getMediaStoreVersionAsync("videos").then(parseBridgeJson).catch(() => null),
        b.getMediaStoreVersionAsync("audio").then(parseBridgeJson).catch(() => null)
      ]);
      const vStr = vv?.ok && vv.version != null ? String(vv.version) : "";
      const aStr = av?.ok && av.version != null ? String(av.version) : "";
      if (!vStr && !aStr) return null;
      return { video: vStr, audio: aStr };
    } catch { return null; }
  }

  async function scanViaNativeMediaStore() {
    const b = getBridge();
    if (!b || typeof b.queryMediaAsync !== "function") {
      return { ok: false, error: "Native MediaStore unavailable" };
    }
    try {
      const [vidRes, audRes, versions] = await Promise.all([
        queryMediaPaginated(b, "video"),
        queryMediaPaginated(b, "audio"),
        getMediaVersions(b)
      ]);
      if (!vidRes.ok && !audRes.ok) {
        return { ok: false, error: vidRes.error || audRes.error || "MediaStore query failed" };
      }

      const seen = new Set();
      const parsed = [];
      const folderSet = new Set();

      const processBatch = (list, mType) => {
        for (let i = 0; i < list.length; i++) {
          const m = list[i];
          const path = m.path || "";
          if (!path || seen.has(path) || path.includes("/.")) continue;
          seen.add(path);
          const parts = path.split("/");
          const name = m.name || parts[parts.length - 1] || "Media";
          const folder = parts.length >= 2 ? parts[parts.length - 2] : (m.bucket || "Storage");
          const folderKey = parts.slice(0, -1).join("/") || "/";
          folderSet.add(folderKey);
          const ext = getExt(name);
          const dateModifiedMs = Number(m.dateModified) || 0;
          const durMs = Number(m.durationMs);
          const durSec = Number.isFinite(durMs) && durMs > 0
            ? Math.round(durMs / 1000)
            : (Number(m.duration) > 0 ? Math.round(Number(m.duration)) : 0);
          const sizeBytes = Number(m.size) || 0;
          parsed.push(prepareItem({
            id: path, name, folder, folderKey, ext, dateModifiedMs, dur: durSec,
            sizeBytes,
            thumbUrl: m.thumbnailUrl || m.albumArt || m.coverUrl || "",
            type: mType === "audio" || AUDIO_EXT.has(ext) ? "audio" : "video",
            sizeStr: sizeBytes ? fmtBytes(sizeBytes) : "",
            url: toFileUrl(path)
          }));
        }
      };

      processBatch(vidRes.items, "video");
      processBatch(audRes.items, "audio");

      const parsedSrts = await scanSrtInFolders(b, Array.from(folderSet));
      parsed.sort((a, b2) => COLLATOR.compare(a.name, b2.name));
      return { ok: true, items: parsed, srts: parsedSrts, versions };
    } catch (e) {
      return { ok: false, error: e?.message || "Native scan failed" };
    }
  }

  function pruneOrphanedMeta() {
    if (!pickedLoaded || !items.length) return;
    let posChanged = false;
    for (const k of Object.keys(positions)) {
      if (!itemById.has(k)) { delete positions[k]; posChanged = true; }
    }
    if (posChanged) saveJson(POS_KEY, positions);

    let subChanged = false;
    for (const k of Object.keys(subSyncMap)) {
      if (!itemById.has(k)) { delete subSyncMap[k]; subChanged = true; }
    }
    if (subChanged) saveJson(SUB_SYNC_KEY, subSyncMap);
  }

  function computeLibSig(list, srts) {
    let h = list.length + ":" + srts.length + "|";
    for (let i = 0; i < list.length; i++) {
      const x = list[i];
      h += `${x.id}|${x.dateModifiedMs || 0}|${x.dur || 0};`;
    }
    for (let i = 0; i < srts.length; i++) h += srts[i].path + "|";
    return h;
  }

  async function scanDevice() {
    const b = getBridge();
    if (!b) return;
    setScanLoading(true);
    try {
      const nativeRes = await scanViaNativeMediaStore();
      if (nativeRes.ok) {
        items = nativeRes.items;
        srtFiles = nativeRes.srts;
        if (nativeRes.versions) lastMediaVersions = nativeRes.versions;
        buildIndexes();
        pruneOrphanedMeta();
        saveLibraryToDB(items, srtFiles, lastMediaVersions);
        render();
        return;
      }
      if (!prefs.allowShellFallback) return;

      const pruneExpr = '\\( -path "/sdcard/Android" -o -type d -name ".*" \\) -prune';
      const findCmd = `find /sdcard/ -maxdepth 5 ${pruneExpr} -o -type f \\( -name ".nomedia" -o -iname "*.srt" -o -iname "*.vtt" -o -iname "*.mp4" -o -iname "*.m4v" -o -iname "*.webm" -o -iname "*.mov" -o -iname "*.mkv" -o -iname "*.3gp" -o -iname "*.ts" -o -iname "*.avi" -o -iname "*.mp3" -o -iname "*.m4a" -o -iname "*.aac" -o -iname "*.wav" -o -iname "*.flac" -o -iname "*.ogg" -o -iname "*.opus" \\) -print 2>/dev/null | awk '/\\/\\.nomedia$/{b[substr($0,1,length($0)-8)]=1;next}{a[++n]=$0}END{for(i=1;i<=n;i++){ok=1;for(p in b)if(index(a[i],p)==1){ok=0;break}if(ok)print a[i]}}' | head -n 1200`;

      let paths = await scanViaShizuku(findCmd);
      if (!paths.length) paths = await scanViaTermuxFile(findCmd);

      const seen = new Set();
      const parsed = [];
      const parsedSrts = [];
      for (let i = 0; i < paths.length; i++) {
        const path = paths[i];
        if (seen.has(path)) continue;
        seen.add(path);
        const parts = path.split("/");
        const name = parts[parts.length - 1];
        const folder = parts.length >= 2 ? parts[parts.length - 2] : "Storage";
        const folderKey = parts.slice(0, -1).join("/") || "/";
        const ext = getExt(name);
        if (ext === "srt" || ext === "vtt") {
          parsedSrts.push({ path, name, folderKey, base: path.replace(SUB_RE, "").toLowerCase() });
          continue;
        }
        const type = AUDIO_EXT.has(ext) ? "audio" : "video";
        parsed.push(prepareItem({
          id: path, name, folder, folderKey, ext, type, sizeStr: "", url: toFileUrl(path)
        }));
      }
      parsed.sort((a, b2) => COLLATOR.compare(a.name, b2.name));
      items = parsed;
      srtFiles = parsedSrts;
      buildIndexes();
      pruneOrphanedMeta();
      saveLibraryToDB(items, srtFiles, lastMediaVersions);
      render();
    } catch {
    } finally {
      setScanLoading(false);
    }
  }

  function tryAutoResume() {
    if (currentItem || !lastState?.wasPlaying || !lastState?.id) return;
    if (Date.now() - (lastState.at || 0) > 4 * 3600 * 1000) return;
    const it = itemById.get(lastState.id);
    if (!it || isHiddenItem(it)) return;
    activeFolderKey = getFolderKey(it);
    render();
    const idx = currentQueue.findIndex((x) => x.id === it.id);
    playItem(idx >= 0 ? currentQueue[idx] : it, Math.max(0, idx), true);
  }

  let nativeAutoScanning = false;
  let lastAutoScanAt = 0;

  async function refreshActiveFolderSrts(b) {
    if (!activeFolderKey || activeFolderKey === "Picked") return false;
    const fresh = await scanSrtInFolders(b, [activeFolderKey]);
    const otherSrts = srtFiles.filter((s) => s.folderKey !== activeFolderKey);
    const nextSrts = [...otherSrts, ...fresh];
    if (computeLibSig([], srtFiles) !== computeLibSig([], nextSrts)) {
      srtFiles = nextSrts;
      buildIndexes();
      saveLibraryToDB(items, srtFiles, lastMediaVersions);
      return true;
    }
    return false;
  }

  async function autoScanNative(force = false) {
    const b = getBridge();
    if (!b || typeof b.queryMediaAsync !== "function") return;
    const now = Date.now();
    if (nativeAutoScanning || (!force && now - lastAutoScanAt < 3000)) return;
    nativeAutoScanning = true;
    lastAutoScanAt = now;

    if (!force && items.length > 0) {
      const ver = await getMediaVersions(b);
      if (ver && ver.video === lastMediaVersions.video && ver.audio === lastMediaVersions.audio) {
        const srtChanged = await refreshActiveFolderSrts(b);
        nativeAutoScanning = false;
        if (srtChanged) render();
        return;
      }
    }

    setScanLoading(true);
    try {
      const prevSig = computeLibSig(items, srtFiles);
      const res = await scanViaNativeMediaStore();
      if (!res.ok) return;
      const nextSig = computeLibSig(res.items, res.srts);
      if (res.versions) lastMediaVersions = res.versions;
      if (prevSig !== nextSig || !items.length) {
        items = res.items;
        srtFiles = res.srts;
        buildIndexes();
        pruneOrphanedMeta();
        saveLibraryToDB(items, srtFiles, lastMediaVersions);
        render();
      } else {
        saveLibraryToDB(items, srtFiles, lastMediaVersions);
      }
    } catch {
    } finally {
      nativeAutoScanning = false;
      setScanLoading(false);
    }
  }


  // Nuvio-Style Press-and-Hold Tab Scrubbing (rAF Underdamped Spring + Outer Capsule Swell + 8ms Haptics)
  let syncDockPillToActive = () => {};
  (() => {
    const nav = el("bottomTabs");
    const pill = el("dockPill");
    const tip = el("dockTooltip");
    if (!nav || !pill) return;

    const getBtns = () => Array.from(nav.querySelectorAll(".btab")).filter((b) => b.style.display !== "none" && b.offsetParent !== null);
    const spring = { x: 0, v: 0, target: 0, w: 52, raf: 0, ready: false };
    const STIFF = 0.18;
    const DAMP = 0.74;

    let holdTimer = null;
    let scrubbing = false;
    let downPtrId = null;
    let downX = 0;
    let lastCrossIdx = -1;
    let suppressClickUntil = 0;

    function getActiveBtn() {
      const btns = getBtns();
      return btns.find((b) => b.classList.contains("active")) || btns.find((b) => b.classList.contains("back-ready")) || btns[0];
    }

    function btnMetrics(btn) {
      const nRect = nav.getBoundingClientRect();
      const bRect = btn.getBoundingClientRect();
      return {
        left: bRect.left - nRect.left,
        center: bRect.left - nRect.left + bRect.width / 2,
        width: bRect.width
      };
    }

    function resetIconProximity() {
      getBtns().forEach((b) => {
        b.style.removeProperty("--prox");
        b.classList.remove("scrub-near");
      });
    }

    function applyIconProximity(pillCenterX) {
      const btns = getBtns();
      let nearestIdx = 0;
      let bestDist = Infinity;
      btns.forEach((b, idx) => {
        const m = btnMetrics(b);
        const dist = Math.abs(pillCenterX - m.center);
        if (dist < bestDist) {
          bestDist = dist;
          nearestIdx = idx;
        }
        const prox = Math.max(0, 1 - dist / Math.max(46, m.width * 1.15));
        b.style.setProperty("--prox", prox.toFixed(3));
        b.classList.toggle("scrub-near", prox > 0.35);
      });
      if (scrubbing && nearestIdx !== lastCrossIdx) {
        lastCrossIdx = nearestIdx;
        try { navigator.vibrate?.(8); } catch {}
        if (tip) {
          const lbl = btns[nearestIdx]?.getAttribute("aria-label") || btns[nearestIdx]?.title || "";
          tip.textContent = lbl;
        }
      }
      return nearestIdx;
    }

    function tickSpring() {
      const force = (spring.target - spring.x) * STIFF;
      spring.v = (spring.v + force) * DAMP;
      spring.x += spring.v;

      pill.style.transform = `translate3d(${spring.x.toFixed(2)}px, 0, 0)`;
      if (tip && scrubbing) {
        tip.style.transform = `translate3d(${(spring.x + spring.w / 2).toFixed(2)}px, 0, 0) translateX(-50%)`;
      }
      if (scrubbing) {
        applyIconProximity(spring.x + spring.w / 2);
      }

      if (Math.abs(spring.v) > 0.08 || Math.abs(spring.target - spring.x) > 0.12 || scrubbing) {
        spring.raf = requestAnimationFrame(tickSpring);
      } else {
        spring.x = spring.target;
        spring.v = 0;
        pill.style.transform = `translate3d(${spring.x.toFixed(2)}px, 0, 0)`;
        spring.raf = 0;
      }
    }

    function startSpring() {
      if (!spring.raf) spring.raf = requestAnimationFrame(tickSpring);
    }

    syncDockPillToActive = (animate) => {
      if (scrubbing) return;
      const act = getActiveBtn();
      if (!act) return;
      const m = btnMetrics(act);
      if (m.width <= 0) return;
      spring.w = m.width;
      pill.style.width = m.width + "px";
      spring.target = m.left;
      if (!animate || !spring.ready) {
        spring.x = m.left;
        spring.v = 0;
        spring.ready = true;
        pill.style.transform = `translate3d(${m.left.toFixed(2)}px, 0, 0)`;
        pill.classList.add("ready");
      } else {
        startSpring();
      }
    };

    function updateScrubTarget(clientX) {
      const nRect = nav.getBoundingClientRect();
      const pad = 6;
      const minX = pad;
      const maxX = Math.max(pad, nRect.width - spring.w - pad);
      const rawLeft = clientX - nRect.left - spring.w / 2;
      spring.target = Math.max(minX, Math.min(maxX, rawLeft));

      const pull = Math.max(-4, Math.min(4, ((clientX - downX) / Math.max(60, nRect.width)) * 8));
      nav.style.setProperty("--dock-shift-x", `${pull.toFixed(2)}px`);
      startSpring();
    }

    function beginScrub(clientX) {
      if (scrubbing) return;
      scrubbing = true;
      lastCrossIdx = -1;
      nav.classList.add("scrubbing");
      if (tip) tip.classList.add("show");
      try { if (downPtrId !== null) nav.setPointerCapture(downPtrId); } catch {}
      try { navigator.vibrate?.(8); } catch {}
      updateScrubTarget(clientX);
    }

    function endScrub(commit) {
      clearTimeout(holdTimer);
      holdTimer = null;
      if (!scrubbing) {
        downPtrId = null;
        return;
      }
      const nearestIdx = applyIconProximity(spring.target + spring.w / 2);
      const btns = getBtns();
      const targetBtn = btns[nearestIdx];

      scrubbing = false;
      nav.classList.remove("scrubbing");
      nav.style.setProperty("--dock-shift-x", "0px");
      if (tip) tip.classList.remove("show");
      resetIconProximity();
      suppressClickUntil = performance.now() + 260;

      if (targetBtn) {
        const m = btnMetrics(targetBtn);
        spring.target = m.left;
        startSpring();
        if (commit && typeof targetBtn.onclick === "function") {
          targetBtn.onclick();
        }
      }
      try { if (downPtrId !== null && nav.hasPointerCapture(downPtrId)) nav.releasePointerCapture(downPtrId); } catch {}
      downPtrId = null;
      setTimeout(() => syncDockPillToActive(true), 20);
    }

    nav.addEventListener("pointerdown", (e) => {
      if (e.button && e.button !== 0) return;
      const btn = e.target.closest(".btab");
      if (!btn || btn.style.display === "none") return;
      downPtrId = e.pointerId;
      downX = e.clientX;
      clearTimeout(holdTimer);
      holdTimer = setTimeout(() => beginScrub(downX), 130);
    });

    nav.addEventListener("pointermove", (e) => {
      if (downPtrId === null || e.pointerId !== downPtrId) return;
      if (!scrubbing && Math.abs(e.clientX - downX) > 10) {
        clearTimeout(holdTimer);
        beginScrub(e.clientX);
      }
      if (scrubbing) {
        e.preventDefault();
        updateScrubTarget(e.clientX);
      }
    });

    nav.addEventListener("pointerup", (e) => {
      if (downPtrId === null || e.pointerId !== downPtrId) return;
      if (scrubbing) {
        e.preventDefault();
        endScrub(true);
      } else {
        clearTimeout(holdTimer);
        downPtrId = null;
        requestAnimationFrame(() => syncDockPillToActive(true));
      }
    });

    nav.addEventListener("pointercancel", () => endScrub(false));

    nav.addEventListener("click", (e) => {
      if (performance.now() < suppressClickUntil) {
        e.preventDefault();
        e.stopPropagation();
      } else {
        requestAnimationFrame(() => syncDockPillToActive(true));
      }
    }, true);

    window.addEventListener("resize", () => syncDockPillToActive(false), { passive: true });
    requestAnimationFrame(() => syncDockPillToActive(false));
  })();

  // Boot: Instant cached UI + one-time localStorage -> IndexedDB migration
  syncTabs();
  syncPlayerUI();

  const legacyItems = loadJson(CACHE_KEY, null);
  const legacySrts = loadJson(SRT_KEY, null);
  if (Array.isArray(legacyItems) && legacyItems.length) {
    items = legacyItems.map(prepareItem);
    srtFiles = Array.isArray(legacySrts) ? legacySrts : [];
    buildIndexes();
    render();
    try { localStorage.removeItem(CACHE_KEY); localStorage.removeItem(SRT_KEY); } catch {}
    saveLibraryToDB(items, srtFiles, lastMediaVersions);
    Promise.all([loadPickedFromDB(), loadSmartThumbsFromDB()]).then(() => {
      buildIndexes();
      if (pickedItems.length || thumbMemCache.size) render();
      tryAutoResume();
      autoScanNative(true);
    });
  } else {
    Promise.all([loadLibraryFromDB(), loadPickedFromDB(), loadSmartThumbsFromDB()]).then(() => {
      buildIndexes();
      render();
      tryAutoResume();
      autoScanNative(true);
    });
  }
})();
