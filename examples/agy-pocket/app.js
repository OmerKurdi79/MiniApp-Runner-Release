(() => {
  "use strict";

  const bridge = window.Android || window.MiniApp || null;
  const VISIBLE_STEP = 20;
  const MAX_STORED_TEXT = 18000;
  const MAX_STORED_THOUGHT = 6000;
  const MAX_STORED_MSGS_PER_CHAT = 40;
  const MAX_STORED_CHATS = 30;
  const ATTACH_CHUNK_CHARS = 32000;

  const STORAGE_KEYS = {
    chats: "agy2_chats",
    activeId: "agy2_active_chat",
    settings: "agy2_settings",
    models: "agy2_models",
    quota: "agy2_quota",
    commands: "agy2_commands",
  };

  const DEFAULT_MODELS = [
    { id: "gemini-helium-high", label: "Gemini Helium (High)" },
    { id: "gemini-helium-xhigh", label: "Gemini Helium (XHigh)" },
    { id: "gemini-helium-medium", label: "Gemini Helium (Medium)" },
    { id: "gemini-helium-low", label: "Gemini Helium (Low)" },
    { id: "gemini-4-hydrogen-high", label: "Gemini Hydrogen (High)" },
    { id: "gemini-4-hydrogen-xhigh", label: "Gemini Hydrogen (XHigh)" },
    { id: "gemini-4-hydrogen-medium", label: "Gemini Hydrogen (Medium)" },
    { id: "gemini-4-hydrogen-low", label: "Gemini Hydrogen (Low)" },
  ];

  const LOCAL_SLASH_CMDS = [
    { cmd: "/resume", desc: "Browse and resume Termux AGY chats", local: true },
    { cmd: "/models", desc: "Switch model & reasoning effort", local: true },
    { cmd: "/quota", desc: "View 5h & weekly usage quota", local: true },
    { cmd: "/clear", desc: "Start a fresh chat thread", local: true },
    { cmd: "/compact", desc: "Compact conversation history", remote: true },
    { cmd: "/plan", desc: "Plan carefully before executing", remote: true },
    { cmd: "/goal", desc: "Run until goal is fully finished", remote: true },
    { cmd: "/usage", desc: "Show session usage and quota", remote: true },
  ];

  // --- State ---
  const state = {
    chats: [],
    activeChatId: null,
    termuxChats: [],
    termuxLoading: false,
    visibleCount: VISIBLE_STEP,
    settings: {
      model: "gemini-helium-medium",
      cwd: "/sdcard/Download",
    },
    models: DEFAULT_MODELS.slice(),
    quota: null,
    commands: LOCAL_SLASH_CMDS.slice(),
    daemonConnected: false,
    daemonStarting: false,
    daemonHost: "127.0.0.1",
    daemonPort: 0,
    daemonError: "",
    lastPingMs: null,
    activeTurn: null, // { reqId, chatId, msgIndex, startedAt, phase }
    queued: null,     // { prompt, attachments }
    attachments: [],  // [{ id, name, path?, dataUrl?, uploading? }]
    chatTab: "pocket",
    confirmDeleteKey: "",
    renameTarget: null, // { scope: "pocket"|"termux", id, title }
    loadingChatBuf: null, // { reqId, cid, title, steps, messages }
    pendingPingTs: 0,
    renderRaf: 0,
    elapsedTimer: 0,
    snackTimer: 0,
  };

  // --- DOM refs ---
  const $ = (id) => document.getElementById(id);
  const el = {
    topProgress: $("topProgress"),
    btnChats: $("btnChats"),
    btnRenameCurrent: $("btnRenameCurrent"),
    connDot: $("connDot"),
    headerTitle: $("headerTitle"),
    btnDaemonToggle: $("btnDaemonToggle"),
    daemonToggleText: $("daemonToggleText"),
    btnModels: $("btnModels"),
    modelPillText: $("modelPillText"),
    btnNewChat: $("btnNewChat"),
    btnMore: $("btnMore"),
    connBanner: $("connBanner"),
    connBannerTitle: $("connBannerTitle"),
    connBannerSub: $("connBannerSub"),
    btnReconnect: $("btnReconnect"),
    chatScroll: $("chatScroll"),
    earlierWrap: $("earlierWrap"),
    btnShowEarlier: $("btnShowEarlier"),
    emptyState: $("emptyState"),
    messages: $("messages"),
    btnJumpBottom: $("btnJumpBottom"),
    slashMenu: $("slashMenu"),
    queueStrip: $("queueStrip"),
    queueLabel: $("queueLabel"),
    queuePreview: $("queuePreview"),
    btnClearQueue: $("btnClearQueue"),
    attachStrip: $("attachStrip"),
    btnAttach: $("btnAttach"),
    btnShot: $("btnShot"),
    promptInput: $("promptInput"),
    btnSend: $("btnSend"),
    iconSend: $("iconSend"),
    iconStop: $("iconStop"),
    fileInput: $("fileInput"),
    sheetBackdrop: $("sheetBackdrop"),
    sheetChats: $("sheetChats"),
    chatTabs: $("chatTabs"),
    btnSyncTermux: $("btnSyncTermux"),
    btnSheetNew: $("btnSheetNew"),
    chatSearch: $("chatSearch"),
    chatList: $("chatList"),
    sheetModels: $("sheetModels"),
    btnRefreshModels: $("btnRefreshModels"),
    modelsBody: $("modelsBody"),
    sheetMore: $("sheetMore"),
    btnRefreshQuota: $("btnRefreshQuota"),
    quotaBody: $("quotaBody"),
    diagStatus: $("diagStatus"),
    diagEndpoint: $("diagEndpoint"),
    diagPing: $("diagPing"),
    diagErrRow: $("diagErrRow"),
    diagErr: $("diagErr"),
    btnDiagPing: $("btnDiagPing"),
    btnDiagStart: $("btnDiagStart"),
    btnDiagStop: $("btnDiagStop"),
    cwdInput: $("cwdInput"),
    btnSaveCwd: $("btnSaveCwd"),
    btnClearLocal: $("btnClearLocal"),
    dialogRename: $("dialogRename"),
    renameInput: $("renameInput"),
    btnRenameCancel: $("btnRenameCancel"),
    btnRenameSave: $("btnRenameSave"),
    snackbar: $("snackbar"),
    snackbarText: $("snackbarText"),
  };

  // --- Helpers ---
  function detectDir(str) {
    const s = String(str || "").replace(/<[^>]+>/g, "");
    const rtlRe = /[\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF\uFB50-\uFDFF\uFE70-\uFEFF]/;
    const ltrRe = /[A-Za-z]/;
    for (let i = 0; i < s.length; i++) {
      const ch = s[i];
      if (rtlRe.test(ch)) return "rtl";
      if (ltrRe.test(ch)) return "ltr";
    }
    return "auto";
  }

  function uid(prefix = "id") {
    return `${prefix}_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`;
  }

  function escapeHtml(str) {
    return String(str || "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function showSnack(msg, ms = 2200) {
    el.snackbarText.textContent = msg;
    el.snackbar.classList.remove("hidden");
    clearTimeout(state.snackTimer);
    state.snackTimer = setTimeout(() => {
      el.snackbar.classList.add("hidden");
    }, ms);
  }

  function safeParse(raw, fallback) {
    if (!raw) return fallback;
    try {
      return typeof raw === "string" ? JSON.parse(raw) : raw;
    } catch {
      return fallback;
    }
  }

  function isNearBottom() {
    const s = el.chatScroll;
    return s.scrollHeight - s.scrollTop - s.clientHeight < 120;
  }

  function scrollToBottom(force = false) {
    if (force || isNearBottom()) {
      requestAnimationFrame(() => {
        el.chatScroll.scrollTop = el.chatScroll.scrollHeight;
      });
    }
  }

  function formatDuration(sec) {
    const n = Math.max(0, Number(sec) || 0);
    if (n < 60) return `${n.toFixed(1)}s`;
    const m = Math.floor(n / 60);
    const s = Math.floor(n % 60);
    return `${m}m ${s}s`;
  }

  function formatTok(n) {
    const v = Number(n) || 0;
    if (v >= 1000) return `${(v / 1000).toFixed(1)}k`;
    return String(v);
  }

  function modelShortLabel(modelId) {
    const found = state.models.find((m) => m.id === modelId);
    const lbl = found ? found.label : modelId;
    const m = lbl.match(/(Helium|Hydrogen|Carbon|Argon|Neon|Flash|Pro)/i);
    if (m) return m[1];
    return lbl.split(" ")[0] || "Model";
  }

  // --- Slim Storage ---
  function loadState() {
    const savedSettings = safeParse(localStorage.getItem(STORAGE_KEYS.settings), null);
    if (savedSettings && typeof savedSettings === "object") {
      state.settings = { ...state.settings, ...savedSettings };
    }
    const savedChats = safeParse(localStorage.getItem(STORAGE_KEYS.chats), []);
    if (Array.isArray(savedChats)) {
      state.chats = savedChats;
    }
    const savedActive = localStorage.getItem(STORAGE_KEYS.activeId);
    if (savedActive && state.chats.some((c) => c.id === savedActive)) {
      state.activeChatId = savedActive;
    } else if (state.chats.length > 0) {
      state.activeChatId = state.chats[0].id;
    }
    const savedModels = safeParse(localStorage.getItem(STORAGE_KEYS.models), null);
    if (Array.isArray(savedModels) && savedModels.length > 0) {
      state.models = savedModels;
    }
    const savedQuota = safeParse(localStorage.getItem(STORAGE_KEYS.quota), null);
    if (savedQuota && Array.isArray(savedQuota.groups)) {
      state.quota = savedQuota;
    }
    const savedCmds = safeParse(localStorage.getItem(STORAGE_KEYS.commands), null);
    if (Array.isArray(savedCmds) && savedCmds.length > 0) {
      mergeCommands(savedCmds);
    }
  }

  function saveSettings() {
    try {
      localStorage.setItem(STORAGE_KEYS.settings, JSON.stringify(state.settings));
    } catch {}
  }

  function saveChats() {
    try {
      const slim = state.chats.slice(0, MAX_STORED_CHATS).map((c) => ({
        id: c.id,
        conversationId: c.conversationId || "",
        title: (c.title || "New Chat").slice(0, 80),
        pinned: Boolean(c.pinned),
        updatedAt: c.updatedAt || Date.now(),
        messages: (c.messages || []).slice(-MAX_STORED_MSGS_PER_CHAT).map((m) => {
          const out = {
            role: m.role,
            text: String(m.text || "").slice(-MAX_STORED_TEXT),
          };
          if (m.thoughts) out.thoughts = String(m.thoughts).slice(-MAX_STORED_THOUGHT);
          if (m.status) out.status = m.status;
          if (m.error) out.error = String(m.error).slice(0, 400);
          if (m.duration) out.duration = m.duration;
          if (m.usage) out.usage = m.usage;
          if (Array.isArray(m.tools) && m.tools.length) {
            out.tools = m.tools.slice(-12).map((t) => ({
              callId: t.callId || "",
              label: t.label || "",
              detail: String(t.detail || "").slice(0, 140),
              output: String(t.output || "").slice(0, 300),
              state: t.state || "DONE",
              duration: t.duration || null,
            }));
          }
          if (Array.isArray(m.attachments) && m.attachments.length) {
            out.attachments = m.attachments.slice(0, 4).map((a) => ({ name: a.name || "image" }));
          }
          return out;
        }),
      }));
      localStorage.setItem(STORAGE_KEYS.chats, JSON.stringify(slim));
      if (state.activeChatId) {
        localStorage.setItem(STORAGE_KEYS.activeId, state.activeChatId);
      }
    } catch {}
  }

  function mergeCommands(remoteList) {
    const map = new Map();
    for (const c of LOCAL_SLASH_CMDS) map.set(c.cmd.toLowerCase(), c);
    for (const c of remoteList) {
      if (c && c.cmd) {
        const key = String(c.cmd).toLowerCase();
        if (!map.has(key) || !map.get(key).local) {
          map.set(key, {
            cmd: c.cmd.startsWith("/") ? c.cmd : `/${c.cmd}`,
            desc: String(c.desc || "").slice(0, 140),
            remote: true,
          });
        }
      }
    }
    state.commands = Array.from(map.values());
  }

  // --- Chat Helpers ---
  function getActiveChat(createIfMissing = false) {
    let chat = state.chats.find((c) => c.id === state.activeChatId);
    if (!chat && createIfMissing) {
      chat = createChat("New Chat");
    }
    return chat || null;
  }

  function createChat(title = "New Chat", conversationId = "") {
    const chat = {
      id: uid("chat"),
      conversationId,
      title,
      pinned: false,
      updatedAt: Date.now(),
      messages: [],
    };
    state.chats.unshift(chat);
    state.activeChatId = chat.id;
    state.visibleCount = VISIBLE_STEP;
    saveChats();
    return chat;
  }

  function autoTitleFromPrompt(prompt) {
    const clean = String(prompt || "").replace(/\s+/g, " ").trim();
    return clean.length > 42 ? clean.slice(0, 42) + "..." : (clean || "New Chat");
  }

  // --- TermuxDaemonBridge (Single Persistent Transport) ---
  function hasDaemonBridge() {
    return Boolean(bridge && typeof bridge.termuxDaemonStart === "function" && typeof bridge.termuxDaemonSend === "function");
  }

  function syncDaemonStatusOnce() {
    if (!hasDaemonBridge()) {
      state.daemonConnected = false;
      state.daemonError = bridge ? "Update MiniApp Runner for TermuxDaemonBridge." : "Not running inside MiniApp Runner.";
      renderConnectionUI();
      return;
    }
    try {
      const st = safeParse(bridge.termuxDaemonStatus(), {});
      state.daemonConnected = Boolean(st.connected);
      state.daemonHost = st.host || "127.0.0.1";
      state.daemonPort = Number(st.port) || 0;
      state.daemonError = st.lastError || "";
      if (state.daemonConnected) {
        state.daemonStarting = false;
      }
    } catch (e) {
      state.daemonConnected = false;
      state.daemonError = String(e.message || e);
    }
    renderConnectionUI();
  }

  function startDaemon(userInitiated = false) {
    if (!hasDaemonBridge()) {
      if (userInitiated && bridge && typeof bridge.runTermuxAsync === "function") {
        showSnack("Older Runner detected — daemon bridge unavailable.");
      } else {
        showSnack("TermuxDaemonBridge not available.");
      }
      renderConnectionUI();
      return false;
    }
    state.daemonStarting = true;
    state.daemonError = "";
    renderConnectionUI();
    try {
      const res = safeParse(bridge.termuxDaemonStart(), {});
      if (res && res.ok === false) {
        state.daemonStarting = false;
        state.daemonError = res.error || "Failed to start daemon.";
        renderConnectionUI();
        return false;
      }
      if (userInitiated) showSnack("Waking Termux daemon...");
      return true;
    } catch (e) {
      state.daemonStarting = false;
      state.daemonError = String(e.message || e);
      renderConnectionUI();
      return false;
    }
  }

  function stopDaemon() {
    if (!hasDaemonBridge()) return;
    try {
      bridge.termuxDaemonStop();
    } catch {}
    state.daemonConnected = false;
    state.daemonStarting = false;
    endActiveTurnWithError("Daemon stopped by user.");
    renderConnectionUI();
    showSnack("Daemon stopped");
  }

  function sendDaemon(payload) {
    if (!hasDaemonBridge()) {
      showSnack("TermuxDaemonBridge unavailable.");
      return false;
    }
    try {
      const res = safeParse(bridge.termuxDaemonSend(JSON.stringify(payload)), {});
      if (res && res.ok === false) {
        state.daemonConnected = false;
        state.daemonError = res.error || "Socket send failed";
        renderConnectionUI();
        return false;
      }
      return true;
    } catch (e) {
      state.daemonConnected = false;
      state.daemonError = String(e.message || e);
      renderConnectionUI();
      return false;
    }
  }

  function sendPing() {
    if (!state.daemonConnected) {
      showSnack("Daemon not connected");
      return;
    }
    state.pendingPingTs = performance.now();
    sendDaemon({ type: "ping", id: uid("ping"), ts: Date.now() });
  }

  function renderConnectionUI() {
    const busy = Boolean(state.activeTurn);
    el.connDot.className = "conn-dot";
    if (busy) {
      el.connDot.classList.add("busy");
    } else if (state.daemonConnected) {
      el.connDot.classList.add("ok");
    } else if (state.daemonStarting) {
      el.connDot.classList.add("warn");
    } else {
      el.connDot.classList.add("err");
    }

    // Header Start / Stop daemon toggle pill
    if (el.btnDaemonToggle && el.daemonToggleText) {
      el.btnDaemonToggle.classList.remove("is-on", "is-off", "is-starting");
      if (state.daemonConnected) {
        el.btnDaemonToggle.classList.add("is-on");
        el.daemonToggleText.textContent = "Stop";
        el.btnDaemonToggle.title = "Stop Daemon & free RAM";
      } else if (state.daemonStarting) {
        el.btnDaemonToggle.classList.add("is-starting");
        el.daemonToggleText.textContent = "...";
        el.btnDaemonToggle.title = "Starting Daemon...";
      } else {
        el.btnDaemonToggle.classList.add("is-off");
        el.daemonToggleText.textContent = "Start";
        el.btnDaemonToggle.title = "Start Daemon";
      }
    }

    // Banner only when NOT connected and NOT currently starting cleanly on first boot
    if (state.daemonConnected) {
      el.connBanner.classList.add("hidden");
    } else if (state.daemonStarting) {
      el.connBanner.classList.remove("hidden", "err");
      el.connBannerTitle.textContent = "Connecting to Termux...";
      el.connBannerSub.textContent = "Starting persistent loopback socket.";
      el.btnReconnect.textContent = "Wake";
    } else {
      el.connBanner.classList.remove("hidden");
      el.connBanner.classList.add("err");
      el.connBannerTitle.textContent = "Termux Daemon disconnected";
      el.connBannerSub.textContent = state.daemonError || "If Android froze Termux, tap Reconnect.";
      el.btnReconnect.textContent = "Reconnect";
    }

    // Diagnostics sheet fields
    el.diagStatus.textContent = state.daemonConnected
      ? "Connected"
      : (state.daemonStarting ? "Starting..." : "Disconnected");
    el.diagStatus.style.color = state.daemonConnected ? "var(--sage)" : (state.daemonStarting ? "var(--amber)" : "var(--danger)");
    el.diagEndpoint.textContent = `${state.daemonHost}:${state.daemonPort || "-"}`;
    el.diagPing.textContent = state.lastPingMs !== null ? `${state.lastPingMs.toFixed(1)} ms` : "-";
    if (state.daemonError) {
      el.diagErrRow.classList.remove("hidden");
      el.diagErr.textContent = state.daemonError;
    } else {
      el.diagErrRow.classList.add("hidden");
    }

    // Send/Stop button toggle
    if (busy) {
      el.btnSend.classList.add("stop");
      el.iconSend.classList.add("hidden");
      el.iconStop.classList.remove("hidden");
      el.btnSend.title = "Stop";
      el.topProgress.classList.add("active");
    } else {
      el.btnSend.classList.remove("stop");
      el.iconSend.classList.remove("hidden");
      el.iconStop.classList.add("hidden");
      el.btnSend.title = "Send";
      el.topProgress.classList.remove("active");
    }
  }

  // --- Daemon Event Router ---
  window.addEventListener("termux_daemon_event", (ev) => {
    const raw = ev && ev.detail ? ev.detail : null;
    const msg = safeParse(raw, null);
    if (!msg || typeof msg !== "object") return;
    handleDaemonEvent(msg);
  });

  function handleDaemonEvent(msg) {
    const t = msg.type || "";

    // Connection lifecycle events
    if (t === "ready" || t === "connected") {
      state.daemonConnected = true;
      state.daemonStarting = false;
      state.daemonError = "";
      if (msg.port) state.daemonPort = Number(msg.port);
      renderConnectionUI();
      sendDaemon({ type: "agy_commands", id: uid("cmd") });
      return;
    }
    if (t === "disconnected" || t === "exit" || t === "bye") {
      // Ignore individual exec job exits
      if (t === "exit" && msg.id) return;
      state.daemonConnected = false;
      state.daemonStarting = false;
      if (t !== "bye") {
        state.daemonError = msg.message || "Connection closed.";
      }
      if (state.activeTurn) {
        endActiveTurnWithError("Termux daemon disconnected mid-turn.");
      }
      renderConnectionUI();
      return;
    }
    if (t === "pong") {
      if (state.pendingPingTs) {
        state.lastPingMs = Math.max(0.1, performance.now() - state.pendingPingTs);
        state.pendingPingTs = 0;
        showSnack(`Ping: ${state.lastPingMs.toFixed(1)} ms`);
      }
      renderConnectionUI();
      return;
    }
    if (t === "error" && !msg.id) {
      state.daemonError = msg.message || "Daemon error";
      renderConnectionUI();
      return;
    }

    // AGY events
    if (t === "agy_ack") {
      const m = getActiveTurnMessage(msg.id);
      if (m) {
        m.phase = msg.phase || "Starting...";
        scheduleRenderActiveTurn();
      }
      return;
    }
    if (t === "agy_phase") {
      const m = getActiveTurnMessage(msg.id);
      if (m) {
        m.phase = msg.phase || "Thinking...";
        if (msg.conversationId) {
          const chat = getChatById(state.activeTurn.chatId);
          if (chat) {
            chat.conversationId = msg.conversationId;
            saveChats();
          }
        }
        scheduleRenderActiveTurn();
      }
      return;
    }
    if (t === "agy_thought") {
      const m = getActiveTurnMessage(msg.id);
      if (m && msg.delta) {
        m.thoughts = (m.thoughts || "") + msg.delta;
        m.phase = "Reasoning...";
        scheduleRenderActiveTurn();
      }
      return;
    }
    if (t === "agy_text") {
      const m = getActiveTurnMessage(msg.id);
      if (m && msg.delta) {
        m.text = (m.text || "") + msg.delta;
        m.phase = "Writing...";
        scheduleRenderActiveTurn();
      }
      return;
    }
    if (t === "agy_steps") {
      const m = getActiveTurnMessage(msg.id);
      if (m && Array.isArray(msg.steps)) {
        m.steps = msg.steps;
        scheduleRenderActiveTurn();
      }
      return;
    }
    if (t === "agy_tool") {
      const m = getActiveTurnMessage(msg.id);
      if (m) {
        if (!Array.isArray(m.tools)) m.tools = [];
        const callId = msg.callId || "";
        let existing = callId ? m.tools.find((x) => x.callId === callId) : null;
        if (existing) {
          if (msg.detail) existing.detail = msg.detail;
          if (msg.output) existing.output = msg.output;
          if (msg.state) existing.state = msg.state;
          if (msg.duration != null) existing.duration = msg.duration;
        } else {
          m.tools.push({
            callId,
            label: msg.label || msg.name || "tool",
            detail: msg.detail || "",
            output: msg.output || "",
            state: msg.state || "ACTIVE",
            duration: msg.duration || null,
          });
        }
        m.phase = `Running ${msg.label || "tool"}...`;
        scheduleRenderActiveTurn();
      }
      return;
    }
    if (t === "agy_usage") {
      const m = getActiveTurnMessage(msg.id);
      if (m && msg.used) {
        m.usage = { ...(m.usage || {}), total: Number(msg.used) };
        scheduleRenderActiveTurn();
      }
      return;
    }
    if (t === "agy_done") {
      const m = getActiveTurnMessage(msg.id);
      if (m) {
        m.status = msg.status || "done";
        m.phase = msg.status === "stopped" ? "Stopped" : "Done";
        m.duration = msg.duration || m.duration || 0;
        if (msg.usage && Object.keys(msg.usage).length) {
          m.usage = msg.usage;
        }
        const chat = getChatById(state.activeTurn.chatId);
        if (chat) {
          if (msg.conversationId) chat.conversationId = msg.conversationId;
          chat.updatedAt = Date.now();
        }
      }
      finishActiveTurn();
      return;
    }
    if (t === "agy_error") {
      const m = getActiveTurnMessage(msg.id);
      if (m) {
        m.status = "error";
        m.phase = "Error";
        m.error = msg.message || "Request failed";
        m.duration = msg.duration || 0;
        const chat = getChatById(state.activeTurn.chatId);
        if (chat && msg.conversationId) chat.conversationId = msg.conversationId;
      }
      finishActiveTurn();
      return;
    }

    // Metadata / list / sheet events
    if (t === "agy_commands" && Array.isArray(msg.commands) && msg.commands.length) {
      mergeCommands(msg.commands);
      try {
        localStorage.setItem(STORAGE_KEYS.commands, JSON.stringify(state.commands.filter((c) => c.remote)));
      } catch {}
      return;
    }
    if (t === "agy_chats") {
      state.termuxLoading = false;
      if (msg.ok && Array.isArray(msg.chats)) {
        state.termuxChats = msg.chats;
      } else {
        showSnack(msg.error || "Could not load Termux chats");
      }
      if (!el.sheetChats.classList.contains("hidden") && state.chatTab === "termux") {
        renderChatList();
      }
      return;
    }
    if (t === "agy_chat_meta") {
      state.loadingChatBuf = {
        reqId: msg.id,
        cid: msg.conversationId,
        title: msg.title || msg.conversationId.slice(0, 8),
        steps: msg.steps || 0,
        messages: [],
      };
      return;
    }
    if (t === "agy_chat_chunk") {
      if (state.loadingChatBuf && state.loadingChatBuf.cid === msg.conversationId && Array.isArray(msg.messages)) {
        state.loadingChatBuf.messages.push(...msg.messages);
      }
      return;
    }
    if (t === "agy_chat_done") {
      if (!msg.ok) {
        state.loadingChatBuf = null;
        showSnack(msg.error || "Failed to load chat");
        return;
      }
      const buf = state.loadingChatBuf;
      state.loadingChatBuf = null;
      if (buf && buf.cid === msg.conversationId) {
        let chat = state.chats.find((c) => c.conversationId === buf.cid);
        if (!chat) {
          chat = createChat(buf.title, buf.cid);
        } else {
          chat.title = buf.title || chat.title;
          state.activeChatId = chat.id;
        }
        chat.messages = buf.messages;
        chat.updatedAt = Date.now();
        state.visibleCount = VISIBLE_STEP;
        saveChats();
        closeAllSheets();
        renderAllMessages();
        scrollToBottom(true);
        showSnack(`Synced "${chat.title}"`);
      }
      return;
    }
    if (t === "agy_rename_ok") {
      if (msg.ok) {
        const tc = state.termuxChats.find((c) => c.id === msg.conversationId);
        if (tc) tc.title = msg.title;
        if (!el.sheetChats.classList.contains("hidden") && state.chatTab === "termux") renderChatList();
        showSnack("Renamed in Termux");
      } else {
        showSnack(msg.error || "Rename failed");
      }
      return;
    }
    if (t === "agy_delete_ok") {
      if (msg.ok) {
        state.termuxChats = state.termuxChats.filter((c) => c.id !== msg.conversationId);
        if (!el.sheetChats.classList.contains("hidden") && state.chatTab === "termux") renderChatList();
        showSnack("Deleted from Termux");
      } else {
        showSnack(msg.error || "Delete failed");
      }
      return;
    }
    if (t === "agy_models") {
      if (msg.ok && Array.isArray(msg.models) && msg.models.length) {
        state.models = msg.models;
        try {
          localStorage.setItem(STORAGE_KEYS.models, JSON.stringify(state.models));
        } catch {}
        renderModelsSheet();
        el.modelPillText.textContent = modelShortLabel(state.settings.model);
        showSnack("Models refreshed");
      } else {
        showSnack(msg.error || "Failed to refresh models");
      }
      return;
    }
    if (t === "agy_quota") {
      if (msg.ok && Array.isArray(msg.groups)) {
        state.quota = { groups: msg.groups, description: msg.description || "", updatedAt: Date.now() };
        try {
          localStorage.setItem(STORAGE_KEYS.quota, JSON.stringify(state.quota));
        } catch {}
        renderQuotaSheet();
        showSnack("Quota updated");
      } else {
        el.quotaBody.innerHTML = `<div class="muted-note">${escapeHtml(msg.error || "Could not load quota.")}</div>`;
      }
      return;
    }
    if (t === "agy_screenshot") {
      if (msg.ok && msg.path) {
        state.attachments.push({ id: uid("att"), name: msg.name || "screenshot.png", path: msg.path, uploading: false });
        renderAttachments();
        showSnack(`Attached ${msg.name || "screenshot"}`);
      } else {
        showSnack(msg.error || "No screenshot found");
      }
      return;
    }
    if (t === "agy_attach_ok") {
      const att = state.attachments.find((a) => a.uploadId === msg.uploadId);
      if (!msg.ok) {
        if (att) {
          att.uploading = false;
          att.error = msg.error || "Upload failed";
          renderAttachments();
        }
        showSnack(msg.error || "Image upload failed");
      } else if (msg.done && att) {
        att.uploading = false;
        att.path = msg.path;
        renderAttachments();
      }
    }
  }

  function getChatById(id) {
    return state.chats.find((c) => c.id === id) || null;
  }

  function getActiveTurnMessage(reqId) {
    if (!state.activeTurn) return null;
    if (reqId && state.activeTurn.reqId !== reqId) return null;
    const chat = getChatById(state.activeTurn.chatId);
    if (!chat) return null;
    return chat.messages[state.activeTurn.msgIndex] || null;
  }

  function startElapsedTimer() {
    stopElapsedTimer();
    state.elapsedTimer = setInterval(() => {
      if (!state.activeTurn) {
        stopElapsedTimer();
        return;
      }
      const elp = document.querySelector(".asst-card.streaming .elapsed-pill");
      if (elp) {
        elp.textContent = formatDuration((Date.now() - state.activeTurn.startedAt) / 1000);
      }
    }, 200);
  }

  function stopElapsedTimer() {
    if (state.elapsedTimer) {
      clearInterval(state.elapsedTimer);
      state.elapsedTimer = 0;
    }
  }

  function endActiveTurnWithError(errText) {
    if (!state.activeTurn) return;
    const m = getActiveTurnMessage();
    if (m) {
      m.status = "error";
      m.phase = "Error";
      m.error = errText;
      m.duration = Math.round(((Date.now() - state.activeTurn.startedAt) / 1000) * 10) / 10;
    }
    finishActiveTurn();
  }

  function finishActiveTurn() {
    stopElapsedTimer();
    const finishedTurn = state.activeTurn;
    state.activeTurn = null;
    saveChats();
    renderConnectionUI();
    if (finishedTurn && finishedTurn.chatId === state.activeChatId) {
      renderAllMessages();
      scrollToBottom(false);
    }
    // Auto-dispatch queued prompt if present
    if (state.queued && state.daemonConnected) {
      const next = state.queued;
      state.queued = null;
      renderQueue();
      sendPromptNow(next.prompt, next.attachments || []);
    }
  }

  function scheduleRenderActiveTurn() {
    if (state.renderRaf) return;
    state.renderRaf = requestAnimationFrame(() => {
      state.renderRaf = 0;
      if (!state.activeTurn || state.activeTurn.chatId !== state.activeChatId) return;
      const chat = getActiveChat();
      if (!chat) return;
      const msg = chat.messages[state.activeTurn.msgIndex];
      if (!msg) return;
      const card = document.getElementById(`asst-card-${state.activeTurn.msgIndex}`);
      if (card) {
        const thoughtOpen = card.querySelector(".thought-box")?.classList.contains("open") || false;
        const openTools = new Set(
          Array.from(card.querySelectorAll(".tool-chip.open")).map((n) => n.dataset.toolIdx)
        );
        updateAssistantCardEl(card, msg, state.activeTurn.msgIndex, true, thoughtOpen, openTools);
        scrollToBottom(false);
      } else {
        renderAllMessages();
      }
    });
  }

  // --- Send / Stop / Retry / Queue ---
  function handleSendOrStop() {
    if (state.activeTurn) {
      sendDaemon({ type: "agy_stop", id: state.activeTurn.reqId });
      showSnack("Stopping...");
      return;
    }
    const raw = el.promptInput.value.trim();
    if (!raw && state.attachments.length === 0) return;

    // Local slash commands
    if (raw === "/resume") {
      el.promptInput.value = "";
      autoResizeInput();
      hideSlashMenu();
      openChatsSheet("termux");
      return;
    }
    if (raw === "/models") {
      el.promptInput.value = "";
      autoResizeInput();
      hideSlashMenu();
      openModelsSheet();
      return;
    }
    if (raw === "/quota") {
      el.promptInput.value = "";
      autoResizeInput();
      hideSlashMenu();
      openMoreSheet(true);
      return;
    }
    if (raw === "/clear") {
      el.promptInput.value = "";
      autoResizeInput();
      hideSlashMenu();
      createChat("New Chat");
      renderAllMessages();
      showSnack("Started new chat");
      return;
    }

    if (state.attachments.some((a) => a.uploading)) {
      showSnack("Wait for image upload...");
      return;
    }

    const readyAtts = state.attachments.filter((a) => a.path).map((a) => ({ name: a.name, path: a.path }));
    el.promptInput.value = "";
    autoResizeInput();
    hideSlashMenu();
    state.attachments = [];
    renderAttachments();

    if (state.activeTurn) {
      state.queued = { prompt: raw, attachments: readyAtts };
      renderQueue();
      showSnack("Queued for next turn");
      return;
    }
    sendPromptNow(raw, readyAtts);
  }

  function sendPromptNow(prompt, atts) {
    if (!state.daemonConnected) {
      startDaemon(true);
      showSnack("Waking daemon — try again in a second.");
      return;
    }
    const chat = getActiveChat(true);
    if (chat.messages.length === 0 && chat.title === "New Chat") {
      chat.title = autoTitleFromPrompt(prompt || (atts[0] && atts[0].name) || "Image");
    }
    chat.updatedAt = Date.now();
    chat.messages.push({
      role: "user",
      text: prompt || "(image)",
      attachments: atts.map((a) => ({ name: a.name, path: a.path })),
    });
    const asstMsg = {
      role: "assistant",
      text: "",
      thoughts: "",
      tools: [],
      steps: [],
      status: "running",
      phase: "Starting...",
      duration: 0,
      usage: null,
      error: "",
    };
    const msgIndex = chat.messages.push(asstMsg) - 1;
    const reqId = uid("agy");
    state.activeTurn = {
      reqId,
      chatId: chat.id,
      msgIndex,
      startedAt: Date.now(),
    };
    saveChats();
    renderAllMessages();
    renderConnectionUI();
    scrollToBottom(true);
    startElapsedTimer();

    const payload = {
      type: "agy_send",
      id: reqId,
      prompt: prompt || "Inspect the attached image(s).",
      conversationId: chat.conversationId || "",
      model: state.settings.model,
      cwd: state.settings.cwd,
      attachmentPaths: atts.map((a) => a.path).filter(Boolean),
    };
    if (!sendDaemon(payload)) {
      endActiveTurnWithError("Failed to send message over daemon socket.");
    }
  }

  function retryMessage(msgIndex) {
    if (state.activeTurn) return;
    const chat = getActiveChat();
    if (!chat) return;
    // Find the preceding user message
    let userIdx = msgIndex - 1;
    while (userIdx >= 0 && chat.messages[userIdx].role !== "user") userIdx--;
    if (userIdx < 0) return;
    const userMsg = chat.messages[userIdx];
    // Trim failed assistant turn
    if (chat.messages[msgIndex] && chat.messages[msgIndex].role === "assistant") {
      chat.messages.splice(msgIndex, 1);
    }
    sendPromptNow(userMsg.text, userMsg.attachments || []);
  }

  // --- Safe Markdown Renderer ---
  function renderMarkdown(raw) {
    const src = String(raw || "");
    if (!src) return "";
    const codeBlocks = [];
    let text = src.replace(/```([\w+-]*)\n?([\s\S]*?)```/g, (_, lang, code) => {
      const idx = codeBlocks.length;
      codeBlocks.push({ lang: lang || "code", code: code.replace(/\n$/, "") });
      return `\u0000CODE_${idx}\u0000`;
    });

    text = escapeHtml(text);

    // Inline code
    text = text.replace(/`([^`\n]+)`/g, '<code class="inline">$1</code>');
    // Links
    text = text.replace(/\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/g, '<a href="$2" target="_blank" rel="noopener noreferrer">$1</a>');
    // Bold / Italic
    text = text.replace(/\*\*([^*\n]+)\*\*/g, "<strong>$1</strong>");
    text = text.replace(/\*([^*\n]+)\*/g, "<em>$1</em>");

    const lines = text.split("\n");
    const out = [];
    let inUl = false;
    let inOl = false;

    const closeLists = () => {
      if (inUl) { out.push("</ul>"); inUl = false; }
      if (inOl) { out.push("</ol>"); inOl = false; }
    };

    for (const ln of lines) {
      const trimmed = ln.trim();
      if (!trimmed) {
        closeLists();
        continue;
      }
      const codePh = trimmed.match(/^\u0000CODE_(\d+)\u0000$/);
      if (codePh) {
        closeLists();
        const blk = codeBlocks[Number(codePh[1])];
        out.push(
          `<div class="code-wrap"><div class="code-head"><span>${escapeHtml(blk.lang)}</span><button class="copy-code-btn" data-code-idx="${codePh[1]}">Copy</button></div><pre><code>${escapeHtml(blk.code)}</code></pre></div>`
        );
        continue;
      }
      const hMatch = trimmed.match(/^(#{1,4})\s+(.+)$/);
      if (hMatch) {
        closeLists();
        const lvl = hMatch[1].length;
        const d = detectDir(hMatch[2]);
        out.push(`<h${lvl} dir="${d}">${hMatch[2]}</h${lvl}>`);
        continue;
      }
      if (trimmed.startsWith("&gt; ")) {
        closeLists();
        const bq = trimmed.slice(5);
        out.push(`<blockquote dir="${detectDir(bq)}">${bq}</blockquote>`);
        continue;
      }
      const ulMatch = trimmed.match(/^[-*]\s+(.+)$/);
      if (ulMatch) {
        if (inOl) { out.push("</ol>"); inOl = false; }
        if (!inUl) { out.push(`<ul dir="${detectDir(ulMatch[1])}">`); inUl = true; }
        out.push(`<li dir="${detectDir(ulMatch[1])}">${ulMatch[1]}</li>`);
        continue;
      }
      const olMatch = trimmed.match(/^\d+\.\s+(.+)$/);
      if (olMatch) {
        if (inUl) { out.push("</ul>"); inUl = false; }
        if (!inOl) { out.push(`<ol dir="${detectDir(olMatch[1])}">`); inOl = true; }
        out.push(`<li dir="${detectDir(olMatch[1])}">${olMatch[1]}</li>`);
        continue;
      }
      closeLists();
      out.push(`<p dir="${detectDir(ln)}">${ln}</p>`);
    }
    closeLists();

    // Restore any inline code-block placeholders that stayed inside paragraphs
    let html = out.join("\n").replace(/\u0000CODE_(\d+)\u0000/g, (_, idx) => {
      const blk = codeBlocks[Number(idx)];
      return `<div class="code-wrap"><div class="code-head"><span>${escapeHtml(blk.lang)}</span><button class="copy-code-btn" data-code-idx="${idx}">Copy</button></div><pre><code>${escapeHtml(blk.code)}</code></pre></div>`;
    });

    // Attach raw code lookup lazily via dataset map on render container
    renderMarkdown._lastCodes = codeBlocks;
    return html;
  }

  // --- Rendering Messages ---
  function updateAssistantCardEl(card, msg, idx, isStreaming, thoughtOpen = false, openTools = new Set()) {
    card.className = `asst-card${isStreaming ? " streaming" : ""}`;
    const parts = [];

    if (isStreaming) {
      const elapsed = state.activeTurn ? (Date.now() - state.activeTurn.startedAt) / 1000 : 0;
      parts.push(
        `<div class="asst-status-row"><span class="phase-label">${escapeHtml(msg.phase || "Thinking...")}</span><span class="elapsed-pill">${formatDuration(elapsed)}</span></div>`
      );
    }

    if (msg.thoughts) {
      const tLbl = isStreaming ? "Thinking..." : "Thought process";
      parts.push(
        `<div class="thought-box${thoughtOpen ? " open" : ""}"><button class="thought-toggle" type="button"><span>${tLbl}</span><span class="chev">›</span></button><div class="thought-content">${escapeHtml(msg.thoughts)}</div></div>`
      );
    }

    if (Array.isArray(msg.steps) && msg.steps.length) {
      const sHtml = msg.steps
        .map((s) => {
          const icon = s.status === "done" ? "✓" : (s.status === "in_progress" ? "●" : (s.status === "failed" ? "!" : "○"));
          return `<div class="step-item ${escapeHtml(s.status)}"><span>${icon}</span><span>${escapeHtml(s.title)}</span></div>`;
        })
        .join("");
      parts.push(`<div class="steps-box">${sHtml}</div>`);
    }

    if (Array.isArray(msg.tools) && msg.tools.length) {
      const tHtml = msg.tools
        .map((t, ti) => {
          const isOpen = openTools.has(String(ti));
          const dur = t.duration ? `${Number(t.duration).toFixed(1)}s` : "";
          const out = t.output ? `<pre class="tool-out">${escapeHtml(t.output)}</pre>` : "";
          return `<div class="tool-chip${isOpen ? " open" : ""}" data-tool-idx="${ti}"><button class="tool-head" type="button"><span class="tool-dot ${escapeHtml(t.state || "DONE")}"></span><span class="tool-name">${escapeHtml(t.label || "tool")}</span><span class="tool-detail">${escapeHtml(t.detail || "")}</span><span class="tool-dur">${dur}</span></button>${out}</div>`;
        })
        .join("");
      parts.push(`<div class="tool-list">${tHtml}</div>`);
    }

    if (msg.text) {
      const rendered = renderMarkdown(msg.text);
      const codes = renderMarkdown._lastCodes || [];
      parts.push(`<div class="md-body" dir="${detectDir(msg.text)}">${rendered}</div>`);
      card._codes = codes;
    } else if (isStreaming && !msg.thoughts && (!msg.tools || !msg.tools.length)) {
      parts.push(`<div class="muted-note">Waiting for stream...</div>`);
    }

    if (msg.error) {
      parts.push(
        `<div class="asst-error"><span>${escapeHtml(msg.error)}</span><button class="mini-btn" data-retry="${idx}">Retry</button></div>`
      );
    }

    if (!isStreaming) {
      const stats = [];
      if (msg.duration) stats.push(`<span class="stat-chip">${formatDuration(msg.duration)}</span>`);
      if (msg.usage && msg.usage.total) {
        stats.push(`<span class="stat-chip">${formatTok(msg.usage.total)} tok</span>`);
        if (msg.usage.cacheRead) {
          stats.push(`<span class="stat-chip">cache ${formatTok(msg.usage.cacheRead)}</span>`);
        }
      }
      if (msg.status === "stopped") stats.push(`<span class="stat-chip">stopped</span>`);
      const actBtns = [];
      if (msg.text) actBtns.push(`<button class="mini-btn" data-copy-msg="${idx}">Copy</button>`);
      if (msg.status === "error" || msg.status === "stopped") {
        actBtns.push(`<button class="mini-btn" data-retry="${idx}">Retry</button>`);
      }
      if (stats.length || actBtns.length) {
        parts.push(`<div class="asst-footer">${stats.join("")}<div class="footer-actions">${actBtns.join("")}</div></div>`);
      }
    }

    card.innerHTML = parts.join("");
  }

  function renderAllMessages() {
    const chat = getActiveChat();
    el.headerTitle.textContent = chat ? chat.title : "New Chat";
    el.modelPillText.textContent = modelShortLabel(state.settings.model);

    if (!chat || !chat.messages.length) {
      el.emptyState.classList.remove("hidden");
      el.earlierWrap.classList.add("hidden");
      el.messages.innerHTML = "";
      return;
    }

    el.emptyState.classList.add("hidden");
    const total = chat.messages.length;
    const start = Math.max(0, total - state.visibleCount);
    if (start > 0) {
      el.earlierWrap.classList.remove("hidden");
      el.btnShowEarlier.textContent = `Show earlier (${start})`;
    } else {
      el.earlierWrap.classList.add("hidden");
    }

    el.messages.innerHTML = "";
    const frag = document.createDocumentFragment();
    for (let i = start; i < total; i++) {
      const m = chat.messages[i];
      const row = document.createElement("div");
      row.className = `msg-row ${m.role}`;
      if (m.role === "user") {
        if (Array.isArray(m.attachments) && m.attachments.length) {
          const attWrap = document.createElement("div");
          attWrap.className = "user-atts";
          attWrap.innerHTML = m.attachments
            .map((a) => `<span class="user-att-chip">📎 ${escapeHtml(a.name || "image")}</span>`)
            .join("");
          row.appendChild(attWrap);
        }
        const bubble = document.createElement("div");
        bubble.className = "user-bubble";
        bubble.dir = detectDir(m.text || "");
        bubble.textContent = m.text || "";
        row.appendChild(bubble);
        if (m.text) {
          const uFoot = document.createElement("div");
          uFoot.className = "user-actions";
          uFoot.innerHTML = `<button class="mini-btn" data-copy-msg="${i}" type="button">Copy</button>`;
          row.appendChild(uFoot);
        }
      } else {
        const card = document.createElement("div");
        card.id = `asst-card-${i}`;
        const isStreaming = Boolean(state.activeTurn && state.activeTurn.chatId === chat.id && state.activeTurn.msgIndex === i);
        updateAssistantCardEl(card, m, i, isStreaming);
        row.appendChild(card);
      }
      frag.appendChild(row);
    }
    el.messages.appendChild(frag);
  }

  // --- Attachments & Canvas Compression ---
  function renderAttachments() {
    if (!state.attachments.length) {
      el.attachStrip.classList.add("hidden");
      el.attachStrip.innerHTML = "";
      return;
    }
    el.attachStrip.classList.remove("hidden");
    el.attachStrip.innerHTML = state.attachments
      .map(
        (a) =>
          `<div class="att-pill">${a.dataUrl ? `<img class="att-thumb" src="${a.dataUrl}" alt=""/>` : "📎"}<span>${escapeHtml(a.uploading ? "Uploading..." : (a.error ? "Failed" : a.name))}</span><button class="att-rm" data-rm-att="${a.id}" type="button">×</button></div>`
      )
      .join("");
  }

  function renderQueue() {
    if (!state.queued) {
      el.queueStrip.classList.add("hidden");
      return;
    }
    el.queueStrip.classList.remove("hidden");
    el.queueLabel.textContent = "Queued (1)";
    el.queuePreview.textContent = state.queued.prompt || "(image)";
  }

  function compressAndUploadImage(file) {
    if (!state.daemonConnected) {
      showSnack("Connect daemon first to attach images.");
      return;
    }
    const reader = new FileReader();
    reader.onload = () => {
      const img = new Image();
      img.onload = () => {
        const maxDim = 1280;
        let w = img.width;
        let h = img.height;
        if (Math.max(w, h) > maxDim) {
          const ratio = maxDim / Math.max(w, h);
          w = Math.round(w * ratio);
          h = Math.round(h * ratio);
        }
        const canvas = document.createElement("canvas");
        canvas.width = w;
        canvas.height = h;
        canvas.getContext("2d").drawImage(img, 0, 0, w, h);
        const dataUrl = canvas.toDataURL("image/jpeg", 0.78);
        const b64 = dataUrl.split(",")[1] || "";
        const uploadId = uid("up");
        const att = { id: uid("att"), uploadId, name: file.name || "image.jpg", dataUrl, uploading: true };
        state.attachments.push(att);
        renderAttachments();

        const total = Math.max(1, Math.ceil(b64.length / ATTACH_CHUNK_CHARS));
        for (let i = 0; i < total; i++) {
          const chunk = b64.slice(i * ATTACH_CHUNK_CHARS, (i + 1) * ATTACH_CHUNK_CHARS);
          sendDaemon({
            type: "agy_attach_chunk",
            id: uid("ac"),
            uploadId,
            index: i,
            total,
            ext: "jpg",
            chunk,
          });
        }
      };
      img.src = reader.result;
    };
    reader.readAsDataURL(file);
  }

  // --- Slash Commands Menu ---
  function updateSlashMenu() {
    const val = el.promptInput.value;
    if (!val.startsWith("/") || val.includes("\n") || val.includes(" ")) {
      hideSlashMenu();
      return;
    }
    const q = val.toLowerCase();
    const matches = state.commands.filter((c) => c.cmd.toLowerCase().startsWith(q)).slice(0, 12);
    if (!matches.length) {
      hideSlashMenu();
      return;
    }
    el.slashMenu.classList.remove("hidden");
    el.slashMenu.innerHTML = matches
      .map(
        (c) =>
          `<button class="slash-item" type="button" data-slash="${escapeHtml(c.cmd)}"><span class="slash-cmd">${escapeHtml(c.cmd)}</span><span class="slash-desc">${escapeHtml(c.desc || "")}</span></button>`
      )
      .join("");
  }

  function hideSlashMenu() {
    el.slashMenu.classList.add("hidden");
  }

  // --- Sheets & Dialogs ---
  function anySheetOpen() {
    return (
      !el.sheetChats.classList.contains("hidden") ||
      !el.sheetModels.classList.contains("hidden") ||
      !el.sheetMore.classList.contains("hidden") ||
      !el.dialogRename.classList.contains("hidden")
    );
  }

  function pushBackState() {
    try {
      history.pushState({ agySheet: true }, "");
    } catch {}
  }

  function closeAllSheets() {
    el.sheetBackdrop.classList.add("hidden");
    el.sheetChats.classList.add("hidden");
    el.sheetModels.classList.add("hidden");
    el.sheetMore.classList.add("hidden");
    el.dialogRename.classList.add("hidden");
    state.confirmDeleteKey = "";
  }

  function openChatsSheet(tab = "pocket") {
    closeAllSheets();
    state.chatTab = tab;
    el.chatTabs.querySelectorAll(".seg-tab").forEach((b) => b.classList.toggle("active", b.dataset.tab === tab));
    el.sheetBackdrop.classList.remove("hidden");
    el.sheetChats.classList.remove("hidden");
    renderChatList();
    if (tab === "termux" && state.daemonConnected) {
      requestTermuxChats();
    }
    pushBackState();
  }

  function requestTermuxChats() {
    if (!state.daemonConnected) {
      showSnack("Connect daemon to sync Termux chats");
      return;
    }
    state.termuxLoading = true;
    renderChatList();
    sendDaemon({ type: "agy_list_chats", id: uid("lc"), limit: 40 });
  }

  function renderChatList() {
    const q = el.chatSearch.value.trim().toLowerCase();
    if (state.chatTab === "pocket") {
      const sorted = [...state.chats].sort((a, b) => (Number(b.pinned) - Number(a.pinned)) || ((b.updatedAt || 0) - (a.updatedAt || 0)));
      const filtered = sorted.filter((c) => !q || (c.title || "").toLowerCase().includes(q));
      if (!filtered.length) {
        el.chatList.innerHTML = `<div class="muted-note" style="padding:18px;text-align:center;">No Pocket chats yet.</div>`;
        return;
      }
      el.chatList.innerHTML = filtered
        .map((c) => {
          const active = c.id === state.activeChatId ? " active" : "";
          const dKey = `pocket:${c.id}`;
          const delLbl = state.confirmDeleteKey === dKey ? "Confirm?" : "Del";
          const delCls = state.confirmDeleteKey === dKey ? " confirm" : "";
          const count = (c.messages || []).length;
          return `<div class="chat-row${active}" data-open-pocket="${c.id}"><div class="chat-row-main"><div class="chat-row-title" dir="auto">${escapeHtml(c.title)}</div><div class="chat-row-meta">${count} msgs${c.conversationId ? " · synced" : ""}</div></div><div class="chat-row-acts"><button class="row-act${c.pinned ? " pinned" : ""}" data-pin="${c.id}" type="button" title="Pin">★</button><button class="row-act" data-ren-pocket="${c.id}" type="button">Edit</button><button class="row-act${delCls}" data-del-pocket="${c.id}" type="button">${delLbl}</button></div></div>`;
        })
        .join("");
    } else {
      if (state.termuxLoading) {
        el.chatList.innerHTML = `<div class="muted-note" style="padding:18px;text-align:center;">Loading Termux chats...</div>`;
        return;
      }
      const filtered = state.termuxChats.filter((c) => !q || (c.title || "").toLowerCase().includes(q));
      if (!filtered.length) {
        el.chatList.innerHTML = `<div class="muted-note" style="padding:18px;text-align:center;">No Termux chats found. Tap Sync.</div>`;
        return;
      }
      el.chatList.innerHTML = filtered
        .map((c) => {
          const dKey = `termux:${c.id}`;
          const delLbl = state.confirmDeleteKey === dKey ? "Confirm?" : "Del";
          const delCls = state.confirmDeleteKey === dKey ? " confirm" : "";
          return `<div class="chat-row" data-open-termux="${c.id}"><div class="chat-row-main"><div class="chat-row-title" dir="auto">${escapeHtml(c.title)}</div><div class="chat-row-meta">${c.steps || 0} steps · ${escapeHtml(c.updatedAt || "")}</div></div><div class="chat-row-acts"><button class="row-act" data-ren-termux="${c.id}" type="button">Edit</button><button class="row-act${delCls}" data-del-termux="${c.id}" type="button">${delLbl}</button></div></div>`;
        })
        .join("");
    }
  }

  function openModelsSheet() {
    closeAllSheets();
    renderModelsSheet();
    el.sheetBackdrop.classList.remove("hidden");
    el.sheetModels.classList.remove("hidden");
    pushBackState();
  }

  function renderModelsSheet() {
    const groups = new Map();
    for (const m of state.models) {
      const match = m.label.match(/^(.+?)\s*\(([^)]+)\)$/);
      const base = match ? match[1].trim() : m.label;
      const tier = match ? match[2].trim() : "Default";
      if (!groups.has(base)) groups.set(base, []);
      groups.get(base).push({ id: m.id, tier });
    }
    const order = { Low: 1, Medium: 2, High: 3, XHigh: 4 };
    el.modelsBody.innerHTML = Array.from(groups.entries())
      .map(([name, items]) => {
        items.sort((a, b) => (order[a.tier] || 9) - (order[b.tier] || 9));
        const chips = items
          .map(
            (it) =>
              `<button class="effort-chip${it.id === state.settings.model ? " active" : ""}" type="button" data-model-id="${escapeHtml(it.id)}">${escapeHtml(it.tier)}</button>`
          )
          .join("");
        return `<div class="model-group"><div class="model-group-name">${escapeHtml(name)}</div><div class="effort-row">${chips}</div></div>`;
      })
      .join("");
  }

  function openMoreSheet(autoRefreshQuota = false) {
    closeAllSheets();
    syncDaemonStatusOnce();
    el.cwdInput.value = state.settings.cwd || "/sdcard/Download";
    renderQuotaSheet();
    el.sheetBackdrop.classList.remove("hidden");
    el.sheetMore.classList.remove("hidden");
    if (autoRefreshQuota && state.daemonConnected) {
      sendDaemon({ type: "agy_quota", id: uid("q") });
    }
    pushBackState();
  }

  function renderQuotaSheet() {
    if (!state.quota || !Array.isArray(state.quota.groups) || !state.quota.groups.length) {
      el.quotaBody.innerHTML = `<div class="muted-note">Tap Refresh to load quota.</div>`;
      return;
    }
    el.quotaBody.innerHTML = state.quota.groups
      .map((g) => {
        const buckets = (g.buckets || [])
          .map((b) => {
            const pct = Math.max(0, Math.min(100, Math.round((Number(b.remaining_fraction) || 0) * 100)));
            const cls = pct <= 15 ? "low" : (pct <= 40 ? "warn" : "");
            return `<div class="quota-bucket"><div class="quota-row"><span>${escapeHtml(b.name || b.window)}</span><span class="mono">${pct}%</span></div><div class="quota-bar"><div class="quota-fill ${cls}" style="width:${pct}%"></div></div><div class="quota-desc">${escapeHtml(b.description || "")}</div></div>`;
          })
          .join("");
        return `<div class="quota-group-title">${escapeHtml(g.name || "Models")}</div>${buckets}`;
      })
      .join("");
  }

  function openRenameDialog(scope, id, currentTitle) {
    state.renameTarget = { scope, id, title: currentTitle };
    el.renameInput.value = currentTitle || "";
    el.dialogRename.classList.remove("hidden");
    setTimeout(() => el.renameInput.focus(), 60);
  }

  function autoResizeInput() {
    const t = el.promptInput;
    t.style.height = "auto";
    t.style.height = `${Math.min(132, Math.max(36, t.scrollHeight))}px`;
  }

  function copyText(text, btnEl) {
    const done = () => {
      if (btnEl) {
        const old = btnEl.textContent;
        btnEl.textContent = "Copied ✓";
        btnEl.classList.add("copied");
        setTimeout(() => {
          btnEl.textContent = old;
          btnEl.classList.remove("copied");
        }, 1200);
      } else {
        showSnack("Copied");
      }
    };
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(done).catch(() => {
        fallbackCopy(text);
        done();
      });
    } else {
      fallbackCopy(text);
      done();
    }
  }

  function fallbackCopy(text) {
    const ta = document.createElement("textarea");
    ta.value = text;
    ta.style.position = "fixed";
    ta.style.opacity = "0";
    document.body.appendChild(ta);
    ta.select();
    try { document.execCommand("copy"); } catch {}
    ta.remove();
  }

  // --- Event Listeners ---
  el.btnChats.addEventListener("click", () => openChatsSheet("pocket"));
  el.btnDaemonToggle.addEventListener("click", () => {
    if (state.daemonConnected) {
      stopDaemon();
    } else if (!state.daemonStarting) {
      startDaemon(true);
    }
  });
  el.btnModels.addEventListener("click", openModelsSheet);
  el.btnMore.addEventListener("click", () => openMoreSheet(false));
  el.btnNewChat.addEventListener("click", () => {
    createChat("New Chat");
    renderAllMessages();
    el.promptInput.focus();
  });
  el.btnRenameCurrent.addEventListener("click", () => {
    const c = getActiveChat();
    if (c) openRenameDialog("pocket", c.id, c.title);
  });
  el.btnReconnect.addEventListener("click", () => startDaemon(true));
  el.sheetBackdrop.addEventListener("click", closeAllSheets);
  el.btnSend.addEventListener("click", handleSendOrStop);
  el.btnClearQueue.addEventListener("click", () => {
    state.queued = null;
    renderQueue();
  });

  el.promptInput.addEventListener("input", () => {
    el.promptInput.dir = detectDir(el.promptInput.value);
    autoResizeInput();
    updateSlashMenu();
  });

  el.btnShowEarlier.addEventListener("click", () => {
    const prevHeight = el.chatScroll.scrollHeight;
    state.visibleCount += VISIBLE_STEP;
    renderAllMessages();
    el.chatScroll.scrollTop += el.chatScroll.scrollHeight - prevHeight;
  });

  el.chatScroll.addEventListener("scroll", () => {
    el.btnJumpBottom.classList.toggle("hidden", isNearBottom());
  });
  el.btnJumpBottom.addEventListener("click", () => scrollToBottom(true));

  el.btnAttach.addEventListener("click", () => el.fileInput.click());
  el.fileInput.addEventListener("change", (e) => {
    const files = Array.from(e.target.files || []);
    files.forEach(compressAndUploadImage);
    el.fileInput.value = "";
  });
  el.btnShot.addEventListener("click", () => {
    if (!state.daemonConnected) {
      showSnack("Connect daemon first.");
      return;
    }
    sendDaemon({ type: "agy_latest_screenshot", id: uid("shot") });
  });

  el.attachStrip.addEventListener("click", (e) => {
    const rm = e.target.closest("[data-rm-att]");
    if (!rm) return;
    state.attachments = state.attachments.filter((a) => a.id !== rm.dataset.rmAtt);
    renderAttachments();
  });

  el.slashMenu.addEventListener("click", (e) => {
    const item = e.target.closest("[data-slash]");
    if (!item) return;
    const cmd = item.dataset.slash;
    el.promptInput.value = cmd === "/resume" || cmd === "/models" || cmd === "/quota" || cmd === "/clear" ? cmd : `${cmd} `;
    hideSlashMenu();
    autoResizeInput();
    if (cmd === "/resume" || cmd === "/models" || cmd === "/quota" || cmd === "/clear") {
      handleSendOrStop();
    } else {
      el.promptInput.focus();
    }
  });

  el.emptyState.addEventListener("click", (e) => {
    const chip = e.target.closest(".quick-chip");
    if (!chip) return;
    if (chip.dataset.action === "resume") {
      openChatsSheet("termux");
    } else if (chip.dataset.action === "quota") {
      openMoreSheet(true);
    } else if (chip.dataset.prompt) {
      el.promptInput.value = chip.dataset.prompt;
      autoResizeInput();
      handleSendOrStop();
    }
  });

  // Delegated clicks inside messages (copy code, expand thoughts/tools, retry, copy msg)
  el.messages.addEventListener("click", (e) => {
    const thoughtBtn = e.target.closest(".thought-toggle");
    if (thoughtBtn) {
      thoughtBtn.parentElement.classList.toggle("open");
      return;
    }
    const toolBtn = e.target.closest(".tool-head");
    if (toolBtn) {
      const chip = toolBtn.parentElement;
      if (chip.querySelector(".tool-out")) chip.classList.toggle("open");
      return;
    }
    const copyCodeBtn = e.target.closest(".copy-code-btn");
    if (copyCodeBtn) {
      const card = copyCodeBtn.closest(".asst-card");
      const blk = card && card._codes ? card._codes[Number(copyCodeBtn.dataset.codeIdx)] : null;
      if (blk) copyText(blk.code, copyCodeBtn);
      return;
    }
    const copyMsgBtn = e.target.closest("[data-copy-msg]");
    if (copyMsgBtn) {
      const chat = getActiveChat();
      const m = chat && chat.messages[Number(copyMsgBtn.dataset.copyMsg)];
      if (m && m.text) copyText(m.text, copyMsgBtn);
      return;
    }
    const retryBtn = e.target.closest("[data-retry]");
    if (retryBtn) {
      retryMessage(Number(retryBtn.dataset.retry));
    }
  });

  // Chats Sheet Events
  el.chatTabs.addEventListener("click", (e) => {
    const tabBtn = e.target.closest(".seg-tab");
    if (!tabBtn) return;
    state.chatTab = tabBtn.dataset.tab;
    state.confirmDeleteKey = "";
    el.chatTabs.querySelectorAll(".seg-tab").forEach((b) => b.classList.toggle("active", b === tabBtn));
    if (state.chatTab === "termux" && !state.termuxChats.length && state.daemonConnected) {
      requestTermuxChats();
    } else {
      renderChatList();
    }
  });
  el.btnSyncTermux.addEventListener("click", () => {
    state.chatTab = "termux";
    el.chatTabs.querySelectorAll(".seg-tab").forEach((b) => b.classList.toggle("active", b.dataset.tab === "termux"));
    requestTermuxChats();
  });
  el.btnSheetNew.addEventListener("click", () => {
    createChat("New Chat");
    closeAllSheets();
    renderAllMessages();
  });
  el.chatSearch.addEventListener("input", renderChatList);

  el.chatList.addEventListener("click", (e) => {
    const pinBtn = e.target.closest("[data-pin]");
    if (pinBtn) {
      const c = getChatById(pinBtn.dataset.pin);
      if (c) { c.pinned = !c.pinned; saveChats(); renderChatList(); }
      return;
    }
    const renPocket = e.target.closest("[data-ren-pocket]");
    if (renPocket) {
      const c = getChatById(renPocket.dataset.renPocket);
      if (c) openRenameDialog("pocket", c.id, c.title);
      return;
    }
    const delPocket = e.target.closest("[data-del-pocket]");
    if (delPocket) {
      const id = delPocket.dataset.delPocket;
      const key = `pocket:${id}`;
      if (state.confirmDeleteKey !== key) {
        state.confirmDeleteKey = key;
        renderChatList();
        return;
      }
      state.confirmDeleteKey = "";
      state.chats = state.chats.filter((c) => c.id !== id);
      if (state.activeChatId === id) {
        state.activeChatId = state.chats[0] ? state.chats[0].id : null;
      }
      saveChats();
      renderChatList();
      renderAllMessages();
      return;
    }
    const renTermux = e.target.closest("[data-ren-termux]");
    if (renTermux) {
      const tc = state.termuxChats.find((c) => c.id === renTermux.dataset.renTermux);
      if (tc) openRenameDialog("termux", tc.id, tc.title);
      return;
    }
    const delTermux = e.target.closest("[data-del-termux]");
    if (delTermux) {
      const cid = delTermux.dataset.delTermux;
      const key = `termux:${cid}`;
      if (state.confirmDeleteKey !== key) {
        state.confirmDeleteKey = key;
        renderChatList();
        return;
      }
      state.confirmDeleteKey = "";
      sendDaemon({ type: "agy_delete_chat", id: uid("del"), conversationId: cid });
      return;
    }
    const openPocket = e.target.closest("[data-open-pocket]");
    if (openPocket) {
      state.activeChatId = openPocket.dataset.openPocket;
      state.visibleCount = VISIBLE_STEP;
      saveChats();
      closeAllSheets();
      renderAllMessages();
      scrollToBottom(true);
      return;
    }
    const openTermux = e.target.closest("[data-open-termux]");
    if (openTermux) {
      const cid = openTermux.dataset.openTermux;
      if (!state.daemonConnected) {
        showSnack("Connect daemon first");
        return;
      }
      showSnack("Loading chat...");
      sendDaemon({ type: "agy_load_chat", id: uid("load"), conversationId: cid });
    }
  });

  // Models Sheet Events
  el.btnRefreshModels.addEventListener("click", () => {
    if (!state.daemonConnected) { showSnack("Connect daemon first"); return; }
    sendDaemon({ type: "agy_models", id: uid("mod") });
    showSnack("Refreshing models...");
  });
  el.modelsBody.addEventListener("click", (e) => {
    const chip = e.target.closest("[data-model-id]");
    if (!chip) return;
    state.settings.model = chip.dataset.modelId;
    saveSettings();
    el.modelPillText.textContent = modelShortLabel(state.settings.model);
    renderModelsSheet();
    closeAllSheets();
    showSnack(`Model: ${modelShortLabel(state.settings.model)}`);
  });

  // Quota & Diagnostics Events
  el.btnRefreshQuota.addEventListener("click", () => {
    if (!state.daemonConnected) { showSnack("Connect daemon first"); return; }
    el.quotaBody.innerHTML = `<div class="muted-note">Fetching quota...</div>`;
    sendDaemon({ type: "agy_quota", id: uid("q") });
  });
  el.btnDiagPing.addEventListener("click", sendPing);
  el.btnDiagStart.addEventListener("click", () => startDaemon(true));
  el.btnDiagStop.addEventListener("click", stopDaemon);
  el.btnSaveCwd.addEventListener("click", () => {
    const v = el.cwdInput.value.trim();
    if (v) {
      state.settings.cwd = v;
      saveSettings();
      showSnack("Workspace saved");
    }
  });
  el.btnClearLocal.addEventListener("click", () => {
    Object.values(STORAGE_KEYS).forEach((k) => localStorage.removeItem(k));
    state.chats = [];
    state.activeChatId = null;
    closeAllSheets();
    renderAllMessages();
    showSnack("Local state cleared");
  });

  // Rename Dialog Events
  el.btnRenameCancel.addEventListener("click", () => el.dialogRename.classList.add("hidden"));
  el.btnRenameSave.addEventListener("click", () => {
    const target = state.renameTarget;
    const title = el.renameInput.value.trim();
    if (!target || !title) return;
    if (target.scope === "pocket") {
      const c = getChatById(target.id);
      if (c) {
        c.title = title;
        saveChats();
        renderAllMessages();
        if (!el.sheetChats.classList.contains("hidden")) renderChatList();
      }
    } else {
      sendDaemon({ type: "agy_rename_chat", id: uid("ren"), conversationId: target.id, title });
    }
    el.dialogRename.classList.add("hidden");
  });

  // Back button closes sheets
  window.addEventListener("popstate", () => {
    if (anySheetOpen()) closeAllSheets();
  });

  // Refresh status once when app returns to foreground (no polling interval!)
  document.addEventListener("visibilitychange", () => {
    if (!document.hidden) syncDaemonStatusOnce();
  });

  // --- Boot (<30ms AMOLED paint) ---
  function init() {
    loadState();
    renderAllMessages();
    syncDaemonStatusOnce();
    if (!state.daemonConnected && hasDaemonBridge()) {
      startDaemon(false);
    }
  }

  init();
})();
