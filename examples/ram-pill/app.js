(function () {
  "use strict";

  const bridge = window.Android || window.MiniApp || null;
  const SETTINGS_KEY = "rampill_settings_v1";

  const PILL_H = 38;
  const CARD_W = 240;

  const TILE_KEYS = ["cpu", "therm", "net", "free", "temp", "batt", "fps", "ping"];
  const PILL_ORDER = ["ramPct", "ramGb", "fps", "cpu", "therm", "net", "ping", "temp", "batt"];

  const defaultSettings = {
    pollMs: 2000,
    snapToEdge: true,
    draggable: true,
    startCompact: true,
    borderless: false,
    pillMetrics: {
      ramPct: true,
      ramGb: true,
      temp: true,
      fps: false,
      cpu: false,
      therm: false,
      net: false,
      ping: false,
      batt: false
    },
    metrics: {
      cpu: true,
      therm: true,
      net: true,
      free: true,
      temp: true,
      batt: true,
      fps: false,
      ping: false,
      meta: true
    }
  };

  function getActivePillKeys() {
    const pm = settings.pillMetrics || defaultSettings.pillMetrics;
    const keys = PILL_ORDER.filter((k) => !!pm[k]);
    return keys.length > 0 ? keys : ["ramPct"];
  }

  function computePillWidth() {
    const keys = getActivePillKeys();
    const widths = {
      ramPct: 40,
      ramGb: 40,
      fps: 50,
      cpu: 54,
      therm: 34,
      net: 48,
      ping: 46,
      temp: 32,
      batt: 38
    };
    let total = settings.borderless ? 16 : 34; // dot + horizontal padding
    keys.forEach((k, idx) => {
      total += widths[k] || 42;
      if (idx > 0) total += 15; // separator + gaps
    });
    return Math.max(settings.borderless ? 58 : 76, Math.min(340, total));
  }

  function resizePillToFit() {
    if (!isOverlay || isExpanded || !bridge || typeof bridge.resizeOverlay !== "function") return;
    const estW = computePillWidth();
    try {
      bridge.resizeOverlay(estW, PILL_H);
    } catch (_) {}
  }

  function computeCardHeight() {
    const m = settings.metrics || defaultSettings.metrics;
    const tileCount = TILE_KEYS.filter((k) => !!m[k]).length;
    const rows = Math.ceil(tileCount / 3);
    // Generous estimate used before DOM measurement
    let h = 198;
    if (rows > 0) h += rows * 48 + (rows - 1) * 6;
    if (m.meta) h += 24;
    return h;
  }

  function resizeCardToFit() {
    if (!isOverlay || !isExpanded || !bridge || typeof bridge.resizeOverlay !== "function") return;
    const estH = computeCardHeight();
    try {
      bridge.resizeOverlay(CARD_W, estH);
    } catch (_) {}
    // Measure real rendered content height inside WebView so bottom buttons are never clipped
    requestAnimationFrame(() => {
      const card = $("ovCard");
      if (!card || !isOverlay || !isExpanded) return;
      const prevH = card.style.height;
      card.style.height = "auto";
      const realH = Math.ceil(card.scrollHeight) + 10;
      card.style.height = prevH;
      const finalH = Math.max(estH, realH);
      try {
        bridge.resizeOverlay(CARD_W, finalH);
      } catch (_) {}
    });
  }

  let settings = loadSettings();
  let isOverlay = false;
  let isExpanded = false;
  let pollTimer = null;
  let sessionStartMs = null;
  let pollingBusy = false;
  let history = [];
  let lastSample = null;
  let lastNet = null;
  let lastEventLabel = "none";

  const $ = (id) => document.getElementById(id);

  function loadSettings() {
    try {
      const raw = localStorage.getItem(SETTINGS_KEY);
      if (!raw) {
        return {
          ...defaultSettings,
          pillMetrics: { ...defaultSettings.pillMetrics },
          metrics: { ...defaultSettings.metrics }
        };
      }
      const parsed = JSON.parse(raw);
      return {
        ...defaultSettings,
        ...parsed,
        pillMetrics: { ...defaultSettings.pillMetrics, ...(parsed.pillMetrics || {}) },
        metrics: { ...defaultSettings.metrics, ...(parsed.metrics || {}) }
      };
    } catch (_) {
      return {
        ...defaultSettings,
        pillMetrics: { ...defaultSettings.pillMetrics },
        metrics: { ...defaultSettings.metrics }
      };
    }
  }

  function saveSettings() {
    try {
      localStorage.setItem(SETTINGS_KEY, JSON.stringify(settings));
    } catch (_) {}
  }

  function hasOverlayApi() {
    return !!(bridge && typeof bridge.showOverlay === "function");
  }

  function checkOverlayPermission() {
    if (!bridge || typeof bridge.hasOverlayPermission !== "function") return false;
    try {
      return !!bridge.hasOverlayPermission();
    } catch (_) {
      return false;
    }
  }

  function checkOverlayActive() {
    if (!bridge || typeof bridge.isOverlayActive !== "function") return isOverlay;
    try {
      return !!bridge.isOverlayActive();
    } catch (_) {
      return isOverlay;
    }
  }

  function checkShizukuReady() {
    if (!bridge) return false;
    try {
      const avail = typeof bridge.isShizukuAvailable === "function" ? bridge.isShizukuAvailable() : false;
      const perm = typeof bridge.isShizukuPermissionGranted === "function" ? bridge.isShizukuPermissionGranted() : false;
      return !!(avail && perm);
    } catch (_) {
      return false;
    }
  }

  function runShizukuCmd(cmd, timeoutMs) {
    if (!bridge) return Promise.reject(new Error("no_bridge"));
    if (typeof bridge.runShizukuAsync === "function") {
      return bridge.runShizukuAsync(cmd, timeoutMs || 4000).then((res) => {
        if (res && typeof res === "object") return String(res.output || res.stdout || "");
        return String(res || "");
      });
    }
    return new Promise((resolve, reject) => {
      if (typeof bridge.runShizuku !== "function") {
        reject(new Error("no_shizuku"));
        return;
      }
      const cbName = "__rampill_cb_" + Date.now() + "_" + Math.floor(Math.random() * 10000);
      const timer = setTimeout(() => {
        try { delete window[cbName]; } catch (_) {}
        reject(new Error("timeout"));
      }, timeoutMs || 4000);
      window[cbName] = (out) => {
        clearTimeout(timer);
        try { delete window[cbName]; } catch (_) {}
        resolve(String(out || ""));
      };
      try {
        bridge.runShizuku(cmd, cbName);
      } catch (err) {
        clearTimeout(timer);
        try { delete window[cbName]; } catch (_) {}
        reject(err);
      }
    });
  }

  function formatRate(bps) {
    if (bps === null || isNaN(bps) || bps < 0) return "—";
    if (bps >= 1048576) return (bps / 1048576).toFixed(1) + "M";
    return Math.round(bps / 1024) + "K";
  }

  function formatSession(ms) {
    const sec = Math.max(0, Math.floor(ms / 1000));
    const m = Math.floor(sec / 60);
    const s = sec % 60;
    return String(m).padStart(2, "0") + ":" + String(s).padStart(2, "0");
  }

  function parseMetrics(raw) {
    const out = {
      totalGb: null,
      availGb: null,
      usedGb: null,
      pct: null,
      tempC: null,
      battPct: null,
      cpuMhz: null,
      clustersText: null,
      thermC: null,
      netBps: null,
      fps: null,
      pingMs: null,
      source: "none"
    };

    const mTotal = raw.match(/MemTotal:\s+(\d+)\s+kB/);
    const mAvail = raw.match(/MemAvailable:\s+(\d+)\s+kB/);
    const mFree = raw.match(/MemFree:\s+(\d+)\s+kB/);
    if (mTotal) {
      const totalKb = parseInt(mTotal[1], 10);
      const availKb = mAvail ? parseInt(mAvail[1], 10) : (mFree ? parseInt(mFree[1], 10) : 0);
      const usedKb = Math.max(0, totalKb - availKb);
      out.totalGb = totalKb / 1048576;
      out.availGb = availKb / 1048576;
      out.usedGb = usedKb / 1048576;
      out.pct = totalKb > 0 ? Math.round((usedKb / totalKb) * 100) : 0;
      out.source = "Shizuku Live";
    }

    // Battery temp & %: sysfs first, dumpsys battery fallback (works on Honor MagicOS)
    const mTemp = raw.match(/TEMP=(\d+)/);
    const mDumpTemp = raw.match(/temperature:\s*(\d+)/i);
    if (mTemp) {
      const t = parseInt(mTemp[1], 10);
      out.tempC = t > 100 ? t / 10 : t;
    } else if (mDumpTemp) {
      const t = parseInt(mDumpTemp[1], 10);
      out.tempC = t > 100 ? t / 10 : t;
    }

    const mBatt = raw.match(/BATT=(\d+)/);
    const mDumpBatt = raw.match(/level:\s*(\d+)/i);
    if (mBatt) {
      out.battPct = parseInt(mBatt[1], 10);
    } else if (mDumpBatt) {
      out.battPct = parseInt(mDumpBatt[1], 10);
    }

    // CPU frequencies (kHz -> MHz) grouped into E / P min-max buckets
    const freqs = [];
    const cpuRe = /CPU=(\d+)/g;
    let cm;
    while ((cm = cpuRe.exec(raw)) !== null) {
      const mhz = Math.round(parseInt(cm[1], 10) / 1000);
      if (mhz > 50 && mhz < 6000) freqs.push(mhz);
    }
    if (freqs.length > 0) {
      const sorted = [...freqs].sort((a, b) => a - b);
      const low = sorted[0];
      const high = sorted[sorted.length - 1];
      out.cpuMhz = high;
      out.clustersText = freqs.length > 1 ? "E:" + low + " P:" + high + " MHz" : high + " MHz";
    }

    // SoC / CPU thermal zone
    const mTherm = raw.match(/THERM=(\d+)/);
    if (mTherm) {
      let tv = parseInt(mTherm[1], 10);
      if (tv > 1000) tv = tv / 1000;
      else if (tv > 150) tv = tv / 10;
      if (tv > 10 && tv < 120) out.thermC = tv;
    }

    // Network throughput from /proc/net/dev byte totals
    const mNet = raw.match(/NET=(\d+)/);
    if (mNet) {
      const bytes = parseInt(mNet[1], 10);
      const now = Date.now();
      if (lastNet && bytes >= lastNet.bytes) {
        const dt = (now - lastNet.ts) / 1000;
        if (dt > 0.25) out.netBps = (bytes - lastNet.bytes) / dt;
      }
      lastNet = { bytes, ts: now };
    }

    // Ping (ms)
    const mPing = raw.match(/PING=([\d.]+)/);
    if (mPing) {
      out.pingMs = Math.round(parseFloat(mPing[1]));
    }

    // FPS from SurfaceFlinger latency OR dumpsys gfxinfo framestats (both in ns)
    const mFpsBlock = raw.match(/FPS_START([\s\S]*?)FPS_END/);
    if (mFpsBlock) {
      const lines = mFpsBlock[1].trim().split(/\r?\n/);
      const present = [];
      for (let i = 0; i < lines.length; i++) {
        const line = lines[i].trim();
        if (!line) continue;
        if (line.indexOf(",") !== -1) {
          // gfxinfo framestats CSV: column 13 (or last col) is FRAME_COMPLETED in ns
          const cols = line.split(",");
          if (cols.length >= 14 && /^\d+$/.test(cols[0])) {
            const ts = Number(cols[13]);
            if (ts > 1e12 && ts < 9e18) present.push(ts);
          }
        } else {
          // SurfaceFlinger --latency whitespace cols: col 1 is actualPresentTime in ns
          const parts = line.split(/\s+/);
          if (parts.length >= 2) {
            const ts = Number(parts[1]);
            if (ts > 1e12 && ts < 9e18) present.push(ts);
          }
        }
      }
      if (present.length >= 2) {
        present.sort((a, b) => a - b);
        const latest = present[present.length - 1];
        const recent = present.filter((t) => latest - t <= 1200000000);
        if (recent.length >= 2) {
          const spanSec = (recent[recent.length - 1] - recent[0]) / 1e9;
          if (spanSec > 0.08) {
            out.fps = Math.min(240, Math.round((recent.length - 1) / spanSec));
          }
        } else {
          out.fps = 0;
        }
      }
    }

    return out;
  }

  function colorForPct(pct) {
    if (pct === null || isNaN(pct)) return "#6ea8fe";
    if (pct >= 85) return "#eb5757";
    if (pct >= 70) return "#f2c94c";
    return "#6fcf97";
  }

  function dotClassForPct(pct) {
    if (pct === null || isNaN(pct)) return "";
    if (pct >= 85) return "bad";
    if (pct >= 70) return "warn";
    return "live";
  }

  function parseBridgeJson(raw) {
    if (!raw) return null;
    if (typeof raw === "object") return raw;
    try {
      return JSON.parse(String(raw));
    } catch (_) {
      return null;
    }
  }

  function hasNativeMemApi() {
    return !!(bridge && typeof bridge.getMemoryInfo === "function");
  }

  function hasNativeBattApi() {
    return !!(bridge && typeof bridge.getBatteryInfo === "function");
  }

  function readNativeStats() {
    const out = {
      hasMem: false,
      hasBatt: false,
      totalGb: null,
      availGb: null,
      usedGb: null,
      pct: null,
      tempC: null,
      battPct: null
    };
    if (hasNativeMemApi()) {
      try {
        const mem = parseBridgeJson(bridge.getMemoryInfo());
        if (mem && Number(mem.totalBytes) > 0) {
          const totalB = Number(mem.totalBytes);
          const availB = Math.max(0, Number(mem.availBytes || 0));
          const usedB = Math.max(0, Number(mem.usedBytes != null ? mem.usedBytes : totalB - availB));
          const gb = 1073741824;
          out.hasMem = true;
          out.totalGb = totalB / gb;
          out.availGb = availB / gb;
          out.usedGb = usedB / gb;
          out.pct = mem.pct != null ? Math.round(Number(mem.pct)) : Math.round((usedB / totalB) * 100);
        }
      } catch (_) {}
    }
    if (hasNativeBattApi()) {
      try {
        const bat = parseBridgeJson(bridge.getBatteryInfo());
        if (bat) {
          out.hasBatt = true;
          if (bat.level != null && !isNaN(Number(bat.level))) out.battPct = Math.round(Number(bat.level));
          if (bat.tempC != null && !isNaN(Number(bat.tempC))) out.tempC = Number(bat.tempC);
        }
      } catch (_) {}
    }
    return out;
  }

  async function sampleOnce() {
    if (pollingBusy) return;
    pollingBusy = true;
    try {
      const m = settings.metrics || defaultSettings.metrics;
      const pm = settings.pillMetrics || defaultSettings.pillMetrics;
      const wantTemp = !!(m.temp || pm.temp);
      const wantBatt = !!(m.batt || pm.batt);
      const wantCpu = !!(m.cpu || m.meta || pm.cpu);
      const wantTherm = !!(m.therm || pm.therm);
      const wantNet = !!(m.net || pm.net);
      const wantPing = !!(m.ping || pm.ping);
      const wantFps = !!(m.fps || pm.fps);

      const native = readNativeStats();
      const shizReady = checkShizukuReady();
      const needShizMem = !native.hasMem;
      const needShizBatt = !native.hasBatt && (wantTemp || wantBatt);
      const needShizExtra = wantCpu || wantTherm || wantNet || wantPing || wantFps;

      // Start with native stats when available (zero Shizuku churn, works without Shizuku!)
      const sample = {
        totalGb: native.hasMem ? native.totalGb : null,
        availGb: native.hasMem ? native.availGb : null,
        usedGb: native.hasMem ? native.usedGb : null,
        pct: native.hasMem ? native.pct : null,
        tempC: native.hasBatt ? native.tempC : null,
        battPct: native.hasBatt ? native.battPct : null,
        cpuMhz: null,
        clustersText: null,
        thermC: null,
        netBps: null,
        fps: null,
        pingMs: null,
        source: native.hasMem ? "Native" : "none"
      };

      if (!shizReady) {
        if (native.hasMem) {
          lastSample = sample;
          history.push(sample.pct);
          if (history.length > 32) history.shift();
          renderMetrics(sample);
        } else {
          const devMem = navigator.deviceMemory || null;
          lastSample = {
            ...sample,
            totalGb: devMem,
            source: devMem ? "Shizuku needed" : "No Shizuku"
          };
          renderMetrics(lastSample);
        }
        updateDiagnostics();
        return;
      }

      const parts = [];
      if (needShizMem) parts.push("head -n 5 /proc/meminfo");
      if (needShizBatt) {
        parts.push("t=$(cat /sys/class/power_supply/battery/temp 2>/dev/null); [ -n \"$t\" ] && echo TEMP=$t");
        parts.push("b=$(cat /sys/class/power_supply/battery/capacity 2>/dev/null); [ -n \"$b\" ] && echo BATT=$b");
        parts.push("if [ -z \"$t\" ] || [ -z \"$b\" ]; then dumpsys battery 2>/dev/null | grep -E 'level:|temperature:'; fi");
      }
      if (wantCpu) {
        parts.push("for f in /sys/devices/system/cpu/cpu*/cpufreq/scaling_cur_freq; do c=$(cat \"$f\" 2>/dev/null); [ -n \"$c\" ] && echo CPU=$c; done");
      }
      if (wantTherm) {
        parts.push("th=''; for z in /sys/class/thermal/thermal_zone*; do ty=$(cat \"$z/type\" 2>/dev/null); case \"$ty\" in *soc*|*cpu*|*tsens*|*ap*) v=$(cat \"$z/temp\" 2>/dev/null); [ -n \"$v\" ] && [ \"$v\" -gt 1000 ] && th=$v && break;; esac; done; [ -n \"$th\" ] && echo THERM=$th");
      }
      if (wantNet) {
        parts.push("awk 'NR>2 && $1!=\"lo:\"{s+=$2+$10} END{print \"NET=\"s+0}' /proc/net/dev 2>/dev/null");
      }
      if (wantPing) {
        parts.push("p=$(ping -c 1 -W 1 1.1.1.1 2>/dev/null | sed -n 's/.*time=\\([0-9.]*\\).*/\\1/p' | head -n 1); [ -n \"$p\" ] && echo PING=$p");
      }
      if (wantFps) {
        parts.push(
          "echo FPS_START; " +
          "PKG=$(dumpsys activity activities 2>/dev/null | sed -n 's/.*topResumedActivity.* \\([^ /]*\\)\\/.*/\\1/p' | head -n 1); " +
          "[ -z \"$PKG\" ] && PKG=$(dumpsys window displays 2>/dev/null | sed -n 's/.*mCurrentFocus=.* \\([^ /]*\\)\\/.*/\\1/p' | head -n 1); " +
          "OUT=''; " +
          "if [ -n \"$PKG\" ]; then " +
          "L=$(dumpsys SurfaceFlinger --list 2>/dev/null | grep \"$PKG\" | grep -E 'SurfaceView|BLAST|VRI' | tail -n 1); " +
          "[ -n \"$L\" ] && OUT=$(dumpsys SurfaceFlinger --latency \"$L\" 2>/dev/null | awk 'NF>=3 && $2>1000000000000 && $2<9000000000000000000'); " +
          "if [ -z \"$OUT\" ]; then OUT=$(dumpsys gfxinfo \"$PKG\" framestats 2>/dev/null | sed -n '/---PROFILEDATA---/,/---PROFILEDATA---/p' | grep -E '^0,'); fi; " +
          "fi; " +
          "echo \"$OUT\"; " +
          "echo FPS_END"
        );
      }

      if (parts.length > 0 && (needShizMem || needShizBatt || needShizExtra)) {
        const raw = await runShizukuCmd(parts.join("; "), wantPing || wantFps ? 4500 : 3500);
        const shiz = parseMetrics(raw);
        if (needShizMem && shiz.pct !== null) {
          sample.totalGb = shiz.totalGb;
          sample.availGb = shiz.availGb;
          sample.usedGb = shiz.usedGb;
          sample.pct = shiz.pct;
        }
        if (needShizBatt) {
          if (shiz.tempC !== null) sample.tempC = shiz.tempC;
          if (shiz.battPct !== null) sample.battPct = shiz.battPct;
        }
        sample.cpuMhz = shiz.cpuMhz;
        sample.clustersText = shiz.clustersText;
        sample.thermC = shiz.thermC;
        sample.netBps = shiz.netBps;
        sample.fps = shiz.fps;
        sample.pingMs = shiz.pingMs;
        sample.source = native.hasMem ? "Native + Shizuku" : "Shizuku Live";
      }

      if (sample.pct !== null) {
        lastSample = sample;
        history.push(sample.pct);
        if (history.length > 32) history.shift();
        renderMetrics(sample);
      }
    } catch (_) {
      $("sourceBadge").textContent = "Read error";
    } finally {
      pollingBusy = false;
    }
  }

  function renderSparkline(canvas, data, strokeColor) {
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    const w = canvas.width;
    const h = canvas.height;
    ctx.clearRect(0, 0, w, h);

    // subtle horizontal guides
    ctx.strokeStyle = "rgba(255,255,255,0.06)";
    ctx.lineWidth = 1;
    [0.25, 0.5, 0.75].forEach((f) => {
      const y = h * f;
      ctx.beginPath();
      ctx.moveTo(0, y);
      ctx.lineTo(w, y);
      ctx.stroke();
    });

    if (!data || data.length < 2) return;

    const minV = Math.max(0, Math.min(...data) - 6);
    const maxV = Math.min(100, Math.max(...data) + 6);
    const span = Math.max(10, maxV - minV);
    const padX = 6;
    const padY = 6;
    const plotW = w - padX * 2;
    const plotH = h - padY * 2;

    const pts = data.map((v, i) => ({
      x: padX + (i / (data.length - 1)) * plotW,
      y: padY + (1 - (v - minV) / span) * plotH
    }));

    ctx.beginPath();
    ctx.moveTo(pts[0].x, pts[0].y);
    for (let i = 1; i < pts.length; i++) {
      const midX = (pts[i - 1].x + pts[i].x) / 2;
      const midY = (pts[i - 1].y + pts[i].y) / 2;
      ctx.quadraticCurveTo(pts[i - 1].x, pts[i - 1].y, midX, midY);
    }
    const last = pts[pts.length - 1];
    ctx.lineTo(last.x, last.y);

    ctx.strokeStyle = strokeColor;
    ctx.lineWidth = 2.5;
    ctx.lineCap = "round";
    ctx.lineJoin = "round";
    ctx.stroke();

    // soft area fill
    ctx.lineTo(last.x, h);
    ctx.lineTo(pts[0].x, h);
    ctx.closePath();
    const grad = ctx.createLinearGradient(0, 0, 0, h);
    grad.addColorStop(0, strokeColor + "38");
    grad.addColorStop(1, strokeColor + "00");
    ctx.fillStyle = grad;
    ctx.fill();
  }

  function renderMetrics(s) {
    if (!s) return;
    const color = colorForPct(s.pct);
    const dotCls = dotClassForPct(s.pct);

    const usedStr = s.usedGb !== null ? s.usedGb.toFixed(1) : "—";
    const totalStr = s.totalGb !== null ? s.totalGb.toFixed(1) : "—";
    const freeStr = s.availGb !== null ? s.availGb.toFixed(1) + " GB" : "—";
    const pctStr = s.pct !== null ? s.pct + "%" : "—%";
    const tempStr = s.tempC !== null ? s.tempC.toFixed(1) + "°C" : "—";
    const thermStr = s.thermC !== null ? Math.round(s.thermC) + "°C" : "—";
    const cpuStr = s.cpuMhz !== null ? s.cpuMhz + "MHz" : "—";
    const netStr = s.netBps !== null ? formatRate(s.netBps) + "/s" : "—";
    const battStr = s.battPct !== null ? s.battPct + "%" : "—";
    const now = new Date();
    const clockStr = String(now.getHours()).padStart(2, "0") + ":" + String(now.getMinutes()).padStart(2, "0");
    const sessStr = sessionStartMs ? formatSession(Date.now() - sessionStartMs) : "00:00";

    // Full app UI
    $("heroUsed").textContent = usedStr;
    $("heroTotal").textContent = "/ " + totalStr + " GB";
    $("heroPct").textContent = pctStr;
    $("heroPct").style.color = color;
    $("heroBar").style.width = (s.pct || 0) + "%";
    $("heroBar").style.backgroundColor = color;
    $("metaFree").textContent = freeStr;
    $("metaCpu").textContent = cpuStr;
    $("metaTherm").textContent = thermStr;
    $("metaNet").textContent = netStr;
    $("metaTemp").textContent = tempStr;
    $("metaBatt").textContent = battStr;
    $("metaFps").textContent = s.fps !== null ? String(s.fps) : "—";
    $("metaPing").textContent = s.pingMs !== null ? s.pingMs + "ms" : "—";
    $("metaClusters").textContent = s.clustersText
      ? s.clustersText.replace(" MHz", "").replace(/E:(\d+)\s+P:(\d+)/, "$1 / $2")
      : "—";
    $("sourceBadge").textContent = s.source;
    $("liveDot").className = "brand-dot " + dotCls;

    // Collapsed pill UI (dynamic user-selected items)
    $("ovDot").className = "ov-dot " + dotCls;
    const pillContainer = $("ovPillItems");
    if (pillContainer) {
      const pillValues = {
        ramPct: { text: pctStr, color: s.pct !== null ? color : "#f5f7fa", main: true },
        ramGb: { text: s.usedGb !== null ? s.usedGb.toFixed(1) + "G" : "—G" },
        fps: { text: s.fps !== null ? s.fps + " FPS" : "— FPS", color: s.fps !== null ? "#6ea8fe" : null, main: true },
        cpu: { text: s.cpuMhz !== null ? s.cpuMhz + "M" : "—M" },
        therm: { text: s.thermC !== null ? Math.round(s.thermC) + "°" : "—°" },
        net: { text: s.netBps !== null ? formatRate(s.netBps) : "—" },
        ping: { text: s.pingMs !== null ? s.pingMs + "ms" : "—ms" },
        temp: { text: s.tempC !== null ? Math.round(s.tempC) + "°" : "—°" },
        batt: { text: battStr }
      };
      const keys = getActivePillKeys();
      pillContainer.innerHTML = "";
      keys.forEach((k, idx) => {
        if (idx > 0) {
          const sep = document.createElement("span");
          sep.className = "ov-sep";
          pillContainer.appendChild(sep);
        }
        const info = pillValues[k];
        const sp = document.createElement("span");
        sp.className = (info.main ? "ov-main" : "ov-sub") + " num";
        sp.textContent = info.text;
        if (info.color) sp.style.color = info.color;
        pillContainer.appendChild(sp);
      });
    }

    // Expanded card UI
    $("ovCardDot").className = "ov-dot " + dotCls;
    $("ovCardPct").textContent = pctStr;
    $("ovCardPct").style.color = color;
    $("ovCardUsed").textContent = usedStr;
    $("ovCardTotal").textContent = "/ " + totalStr + " GB";
    $("ovCardBar").style.width = (s.pct || 0) + "%";
    $("ovCardBar").style.backgroundColor = color;
    $("ovCardCpu").textContent = s.cpuMhz !== null ? s.cpuMhz + "M" : "—";
    $("ovCardTherm").textContent = s.thermC !== null ? Math.round(s.thermC) + "°" : "—";
    $("ovCardNet").textContent = s.netBps !== null ? formatRate(s.netBps) : "—";
    $("ovCardFree").textContent = s.availGb !== null ? s.availGb.toFixed(1) + "G" : "—";
    $("ovCardTemp").textContent = s.tempC !== null ? s.tempC.toFixed(1) + "°" : "—";
    $("ovCardBatt").textContent = battStr;
    $("ovCardFps").textContent = s.fps !== null ? s.fps : "—";
    $("ovCardPing").textContent = s.pingMs !== null ? s.pingMs + "ms" : "—";
    $("ovClusters").textContent = s.clustersText || "CPU —";
    $("ovSession").textContent = sessStr + " · " + clockStr;

    renderSparkline($("heroSpark"), history, color);
    renderSparkline($("ovSpark"), history, color);
  }

  function startPolling() {
    if (pollTimer) clearInterval(pollTimer);
    pollTimer = setInterval(sampleOnce, settings.pollMs);
    const sec = Math.round(settings.pollMs / 1000) + "s";
    $("pollLabel").textContent = sec;
    $("btnOvPoll").textContent = "Poll: " + sec;
  }

  function syncSettingsUI() {
    document.querySelectorAll("#pollChips .seg").forEach((btn) => {
      btn.classList.toggle("active", parseInt(btn.dataset.ms, 10) === settings.pollMs);
    });
    const setToggle = (id, on) => {
      const el = $(id);
      if (!el) return;
      el.classList.toggle("active", !!on);
      el.setAttribute("aria-pressed", on ? "true" : "false");
    };
    setToggle("togSnap", settings.snapToEdge);
    setToggle("togDrag", settings.draggable);
    setToggle("togCompact", settings.startCompact);
    setToggle("togBorderless", settings.borderless);
    const ovPillEl = $("ovPill");
    if (ovPillEl) ovPillEl.classList.toggle("is-borderless", !!settings.borderless);
    $("btnOvDrag").textContent = "Drag: " + (settings.draggable ? "On" : "Off");

    const pm = settings.pillMetrics || defaultSettings.pillMetrics;
    document.querySelectorAll("#pillChips .mchip").forEach((btn) => {
      btn.classList.toggle("active", !!pm[btn.dataset.pill]);
    });

    const m = settings.metrics || defaultSettings.metrics;
    document.querySelectorAll("#metricChips .mchip").forEach((btn) => {
      btn.classList.toggle("active", !!m[btn.dataset.metric]);
    });
    let visibleTiles = 0;
    document.querySelectorAll("#ovStatsGrid .ov-stat").forEach((el) => {
      const show = !!m[el.dataset.metric];
      el.style.display = show ? "" : "none";
      if (show) visibleTiles++;
    });
    $("ovStatsGrid").style.display = visibleTiles > 0 ? "grid" : "none";
    $("ovMetaStrip").style.display = m.meta ? "flex" : "none";
  }

  function updateDiagnostics() {
    const apiOk = hasOverlayApi();
    const permOk = checkOverlayPermission();
    const shizOk = checkShizukuReady();
    const active = checkOverlayActive();

    $("apiBadge").textContent = apiOk ? "Ready" : "Update Runner";
    $("diagOverlay").textContent = apiOk ? "Available" : "Missing";
    $("diagPerm").textContent = permOk ? "Granted" : "Not granted";
    $("diagShizuku").textContent = shizOk ? "Connected" : "Off";
    $("diagActive").textContent = active ? "Active" : "No";
    $("diagEvent").textContent = lastEventLabel;

    const badge = $("permBadge");
    if (!apiOk) {
      badge.textContent = "Old Runner";
      badge.className = "status-pill missing";
    } else if (permOk) {
      badge.textContent = "Overlay Ready";
      badge.className = "status-pill ok";
    } else {
      badge.textContent = "Need Permission";
      badge.className = "status-pill missing";
    }

    const launchBtn = $("btnLaunchOverlay");
    if (active) {
      launchBtn.classList.add("active");
      $("launchLabel").textContent = "Hide Floating Pill";
    } else {
      launchBtn.classList.remove("active");
      $("launchLabel").textContent = "Launch Floating Pill";
    }
  }

  function applyOverlayMode(active) {
    isOverlay = !!active;
    document.documentElement.classList.toggle("is-overlay", isOverlay);
    document.body.classList.toggle("is-overlay", isOverlay);
    if (!isOverlay) {
      isExpanded = false;
      sessionStartMs = null;
      document.body.classList.remove("is-expanded");
    } else {
      if (!sessionStartMs) sessionStartMs = Date.now();
      document.body.classList.toggle("is-expanded", isExpanded);
    }
    const now = new Date();
    const hh = String(now.getHours()).padStart(2, "0");
    const mm = String(now.getMinutes()).padStart(2, "0");
    const ss = String(now.getSeconds()).padStart(2, "0");
    lastEventLabel = (isOverlay ? "on" : "off") + " " + hh + ":" + mm + ":" + ss;
    updateDiagnostics();
    if (lastSample) renderMetrics(lastSample);
  }

  function setExpanded(expand) {
    isExpanded = !!expand;
    document.body.classList.toggle("is-expanded", isExpanded);
    if (isExpanded) {
      resizeCardToFit();
      if (lastSample) setTimeout(() => renderMetrics(lastSample), 40);
    } else if (bridge && typeof bridge.resizeOverlay === "function" && isOverlay) {
      resizePillToFit();
      if (lastSample) renderMetrics(lastSample);
    }
  }

  function launchOrHideOverlay() {
    if (!hasOverlayApi()) {
      $("hintText").textContent = "Floating Overlay API is not in this Runner build yet. Install the latest build and try again.";
      return;
    }
    if (checkOverlayActive()) {
      try {
        bridge.hideOverlay();
      } catch (_) {}
      applyOverlayMode(false);
      return;
    }
    if (!checkOverlayPermission()) {
      $("hintText").textContent = "Enable 'Display over other apps' in Runner Settings first, then tap Launch Floating Pill again.";
      return;
    }

    isExpanded = !settings.startCompact;
    const config = {
      widthDp: isExpanded ? CARD_W : computePillWidth(),
      heightDp: isExpanded ? computeCardHeight() : PILL_H,
      x: 24,
      y: 180,
      draggable: settings.draggable,
      snapToEdge: settings.snapToEdge,
      transparent: true,
      touchable: true,
      focusable: false
    };

    try {
      const ok = bridge.showOverlay(JSON.stringify(config));
      if (ok !== false) {
        applyOverlayMode(true);
      } else {
        $("hintText").textContent = "Runner declined showOverlay(). Check overlay permission and keep-alive setting.";
      }
    } catch (err) {
      $("hintText").textContent = "Failed to open overlay: " + (err && err.message ? err.message : "unknown error");
    }
  }

  function bindEvents() {
    // Runner overlay mode events (support both CustomEvent & callback)
    window.addEventListener("miniapp-overlay-mode", (e) => {
      const active = !!(e && e.detail && e.detail.active);
      applyOverlayMode(active);
    });
    window.onOverlayModeChange = (info) => {
      const active = typeof info === "object" && info !== null ? !!info.active : !!info;
      applyOverlayMode(active);
    };

    // Main app controls
    $("btnLaunchOverlay").addEventListener("click", launchOrHideOverlay);
    $("btnRefreshNow").addEventListener("click", sampleOnce);

    // Poll interval chips
    document.querySelectorAll("#pollChips .seg").forEach((btn) => {
      btn.addEventListener("click", () => {
        settings.pollMs = parseInt(btn.dataset.ms, 10) || 2000;
        saveSettings();
        syncSettingsUI();
        startPolling();
      });
    });

    // Compact pill item chips (keep at least 1 selected)
    document.querySelectorAll("#pillChips .mchip").forEach((btn) => {
      btn.addEventListener("click", () => {
        const key = btn.dataset.pill;
        if (!key) return;
        const next = !settings.pillMetrics[key];
        if (!next && getActivePillKeys().length <= 1) return;
        settings.pillMetrics[key] = next;
        saveSettings();
        syncSettingsUI();
        if (lastSample) renderMetrics(lastSample);
        if (isOverlay && !isExpanded) resizePillToFit();
        sampleOnce();
      });
    });

    // Metric visibility chips
    document.querySelectorAll("#metricChips .mchip").forEach((btn) => {
      btn.addEventListener("click", () => {
        const key = btn.dataset.metric;
        if (!key) return;
        settings.metrics[key] = !settings.metrics[key];
        saveSettings();
        syncSettingsUI();
        if (isOverlay && isExpanded) {
          resizeCardToFit();
        }
        sampleOnce();
      });
    });

    // Toggles
    $("togSnap").addEventListener("click", () => {
      settings.snapToEdge = !settings.snapToEdge;
      saveSettings();
      syncSettingsUI();
    });
    $("togDrag").addEventListener("click", () => {
      settings.draggable = !settings.draggable;
      saveSettings();
      syncSettingsUI();
      if (bridge && typeof bridge.setOverlayDraggable === "function" && isOverlay) {
        try { bridge.setOverlayDraggable(settings.draggable); } catch (_) {}
      }
    });
    $("togCompact").addEventListener("click", () => {
      settings.startCompact = !settings.startCompact;
      saveSettings();
      syncSettingsUI();
    });
    $("togBorderless").addEventListener("click", () => {
      settings.borderless = !settings.borderless;
      saveSettings();
      syncSettingsUI();
      if (isOverlay && !isExpanded) resizePillToFit();
    });

    // Overlay pill & card controls
    $("ovPill").addEventListener("click", () => setExpanded(true));
    $("btnOvCollapse").addEventListener("click", (e) => {
      e.stopPropagation();
      setExpanded(false);
    });
    $("btnOvOpen").addEventListener("click", (e) => {
      e.stopPropagation();
      if (bridge && typeof bridge.restoreFromOverlay === "function") {
        try { bridge.restoreFromOverlay(); } catch (_) {}
      } else if (bridge && typeof bridge.hideOverlay === "function") {
        try { bridge.hideOverlay(); } catch (_) {}
      }
      applyOverlayMode(false);
    });
    $("btnOvClose").addEventListener("click", (e) => {
      e.stopPropagation();
      if (bridge && typeof bridge.hideOverlay === "function") {
        try { bridge.hideOverlay(); } catch (_) {}
      }
      applyOverlayMode(false);
    });
    $("btnOvPoll").addEventListener("click", (e) => {
      e.stopPropagation();
      const cycle = [1000, 2000, 5000];
      const next = cycle[(cycle.indexOf(settings.pollMs) + 1) % cycle.length];
      settings.pollMs = next;
      saveSettings();
      syncSettingsUI();
      startPolling();
    });
    $("btnOvDrag").addEventListener("click", (e) => {
      e.stopPropagation();
      settings.draggable = !settings.draggable;
      saveSettings();
      syncSettingsUI();
      if (bridge && typeof bridge.setOverlayDraggable === "function") {
        try { bridge.setOverlayDraggable(settings.draggable); } catch (_) {}
      }
    });

    document.addEventListener("visibilitychange", () => {
      if (!document.hidden) updateDiagnostics();
    });
  }

  function init() {
    syncSettingsUI();
    bindEvents();
    updateDiagnostics();
    if (checkOverlayActive()) {
      applyOverlayMode(true);
    }
    sampleOnce();
    startPolling();
  }

  init();
})();
