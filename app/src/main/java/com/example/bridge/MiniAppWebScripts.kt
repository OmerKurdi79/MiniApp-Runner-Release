package com.example.bridge

import org.json.JSONObject

/**
 * Shared JavaScript polyfills and event dispatchers injected identically into both
 * foreground [com.example.WebAppActivity] and background [HeadlessMiniAppRunner].
 */
object MiniAppWebScripts {

    fun buildInjectionScript(
        sharedText: String = "",
        sharedSubject: String = "",
        pendingActionJson: String = "",
        isHeadless: Boolean = false
    ): String {
        val escapedSharedText = JSONObject.quote(sharedText)
        val escapedSharedSubject = JSONObject.quote(sharedSubject)
        val escapedActionJson = JSONObject.quote(pendingActionJson)

        val foregroundExtras = if (!isHeadless) {
            """
            // Smooth momentum scrolling
            try {
                var s = document.createElement('style');
                s.innerHTML = 'html, body { -webkit-overflow-scrolling: touch; overscroll-behavior-y: contain; }';
                document.head.appendChild(s);
            } catch(e) {}

            // Autonomous Plug & Play: auto-sync <script id="widget-config" type="application/json"> or <canvas data-widget="true">
            try {
                var widgetScriptEl = document.getElementById('widget-config');
                if (widgetScriptEl && widgetScriptEl.textContent && widgetScriptEl.textContent.trim().length > 2) {
                    window.Android.updateWidget(widgetScriptEl.textContent.trim());
                }
                var autoCanvasEl = document.querySelector('canvas[data-widget="true"]');
                if (autoCanvasEl && typeof autoCanvasEl.toDataURL === 'function') {
                    setTimeout(function() {
                        try { window.Android.updateWidgetCanvas(autoCanvasEl.toDataURL('image/png'), ''); } catch(e) {}
                    }, 350);
                }
            } catch(e) {}

            // Install navigator.mediaSession -> Native MediaSessionCompat bridge (idempotent)
            ${buildMediaSessionEarlyShimScript()}
            """.trimIndent()
        } else {
            ""
        }

        return """
            (function() {
                if (!window.Android) return;
                window.IS_HEADLESS = $isHeadless;

                // Bridge navigator.clipboard to native Android ClipboardManager so it always works on file:// URLs
                try {
                    var nativeClipboard = {
                        writeText: function(text) {
                            return new Promise(function(resolve, reject) {
                                try {
                                    window.Android.writeClipboard(String(text !== undefined && text !== null ? text : ''));
                                    resolve();
                                } catch(e) {
                                    reject(e);
                                }
                            });
                        },
                        readText: function() {
                            return new Promise(function(resolve, reject) {
                                try {
                                    var txt = window.Android.readClipboard();
                                    resolve(txt || '');
                                } catch(e) {
                                    reject(e);
                                }
                            });
                        }
                    };
                    if (!navigator.clipboard) {
                        Object.defineProperty(navigator, 'clipboard', {
                            value: nativeClipboard,
                            configurable: true
                        });
                    } else {
                        navigator.clipboard.writeText = nativeClipboard.writeText;
                        navigator.clipboard.readText = nativeClipboard.readText;
                    }
                } catch(e) {}

                // Upgraded Web Notification API polyfill supporting rich cards, actions, inline Quick Reply, silent/ongoing flags
                try {
                    var NativeNotification = function(title, options) {
                        var opts = options || {};
                        var id = typeof opts.id === 'number' ? opts.id : Math.floor(Date.now() % 100000);
                        var body = opts.body !== undefined ? opts.body : (opts.message !== undefined ? opts.message : '');
                        var hasRichOpts = Boolean(
                            opts.actions ||
                            opts.canvasData ||
                            opts.expandedCanvasData ||
                            opts.canvas ||
                            opts.imagePath ||
                            opts.image ||
                            opts.largeIcon ||
                            opts.icon ||
                            opts.silent !== undefined ||
                            opts.ongoing !== undefined ||
                            opts.autoCancel !== undefined ||
                            opts.onlyAlertOnce !== undefined ||
                            opts.accentColor ||
                            opts.tag ||
                            opts.data !== undefined ||
                            opts.style ||
                            opts.subText
                        );

                        if (hasRichOpts && typeof window.Android.showRichNotification === 'function') {
                            var cfg = {
                                id: id,
                                title: String(title || 'MiniApp'),
                                body: String(body || '')
                            };
                            if (opts.tag !== undefined && opts.tag !== null) cfg.tag = String(opts.tag);
                            if (opts.subText !== undefined && opts.subText !== null) cfg.subText = String(opts.subText);
                            if (opts.style !== undefined && opts.style !== null) cfg.style = String(opts.style);
                            if (opts.canvas && typeof opts.canvas.toDataURL === 'function') {
                                try { cfg.canvasData = opts.canvas.toDataURL('image/png'); } catch(ce) {}
                            }
                            if (opts.canvasData) cfg.canvasData = String(opts.canvasData);
                            if (opts.expandedCanvasData) cfg.expandedCanvasData = String(opts.expandedCanvasData);
                            if (opts.imagePath || opts.image) cfg.imagePath = String(opts.imagePath || opts.image);
                            if (opts.largeIcon || opts.icon) cfg.largeIcon = String(opts.largeIcon || opts.icon);
                            if (opts.silent !== undefined) cfg.silent = Boolean(opts.silent);
                            if (opts.ongoing !== undefined) cfg.ongoing = Boolean(opts.ongoing);
                            if (opts.autoCancel !== undefined) cfg.autoCancel = Boolean(opts.autoCancel);
                            if (opts.onlyAlertOnce !== undefined) cfg.onlyAlertOnce = Boolean(opts.onlyAlertOnce);
                            if (opts.accentColor) cfg.accentColor = String(opts.accentColor);
                            if (opts.actions) cfg.actions = opts.actions;
                            if (opts.data !== undefined) cfg.data = opts.data;
                            window.Android.showRichNotification(JSON.stringify(cfg));
                        } else {
                            window.Android.showNotification(id, String(title || 'MiniApp'), String(body || ''));
                        }

                        this.id = id;
                        this.tag = opts.tag ? String(opts.tag) : '';
                        this.close = function() {
                            if (opts.tag && typeof window.Android.dismissNotification === 'function') {
                                try {
                                    window.Android.dismissNotification(String(opts.tag), id);
                                    return;
                                } catch(e) {}
                            }
                            window.Android.dismissNotification(id);
                        };
                    };
                    NativeNotification.permission = 'granted';
                    NativeNotification.requestPermission = function(cb) {
                        if (typeof cb === 'function') cb('granted');
                        return Promise.resolve('granted');
                    };
                    window.Notification = NativeNotification;
                } catch(e) {}

                // Async Shizuku promise (optional timeoutMs)
                window.Android.runShizukuAsync = function(cmd, timeoutMs) {
                    return new Promise(function(resolve, reject) {
                        var cbName = '__shizuku_cb_' + Date.now() + '_' + Math.floor(Math.random() * 1000000);
                        window[cbName] = function(res) {
                            try { delete window[cbName]; } catch(e) {}
                            resolve(res);
                        };
                        try {
                            if (timeoutMs !== undefined && timeoutMs !== null && Number(timeoutMs) > 0) {
                                window.Android.runShizuku(cmd, Math.floor(Number(timeoutMs)), cbName);
                            } else {
                                window.Android.runShizuku(cmd, cbName);
                            }
                        } catch(err) {
                            try { delete window[cbName]; } catch(e) {}
                            reject(err);
                        }
                    });
                };

                // Async streaming line-filtered Shizuku promise (bounded tail ring buffer)
                window.Android.runShizukuFilteredAsync = function(cmd, regex, tailLines, timeoutMs) {
                    return new Promise(function(resolve, reject) {
                        var cbName = '__shizuku_f_cb_' + Date.now() + '_' + Math.floor(Math.random() * 1000000);
                        window[cbName] = function(res) {
                            try { delete window[cbName]; } catch(e) {}
                            resolve(res);
                        };
                        try {
                            var pattern = '';
                            if (regex instanceof RegExp) {
                                pattern = (regex.ignoreCase ? '(?i)' : '') + regex.source;
                            } else if (regex !== undefined && regex !== null) {
                                pattern = String(regex);
                            }
                            var limit = (tailLines !== undefined && tailLines !== null && Number(tailLines) > 0)
                                ? Math.floor(Number(tailLines)) : 5000;
                            var timeout = (timeoutMs !== undefined && timeoutMs !== null && Number(timeoutMs) > 0)
                                ? Math.floor(Number(timeoutMs)) : 60000;
                            window.Android.runShizukuFiltered(cmd, pattern, limit, timeout, cbName);
                        } catch(err) {
                            try { delete window[cbName]; } catch(e) {}
                            reject(err);
                        }
                    });
                };

                // Async Termux promise
                window.Android.runTermuxAsync = function(cmd, args) {
                    return new Promise(function(resolve, reject) {
                        var cbName = '__termux_cb_' + Date.now() + '_' + Math.floor(Math.random() * 1000000);
                        window[cbName] = function(res) {
                            try { delete window[cbName]; } catch(e) {}
                            resolve(res);
                        };
                        try {
                            if (args !== undefined && args !== null) {
                                var argsStr = typeof args === 'object' ? JSON.stringify(args) : String(args);
                                window.Android.runTermux(cmd, argsStr, cbName);
                            } else {
                                window.Android.runTermux(cmd, cbName);
                            }
                        } catch(err) {
                            try { delete window[cbName]; } catch(e) {}
                            reject(err);
                        }
                    });
                };

                // Native CORS-free HTTP/HTTPS fetch promise (OkHttp)
                window.Android.fetchAsync = function(url, options) {
                    return new Promise(function(resolve, reject) {
                        var cbName = '__fetch_cb_' + Date.now() + '_' + Math.floor(Math.random() * 1000000);
                        window[cbName] = function(res) {
                            try { delete window[cbName]; } catch(e) {}
                            resolve(res);
                        };
                        try {
                            var optsStr = options ? (typeof options === 'string' ? options : JSON.stringify(options)) : '';
                            window.Android.fetchNative(String(url || ''), optsStr, cbName);
                        } catch(err) {
                            try { delete window[cbName]; } catch(e) {}
                            reject(err);
                        }
                    });
                };

                // Helper to wrap native callback-based bridge calls into clean Promises
                function __miniAppInvokeNativeAsync(prefix, invokeFn) {
                    return new Promise(function(resolve, reject) {
                        var cbName = prefix + Date.now() + '_' + Math.floor(Math.random() * 1000000);
                        window[cbName] = function(res) {
                            try { delete window[cbName]; } catch(e) {}
                            resolve(res);
                        };
                        try {
                            invokeFn(cbName);
                        } catch(err) {
                            try { delete window[cbName]; } catch(e) {}
                            reject(err);
                        }
                    });
                }

                // Native MediaStore async Promise helpers
                window.Android.queryMediaAsync = function(optionsOrType, limit, offset) {
                    var payload = {};
                    if (typeof optionsOrType === 'string') {
                        payload.type = optionsOrType;
                        if (typeof limit === 'number') payload.limit = limit;
                        if (typeof offset === 'number') payload.offset = offset;
                    } else if (optionsOrType && typeof optionsOrType === 'object') {
                        payload = optionsOrType;
                    }
                    return __miniAppInvokeNativeAsync('__media_cb_', function(cbName) {
                        window.Android.queryMediaNative(JSON.stringify(payload), cbName);
                    });
                };

                window.Android.getMediaFoldersAsync = function(type) {
                    return __miniAppInvokeNativeAsync('__media_folders_cb_', function(cbName) {
                        window.Android.getMediaFoldersNative(type ? String(type) : 'all', cbName);
                    });
                };

                window.Android.getMediaStoreVersionAsync = function(type) {
                    return __miniAppInvokeNativeAsync('__media_ver_cb_', function(cbName) {
                        window.Android.getMediaStoreVersionNative(type ? String(type) : 'all', cbName);
                    });
                };

                window.Android.getThumbnailAsync = function(pathOrUri, size, mediaType) {
                    var sz = typeof size === 'number' ? size : 320;
                    return __miniAppInvokeNativeAsync('__thumb_cb_', function(cbName) {
                        window.Android.getThumbnailNative(String(pathOrUri || ''), sz, mediaType ? String(mediaType) : '', cbName);
                    });
                };

                window.Android.getInstalledAppsAsync = function(options) {
                    var payload = (options && typeof options === 'object') ? options : {};
                    return __miniAppInvokeNativeAsync('__apps_cb_', function(cbName) {
                        window.Android.getInstalledApps(JSON.stringify(payload), cbName);
                    });
                };

                // Native File Manager async Promise helpers (offloaded to Dispatchers.IO)
                window.Android.listDirectoryAsync = function(dirPath, options) {
                    return __miniAppInvokeNativeAsync('__file_list_cb_', function(cbName) {
                        window.Android.fileOpNative('listDirectory', JSON.stringify({
                            path: String(dirPath || '.'),
                            options: (options && typeof options === 'object') ? options : {}
                        }), cbName);
                    });
                };

                window.Android.getStorageStatsAsync = function(path) {
                    return __miniAppInvokeNativeAsync('__file_stats_cb_', function(cbName) {
                        window.Android.fileOpNative('getStorageStats', JSON.stringify({
                            path: path ? String(path) : ''
                        }), cbName);
                    });
                };

                window.Android.getFileInfoAsync = function(path) {
                    return __miniAppInvokeNativeAsync('__file_info_cb_', function(cbName) {
                        window.Android.fileOpNative('getFileInfo', JSON.stringify({ path: String(path || '') }), cbName);
                    });
                };

                window.Android.mkdirAsync = function(dirPath) {
                    return __miniAppInvokeNativeAsync('__file_mkdir_cb_', function(cbName) {
                        window.Android.fileOpNative('mkdir', JSON.stringify({ path: String(dirPath || '') }), cbName);
                    });
                };

                window.Android.deleteFileAsync = function(path, recursive) {
                    return __miniAppInvokeNativeAsync('__file_del_cb_', function(cbName) {
                        window.Android.fileOpNative('deleteFile', JSON.stringify({
                            path: String(path || ''),
                            recursive: Boolean(recursive)
                        }), cbName);
                    });
                };

                window.Android.deleteRecursiveAsync = function(path) {
                    return __miniAppInvokeNativeAsync('__file_delr_cb_', function(cbName) {
                        window.Android.fileOpNative('deleteRecursive', JSON.stringify({ path: String(path || '') }), cbName);
                    });
                };

                window.Android.renameFileAsync = function(srcPath, destPathOrName) {
                    return __miniAppInvokeNativeAsync('__file_ren_cb_', function(cbName) {
                        window.Android.fileOpNative('renameFile', JSON.stringify({
                            srcPath: String(srcPath || ''),
                            destPath: String(destPathOrName || '')
                        }), cbName);
                    });
                };

                window.Android.moveFileAsync = function(srcPath, destPath) {
                    return __miniAppInvokeNativeAsync('__file_mv_cb_', function(cbName) {
                        window.Android.fileOpNative('moveFile', JSON.stringify({
                            srcPath: String(srcPath || ''),
                            destPath: String(destPath || '')
                        }), cbName);
                    });
                };

                window.Android.copyFileAsync = function(srcPath, destPath) {
                    return __miniAppInvokeNativeAsync('__file_cp_cb_', function(cbName) {
                        window.Android.fileOpNative('copyFile', JSON.stringify({
                            srcPath: String(srcPath || ''),
                            destPath: String(destPath || '')
                        }), cbName);
                    });
                };

                // Zero-UI Browser Slot on-demand JS evaluator (Promise wrapper)
                window.Android.browserEvalJsAsync = function(code, tabId) {
                    return __miniAppInvokeNativeAsync('__browser_eval_cb_', function(cbName) {
                        window.Android.browserEvalJs(
                            String(code || ''),
                            tabId ? String(tabId) : '',
                            cbName
                        );
                    });
                };

                // Convenience wrapper accepting a plain JS config object for native ad/popup blocking
                window.Android.browserSetAdBlockConfigEx = function(config) {
                    if (typeof window.Android.browserSetAdBlockConfig !== 'function') return false;
                    var json = (config && typeof config === 'object')
                        ? JSON.stringify(config)
                        : (config ? String(config) : '');
                    return !!window.Android.browserSetAdBlockConfig(json);
                };

                window.Android.browserSetAdBlockFilterFilesEx = function(paths) {
                    if (typeof window.Android.browserSetAdBlockFilterFiles !== 'function') return false;
                    var json = Array.isArray(paths) ? JSON.stringify(paths) : String(paths || '[]');
                    return !!window.Android.browserSetAdBlockFilterFiles(json);
                };

                var __nativeUpdateAdBlockLists = window.Android.browserUpdateAdBlockLists;
                window.Android.browserUpdateAdBlockListsAsync = function(urls, callbackName) {
                    var payload = Array.isArray(urls) ? JSON.stringify(urls) : String(urls || '[]');
                    if (typeof callbackName === 'string' && callbackName.length > 0) {
                        if (typeof __nativeUpdateAdBlockLists === 'function') {
                            __nativeUpdateAdBlockLists.call(window.Android, payload, callbackName);
                        }
                        return;
                    }
                    return __miniAppInvokeNativeAsync('__adblock_lists_cb_', function(cbName) {
                        if (typeof __nativeUpdateAdBlockLists === 'function') {
                            __nativeUpdateAdBlockLists.call(window.Android, payload, cbName);
                        } else if (typeof window[cbName] === 'function') {
                            window[cbName]({ ok: false, error: 'AdBlock list update unavailable' });
                        }
                    });
                };

                // Open Canvas Widget Helper: paint any HTML5 <canvas> element directly onto the Home Screen Widget
                window.Android.captureCanvasToWidget = function(canvasOrSelector, targetApp) {
                    try {
                        var el = null;
                        if (!canvasOrSelector) {
                            el = document.querySelector('canvas[data-widget="true"]') || document.querySelector('canvas');
                        } else if (typeof canvasOrSelector === 'string') {
                            el = document.querySelector(canvasOrSelector);
                        } else if (canvasOrSelector && typeof canvasOrSelector.toDataURL === 'function') {
                            el = canvasOrSelector;
                        }
                        if (el && typeof el.toDataURL === 'function') {
                            var dataUrl = el.toDataURL('image/png');
                            return window.Android.updateWidgetCanvas(dataUrl, targetApp || '');
                        }
                    } catch(e) {
                        console.error('captureCanvasToWidget error:', e);
                    }
                    return false;
                };

                // Rich Notification Canvas Helper: paint any HTML5 <canvas> directly into a custom notification card
                window.Android.showRichNotificationFromCanvas = function(canvasOrSelector, options) {
                    try {
                        var el = typeof canvasOrSelector === 'string'
                            ? document.querySelector(canvasOrSelector)
                            : canvasOrSelector;
                        var cfg = Object.assign({}, options || {});
                        if (el && typeof el.toDataURL === 'function') {
                            cfg.canvasData = el.toDataURL('image/png');
                        }
                        return window.Android.showRichNotification(JSON.stringify(cfg));
                    } catch(e) {
                        console.error('showRichNotificationFromCanvas error:', e);
                        return false;
                    }
                };

                // Native Media3 ExoPlayer helper accepting a JS options object ({ title, subtitleUrl, headers, startPositionMs, landscape })
                window.Android.playVideoOptions = function(url, options) {
                    try {
                        var optsStr = options ? (typeof options === 'string' ? options : JSON.stringify(options)) : '';
                        return window.Android.playVideo(String(url || ''), optsStr);
                    } catch(e) {
                        console.error('playVideoOptions error:', e);
                        return false;
                    }
                };

                // Native Inline / Underlay ExoPlayer JS convenience helpers + Auto-UI Isolation & Auto-Bounds
                var __miniAppInlineUi = {
                    styleId: '__miniapp_inline_exo_style',
                    uiEl: null,
                    slotEl: null,
                    isFullscreen: false,
                    changedFullscreen: false,
                    changedOrientation: false,
                    resizeObserver: null,
                    boundListeners: false,
                    rafId: 0,
                    hiddenRestore: null,
                    resolveEl: function(elOrSelector) {
                        if (!elOrSelector) return null;
                        if (typeof elOrSelector === 'string') {
                            try { return document.querySelector(elOrSelector); } catch(e) { return null; }
                        }
                        if (elOrSelector && elOrSelector.nodeType === 1) return elOrSelector;
                        return null;
                    },
                    ensureStyleEl: function() {
                        var el = document.getElementById(this.styleId);
                        if (!el) {
                            el = document.createElement('style');
                            el.id = this.styleId;
                            (document.head || document.documentElement).appendChild(el);
                        }
                        return el;
                    },
                    clearAttrs: function() {
                        try {
                            var nodes = document.querySelectorAll('[data-miniapp-exo-ui],[data-miniapp-exo-anc],[data-miniapp-exo-slot],[data-miniapp-exo-slot-anc],[data-miniapp-exo-keep-anc],[data-miniapp-exo-keep-dyn]');
                            for (var i = 0; i < nodes.length; i++) {
                                nodes[i].removeAttribute('data-miniapp-exo-ui');
                                nodes[i].removeAttribute('data-miniapp-exo-anc');
                                nodes[i].removeAttribute('data-miniapp-exo-slot');
                                nodes[i].removeAttribute('data-miniapp-exo-slot-anc');
                                nodes[i].removeAttribute('data-miniapp-exo-keep-anc');
                                nodes[i].removeAttribute('data-miniapp-exo-keep-dyn');
                            }
                        } catch(e) {}
                        if (this.hiddenRestore && this.hiddenRestore.el) {
                            try {
                                this.hiddenRestore.el.style.display = this.hiddenRestore.prevDisplay;
                            } catch(e) {}
                            this.hiddenRestore = null;
                        }
                    },
                    stopTracking: function() {
                        if (this.resizeObserver) {
                            try { this.resizeObserver.disconnect(); } catch(e) {}
                            this.resizeObserver = null;
                        }
                        if (this.boundListeners) {
                            window.removeEventListener('resize', __miniAppInlineSyncHandler);
                            window.removeEventListener('orientationchange', __miniAppInlineSyncHandler);
                            window.removeEventListener('scroll', __miniAppInlineSyncHandler, true);
                            this.boundListeners = false;
                        }
                        if (this.rafId) {
                            try { cancelAnimationFrame(this.rafId); } catch(e) {}
                            this.rafId = 0;
                        }
                    },
                    startTrackingSlot: function(slotEl) {
                        this.stopTracking();
                        if (!slotEl) return;
                        this.slotEl = slotEl;
                        if (typeof ResizeObserver === 'function') {
                            try {
                                this.resizeObserver = new ResizeObserver(function() {
                                    __miniAppInlineSyncHandler();
                                });
                                this.resizeObserver.observe(slotEl);
                            } catch(e) {}
                        }
                        window.addEventListener('resize', __miniAppInlineSyncHandler, { passive: true });
                        window.addEventListener('orientationchange', __miniAppInlineSyncHandler, { passive: true });
                        window.addEventListener('scroll', __miniAppInlineSyncHandler, { capture: true, passive: true });
                        this.boundListeners = true;
                        __miniAppInlineSyncHandler();
                    },
                    markKeepAncestors: function(el) {
                        if (!el || el.nodeType !== 1) return;
                        el.setAttribute('data-miniapp-exo-keep-dyn', '1');
                        var p = el.parentElement;
                        while (p && p !== document.body && p !== document.documentElement) {
                            p.setAttribute('data-miniapp-exo-keep-anc', '1');
                            p = p.parentElement;
                        }
                    },
                    applyFullscreenIsolation: function(uiEl, keepList) {
                        this.stopTracking();
                        this.clearAttrs();
                        var styleEl = this.ensureStyleEl();
                        if (uiEl) {
                            uiEl.setAttribute('data-miniapp-exo-ui', '1');
                            var p = uiEl.parentElement;
                            while (p && p !== document.body && p !== document.documentElement) {
                                p.setAttribute('data-miniapp-exo-anc', '1');
                                p = p.parentElement;
                            }
                            // Keep toasts/modals/portals explicitly opted-in via keepElements or data-miniapp-exo-keep="1"
                            try {
                                var staticKeeps = document.querySelectorAll('[data-miniapp-exo-keep="1"]');
                                for (var sk = 0; sk < staticKeeps.length; sk++) {
                                    this.markKeepAncestors(staticKeeps[sk]);
                                }
                                var list = Array.isArray(keepList) ? keepList : (Array.isArray(this.keepElements) ? this.keepElements : []);
                                for (var k = 0; k < list.length; k++) {
                                    var target = this.resolveEl(list[k]);
                                    if (target) this.markKeepAncestors(target);
                                }
                            } catch(e) {}
                            try {
                                if (window.getComputedStyle(uiEl).display === 'none') {
                                    this.hiddenRestore = { el: uiEl, prevDisplay: uiEl.style.display || '' };
                                    if (uiEl.style.display === 'none') {
                                        uiEl.style.display = '';
                                    }
                                    if (window.getComputedStyle(uiEl).display === 'none') {
                                        var preferred = uiEl.getAttribute('data-miniapp-display') || 'flex';
                                        uiEl.style.display = preferred;
                                    }
                                }
                            } catch(e) {}
                            styleEl.textContent =
                                'html, body { background: transparent !important; background-color: transparent !important; overflow: hidden !important; }' +
                                'body > :not([data-miniapp-exo-anc]):not([data-miniapp-exo-ui]):not([data-miniapp-exo-keep="1"]):not([data-miniapp-exo-keep-dyn]):not([data-miniapp-exo-keep-anc]) { display: none !important; }' +
                                '[data-miniapp-exo-anc] > :not([data-miniapp-exo-anc]):not([data-miniapp-exo-ui]):not([data-miniapp-exo-keep="1"]):not([data-miniapp-exo-keep-dyn]):not([data-miniapp-exo-keep-anc]) { display: none !important; }' +
                                '[data-miniapp-exo-anc] { background: transparent !important; background-color: transparent !important; border: none !important; box-shadow: none !important; margin: 0 !important; padding: 0 !important; transform: none !important; filter: none !important; perspective: none !important; backdrop-filter: none !important; contain: none !important; will-change: auto !important; overflow: visible !important; }' +
                                '[data-miniapp-exo-ui] { visibility: visible !important; opacity: 1 !important; position: fixed !important; inset: 0 !important; top: 0 !important; left: 0 !important; right: 0 !important; bottom: 0 !important; width: 100% !important; height: 100% !important; max-width: none !important; max-height: none !important; margin: 0 !important; background: transparent !important; background-color: transparent !important; isolation: isolate !important; transform: translateZ(0) !important; z-index: 2147483640 !important; }';
                        } else {
                            styleEl.textContent =
                                'html, body { background: transparent !important; background-color: transparent !important; }';
                        }
                        this.isFullscreen = true;
                    },
                    applyEmbeddedSlot: function(slotEl) {
                        this.clearAttrs();
                        var styleEl = this.ensureStyleEl();
                        if (slotEl) {
                            slotEl.setAttribute('data-miniapp-exo-slot', '1');
                            var p = slotEl.parentElement;
                            while (p && p !== document.body && p !== document.documentElement) {
                                p.setAttribute('data-miniapp-exo-slot-anc', '1');
                                p = p.parentElement;
                            }
                            styleEl.textContent =
                                'html, body, [data-miniapp-exo-slot], [data-miniapp-exo-slot-anc] { background: transparent !important; background-color: transparent !important; }';
                            this.startTrackingSlot(slotEl);
                        } else {
                            styleEl.textContent =
                                'html, body { background: transparent !important; background-color: transparent !important; }';
                            this.stopTracking();
                        }
                        this.isFullscreen = false;
                    },
                    teardown: function(restoreScreen) {
                        this.stopTracking();
                        this.clearAttrs();
                        try {
                            var styleEl = document.getElementById(this.styleId);
                            if (styleEl && styleEl.parentNode) styleEl.parentNode.removeChild(styleEl);
                        } catch(e) {}
                        if (restoreScreen) {
                            if (this.changedFullscreen && typeof window.Android.setFullscreen === 'function') {
                                try { window.Android.setFullscreen(false); } catch(e) {}
                                this.changedFullscreen = false;
                            }
                            if (this.changedOrientation && typeof window.Android.setOrientation === 'function') {
                                try { window.Android.setOrientation('auto'); } catch(e) {}
                                this.changedOrientation = false;
                            }
                        }
                        this.isFullscreen = false;
                        this.uiEl = null;
                        this.slotEl = null;
                        this.keepElements = null;
                    },
                    uiActive: false,
                    expectingStart: false,
                    activeSessionId: -1,
                    lastSeenSessionId: 0,
                    minAcceptedSessionId: 0
                };

                function __miniAppInlineSyncHandler() {
                    if (__miniAppInlineUi.isFullscreen || !__miniAppInlineUi.slotEl) return;
                    if (__miniAppInlineUi.rafId) return;
                    __miniAppInlineUi.rafId = requestAnimationFrame(function() {
                        __miniAppInlineUi.rafId = 0;
                        if (!__miniAppInlineUi.isFullscreen && __miniAppInlineUi.slotEl) {
                            window.Android.inlinePlayerSyncElement(__miniAppInlineUi.slotEl);
                        }
                    });
                }

                if (!window.__miniAppInlineEventsBound) {
                    window.__miniAppInlineEventsBound = true;
                    window.addEventListener('miniapp_inline_player', function(e) {
                        var detail = e && e.detail ? e.detail : null;
                        if (!detail) return;
                        var hasSid = typeof detail.sessionId === 'number' && detail.sessionId > 0;
                        if (hasSid) {
                            if (detail.sessionId < __miniAppInlineUi.minAcceptedSessionId) {
                                return;
                            }
                            if (detail.sessionId > __miniAppInlineUi.lastSeenSessionId) {
                                __miniAppInlineUi.lastSeenSessionId = detail.sessionId;
                            }
                        }
                        if (detail.type === 'started') {
                            __miniAppInlineUi.expectingStart = false;
                            if (hasSid) __miniAppInlineUi.activeSessionId = detail.sessionId;
                            return;
                        }
                        if (detail.type === 'stopped') {
                            if (__miniAppInlineUi.expectingStart) return;
                            if (!__miniAppInlineUi.uiActive) return;
                            if (hasSid && __miniAppInlineUi.activeSessionId > 0 && detail.sessionId !== __miniAppInlineUi.activeSessionId) {
                                return;
                            }
                            __miniAppInlineUi.uiActive = false;
                            __miniAppInlineUi.activeSessionId = -1;
                            __miniAppInlineUi.teardown(true);
                        }
                    });
                }

                window.Android.inlinePlayerStartEx = function(url, options) {
                    try {
                        var rawOpts = (options && typeof options === 'object') ? options : (typeof options === 'string' ? JSON.parse(options) : {});
                        var cleanOpts = {};
                        var keys = Object.keys(rawOpts || {});
                        for (var i = 0; i < keys.length; i++) {
                            var k = keys[i];
                            if (k === 'uiElement' || k === 'slotElement' || k === 'keepElements') continue;
                            cleanOpts[k] = rawOpts[k];
                        }

                        var uiEl = __miniAppInlineUi.resolveEl(rawOpts.uiElement);
                        var slotEl = __miniAppInlineUi.resolveEl(rawOpts.slotElement);
                        if (uiEl) __miniAppInlineUi.uiEl = uiEl;
                        if (slotEl) __miniAppInlineUi.slotEl = slotEl;
                        if (Array.isArray(rawOpts.keepElements)) {
                            __miniAppInlineUi.keepElements = rawOpts.keepElements;
                        }

                        var wantFullscreen = rawOpts.fullscreen === true || (Boolean(uiEl) && !slotEl && rawOpts.fullscreen !== false);
                        var desiredOrientation = rawOpts.orientation
                            ? String(rawOpts.orientation)
                            : (rawOpts.landscape === true ? 'landscape' : '');

                        if (wantFullscreen) {
                            cleanOpts.fullscreen = true;
                            delete cleanOpts.x;
                            delete cleanOpts.y;
                            delete cleanOpts.width;
                            delete cleanOpts.height;
                            __miniAppInlineUi.applyFullscreenIsolation(uiEl, rawOpts.keepElements);
                            var alreadyFs = (typeof window.Android.isFullscreen === 'function') ? window.Android.isFullscreen() : false;
                            if (!alreadyFs && typeof window.Android.setFullscreen === 'function') {
                                window.Android.setFullscreen(true);
                                __miniAppInlineUi.changedFullscreen = true;
                            }
                            if (desiredOrientation && typeof window.Android.setOrientation === 'function') {
                                window.Android.setOrientation(desiredOrientation);
                                __miniAppInlineUi.changedOrientation = true;
                            }
                        } else if (slotEl) {
                            var r = slotEl.getBoundingClientRect();
                            if (r.width > 0 && r.height > 0) {
                                cleanOpts.x = r.left;
                                cleanOpts.y = r.top;
                                cleanOpts.width = r.width;
                                cleanOpts.height = r.height;
                            }
                            __miniAppInlineUi.applyEmbeddedSlot(slotEl);
                            if (desiredOrientation && typeof window.Android.setOrientation === 'function') {
                                window.Android.setOrientation(desiredOrientation);
                                __miniAppInlineUi.changedOrientation = true;
                            }
                        } else {
                            if (desiredOrientation && typeof window.Android.setOrientation === 'function') {
                                window.Android.setOrientation(desiredOrientation);
                                __miniAppInlineUi.changedOrientation = true;
                            }
                        }

                        var prevSid = (window.INLINE_PLAYER_STATE && typeof window.INLINE_PLAYER_STATE.sessionId === 'number')
                            ? window.INLINE_PLAYER_STATE.sessionId : 0;
                        var floorSid = Math.max(__miniAppInlineUi.lastSeenSessionId || 0, prevSid);
                        __miniAppInlineUi.minAcceptedSessionId = floorSid + 1;
                        __miniAppInlineUi.activeSessionId = -1;
                        __miniAppInlineUi.expectingStart = true;
                        __miniAppInlineUi.uiActive = true;

                        var ok = window.Android.inlinePlayerStart(String(url || ''), JSON.stringify(cleanOpts));
                        if (!ok) {
                            __miniAppInlineUi.expectingStart = false;
                            __miniAppInlineUi.uiActive = false;
                        } else if (wantFullscreen) {
                            var startFloor = __miniAppInlineUi.minAcceptedSessionId;
                            setTimeout(function() {
                                if (!__miniAppInlineUi.uiActive || !__miniAppInlineUi.isFullscreen) return;
                                if (__miniAppInlineUi.minAcceptedSessionId !== startFloor) return;
                                try { window.Android.inlinePlayerSetBounds(0, 0, 0, 0); } catch(e) {}
                            }, 120);
                        } else if (slotEl && !wantFullscreen) {
                            var slotFloor = __miniAppInlineUi.minAcceptedSessionId;
                            setTimeout(function() {
                                if (!__miniAppInlineUi.uiActive || __miniAppInlineUi.isFullscreen) return;
                                if (__miniAppInlineUi.minAcceptedSessionId !== slotFloor) return;
                                __miniAppInlineSyncHandler();
                            }, 80);
                        }
                        return ok;
                    } catch(e) {
                        __miniAppInlineUi.expectingStart = false;
                        console.error('inlinePlayerStartEx error:', e);
                        return false;
                    }
                };

                window.Android.inlinePlayerSetFullscreen = function(enabled, orientationOrOptions) {
                    try {
                        var enable = Boolean(enabled);
                        var opts = (orientationOrOptions && typeof orientationOrOptions === 'object') ? orientationOrOptions : {};
                        var explicitOrient = typeof orientationOrOptions === 'string'
                            ? orientationOrOptions
                            : (opts.orientation ? String(opts.orientation) : '');

                        if (opts.uiElement) {
                            var resolvedUi = __miniAppInlineUi.resolveEl(opts.uiElement);
                            if (resolvedUi) __miniAppInlineUi.uiEl = resolvedUi;
                        }
                        if (opts.slotElement) {
                            var resolvedSlot = __miniAppInlineUi.resolveEl(opts.slotElement);
                            if (resolvedSlot) __miniAppInlineUi.slotEl = resolvedSlot;
                        }
                        if (Array.isArray(opts.keepElements)) {
                            __miniAppInlineUi.keepElements = opts.keepElements;
                        }

                        if (enable) {
                            __miniAppInlineUi.applyFullscreenIsolation(__miniAppInlineUi.uiEl, opts.keepElements);
                            var alreadyFs = (typeof window.Android.isFullscreen === 'function') ? window.Android.isFullscreen() : false;
                            if (!alreadyFs && typeof window.Android.setFullscreen === 'function') {
                                window.Android.setFullscreen(true);
                                __miniAppInlineUi.changedFullscreen = true;
                            }
                            var enterOrient = explicitOrient || (opts.landscape === false ? 'auto' : 'landscape');
                            if (typeof window.Android.setOrientation === 'function') {
                                window.Android.setOrientation(enterOrient);
                                __miniAppInlineUi.changedOrientation = true;
                            }
                            window.Android.inlinePlayerSetBounds(0, 0, 0, 0);
                            var fsFloor = __miniAppInlineUi.minAcceptedSessionId;
                            setTimeout(function() {
                                if (!__miniAppInlineUi.uiActive || !__miniAppInlineUi.isFullscreen) return;
                                if (__miniAppInlineUi.minAcceptedSessionId !== fsFloor) return;
                                try { window.Android.inlinePlayerSetBounds(0, 0, 0, 0); } catch(e) {}
                            }, 150);
                        } else {
                            if (__miniAppInlineUi.changedFullscreen && typeof window.Android.setFullscreen === 'function') {
                                window.Android.setFullscreen(false);
                                __miniAppInlineUi.changedFullscreen = false;
                            }
                            var exitOrient = explicitOrient || 'auto';
                            if (typeof window.Android.setOrientation === 'function') {
                                window.Android.setOrientation(exitOrient);
                                __miniAppInlineUi.changedOrientation = (exitOrient !== 'auto' && exitOrient !== 'sensor');
                            }
                            if (__miniAppInlineUi.slotEl) {
                                __miniAppInlineUi.applyEmbeddedSlot(__miniAppInlineUi.slotEl);
                                setTimeout(__miniAppInlineSyncHandler, 120);
                                setTimeout(__miniAppInlineSyncHandler, 320);
                            } else {
                                __miniAppInlineUi.clearAttrs();
                                __miniAppInlineUi.isFullscreen = false;
                                var styleEl = __miniAppInlineUi.ensureStyleEl();
                                styleEl.textContent = 'html, body { background: transparent !important; background-color: transparent !important; }';
                                window.Android.inlinePlayerSetBounds(0, 0, 0, 0);
                            }
                        }
                        window.dispatchEvent(new CustomEvent('miniapp_inline_fullscreen', {
                            detail: { fullscreen: enable }
                        }));
                        return true;
                    } catch(e) {
                        console.error('inlinePlayerSetFullscreen error:', e);
                        return false;
                    }
                };

                window.Android.inlinePlayerStopEx = function() {
                    var prevSid = (window.INLINE_PLAYER_STATE && typeof window.INLINE_PLAYER_STATE.sessionId === 'number')
                        ? window.INLINE_PLAYER_STATE.sessionId : 0;
                    __miniAppInlineUi.minAcceptedSessionId = Math.max(__miniAppInlineUi.lastSeenSessionId || 0, prevSid) + 1;
                    __miniAppInlineUi.expectingStart = false;
                    __miniAppInlineUi.uiActive = false;
                    __miniAppInlineUi.activeSessionId = -1;
                    __miniAppInlineUi.teardown(true);
                    return window.Android.inlinePlayerStop();
                };

                window.Android.inlinePlayerBufferRangeAsync = function(options) {
                    return __miniAppInvokeNativeAsync('__exo_buf_cb_', function(cbName) {
                        var optsStr = options ? (typeof options === 'string' ? options : JSON.stringify(options)) : '{}';
                        window.Android.inlinePlayerBufferRange(optsStr, cbName);
                    });
                };

                window.Android.videoCacheListAsync = function() {
                    return __miniAppInvokeNativeAsync('__vcache_list_cb_', function(cbName) {
                        window.Android.videoCacheList(cbName);
                    });
                };

                window.Android.videoCacheInfoAsync = function(cacheKey) {
                    return __miniAppInvokeNativeAsync('__vcache_info_cb_', function(cbName) {
                        window.Android.videoCacheInfo(String(cacheKey || ''), cbName);
                    });
                };

                window.Android.videoCacheDeleteAsync = function(cacheKey) {
                    return __miniAppInvokeNativeAsync('__vcache_del_cb_', function(cbName) {
                        window.Android.videoCacheDelete(String(cacheKey || ''), cbName);
                    });
                };

                window.Android.videoCacheClearAllAsync = function() {
                    return __miniAppInvokeNativeAsync('__vcache_clr_cb_', function(cbName) {
                        window.Android.videoCacheClearAll(cbName);
                    });
                };

                window.Android.inlinePlayerGetTracksObj = function() {
                    try {
                        return JSON.parse(window.Android.inlinePlayerGetTracks());
                    } catch(e) {
                        return { audio: [], subtitles: [] };
                    }
                };

                window.Android.inlinePlayerGetStateObj = function() {
                    try {
                        return JSON.parse(window.Android.inlinePlayerGetState());
                    } catch(e) {
                        return { active: false };
                    }
                };

                window.Android.inlinePlayerSyncElement = function(elOrSelector) {
                    try {
                        var el = typeof elOrSelector === 'string'
                            ? document.querySelector(elOrSelector)
                            : elOrSelector;
                        if (!el || typeof el.getBoundingClientRect !== 'function') return false;
                        var r = el.getBoundingClientRect();
                        return window.Android.inlinePlayerSetBounds(r.left, r.top, r.width, r.height);
                    } catch(e) {
                        console.error('inlinePlayerSyncElement error:', e);
                        return false;
                    }
                };

                // Native Android DownloadManager helpers returning parsed JS objects
                window.Android.downloadFileEx = function(url, fileName, headers) {
                    try {
                        var hdrsStr = headers ? (typeof headers === 'string' ? headers : JSON.stringify(headers)) : '';
                        var raw = window.Android.downloadFile(String(url || ''), fileName ? String(fileName) : '', hdrsStr);
                        return JSON.parse(raw);
                    } catch(e) {
                        console.error('downloadFileEx error:', e);
                        return { ok: false, downloadId: -1, error: String(e) };
                    }
                };

                window.Android.getDownloadStatusObj = function(downloadId) {
                    try {
                        var raw = window.Android.getDownloadStatus(Number(downloadId));
                        return JSON.parse(raw);
                    } catch(e) {
                        return { ok: false, status: 'error', error: String(e) };
                    }
                };

                // Embedded TorrServer (libtorrserver.so) async Promise helpers
                window.Android.torrServerStartAsync = function(options) {
                    return __miniAppInvokeNativeAsync('__torr_start_cb_', function(cbName) {
                        var optsStr = options ? (typeof options === 'string' ? options : JSON.stringify(options)) : '';
                        window.Android.torrServerStart(optsStr, cbName);
                    });
                };

                window.Android.torrServerConfigureAsync = function(settings) {
                    return __miniAppInvokeNativeAsync('__torr_cfg_cb_', function(cbName) {
                        var cfgStr = settings ? (typeof settings === 'string' ? settings : JSON.stringify(settings)) : '';
                        window.Android.torrServerConfigure(cfgStr, cbName);
                    });
                };

                window.Android.torrServerStatusAsync = function() {
                    return __miniAppInvokeNativeAsync('__torr_stat_cb_', function(cbName) {
                        window.Android.torrServerStatus(cbName);
                    });
                };

                window.Android.torrServerClearCacheAsync = function(hash) {
                    return __miniAppInvokeNativeAsync('__torr_clr_cb_', function(cbName) {
                        window.Android.torrServerClearCache(hash ? String(hash) : '', cbName);
                    });
                };

                window.Android.getYouTubeEmbedUrlEx = function(videoIdOrUrl, options) {
                    try {
                        var optsStr = options ? (typeof options === 'string' ? options : JSON.stringify(options)) : '';
                        return window.Android.getYouTubeEmbedUrl(String(videoIdOrUrl || ''), optsStr);
                    } catch(e) {
                        return '';
                    }
                };

                $foregroundExtras

                window.MiniApp = window.Android;

                // Expose shared payload from Android Share Sheet if present
                var incomingShared = $escapedSharedText;
                var incomingSubject = $escapedSharedSubject;
                if (incomingShared && incomingShared.length > 0) {
                    ${buildSharedTextDispatchBody("incomingShared", "incomingSubject")}
                }

                // Expose & dispatch pending notification/widget action if present
                var rawPendingAction = $escapedActionJson;
                if (rawPendingAction && rawPendingAction.length > 2) {
                    ${buildActionDispatchBody("rawPendingAction")}
                }
            })();
        """.trimIndent()
    }

    fun buildSharedTextDispatchScript(sharedText: String, sharedSubject: String = ""): String {
        val escapedSharedText = JSONObject.quote(sharedText)
        val escapedSharedSubject = JSONObject.quote(sharedSubject)
        return """
            (function() {
                var incomingShared = $escapedSharedText;
                var incomingSubject = $escapedSharedSubject;
                if (incomingShared && incomingShared.length > 0) {
                    ${buildSharedTextDispatchBody("incomingShared", "incomingSubject")}
                }
            })();
        """.trimIndent()
    }

    private fun buildSharedTextDispatchBody(textVar: String, subjectVar: String): String {
        return """
            window.SHARED_TEXT = $textVar;
            window.SHARED_SUBJECT = $subjectVar;
            if (typeof window.onSharedText === 'function') {
                try { window.onSharedText($textVar, $subjectVar); } catch(e) {}
            }
            window.dispatchEvent(new CustomEvent('miniapp_shared_text', {
                detail: { text: $textVar, subject: $subjectVar }
            }));
        """.trimIndent()
    }

    fun buildActionDispatchScript(actionJson: String): String {
        val escapedActionJson = JSONObject.quote(actionJson)
        return """
            (function() {
                var rawPendingAction = $escapedActionJson;
                if (rawPendingAction && rawPendingAction.length > 2) {
                    ${buildActionDispatchBody("rawPendingAction")}
                }
            })();
        """.trimIndent()
    }

    private fun buildActionDispatchBody(varName: String): String {
        return """
            try {
                var parsedAction = JSON.parse($varName);
                if (parsedAction && typeof parsedAction.data === 'string' && parsedAction.data.length > 0) {
                    var trimmedData = parsedAction.data.trim();
                    if ((trimmedData.charAt(0) === '{' && trimmedData.charAt(trimmedData.length - 1) === '}') ||
                        (trimmedData.charAt(0) === '[' && trimmedData.charAt(trimmedData.length - 1) === ']')) {
                        try { parsedAction.data = JSON.parse(trimmedData); } catch(de) {}
                    }
                }
                window.PENDING_ACTION = parsedAction;
                if (typeof window.onMiniAppAction === 'function') {
                    try { window.onMiniAppAction(parsedAction); } catch(cbErr) { console.error(cbErr); }
                }
                window.dispatchEvent(new CustomEvent('miniapp_action', {
                    detail: parsedAction
                }));
            } catch(ae) {
                console.error('miniapp_action dispatch error:', ae);
            }
        """.trimIndent()
    }

    /**
     * Lightweight, idempotent JS interceptor for `navigator.mediaSession` and passive HTML5
     * `<audio>`/`<video>` playback state sync. Injected early (before page scripts) for local
     * HTML MiniApps and also ensured in `onPageFinished` for remote URLs so every MiniApp
     * automatically drives native `MediaSessionCompat` + `MediaStyle` (Lockscreen, Honor Magic Capsule,
     * and Bluetooth controls) with zero static UI changes.
     */
    fun buildMediaSessionEarlyShimScript(): String {
        return """
            (function() {
                if (window.__miniAppMediaSessionHooked) return;
                window.__miniAppMediaSessionHooked = true;

                var state = {
                    title: '',
                    artist: '',
                    album: '',
                    artwork: '',
                    playbackState: 'none',
                    positionMs: 0,
                    durationMs: -1,
                    playbackRate: 1.0,
                    handlers: {},
                    activeMediaEl: null,
                    hasExplicitSession: false
                };
                window.__miniAppMediaState = state;

                var syncTimer = null;

                function extractBestArtwork(artworkList) {
                    if (!artworkList) return '';
                    if (typeof artworkList === 'string') return artworkList;
                    if (!Array.isArray(artworkList) && typeof artworkList.length !== 'number') return '';
                    var bestSrc = '';
                    var bestArea = -1;
                    for (var i = 0; i < artworkList.length; i++) {
                        var item = artworkList[i];
                        if (!item) continue;
                        var src = typeof item === 'string' ? item : (item.src || '');
                        if (!src) continue;
                        var sizes = (typeof item === 'object' && item.sizes) ? String(item.sizes) : '';
                        var m = sizes.match(/(\d+)x(\d+)/i);
                        var area = m ? (parseInt(m[1], 10) * parseInt(m[2], 10)) : 0;
                        if (!bestSrc || area > bestArea) {
                            bestSrc = src;
                            bestArea = area;
                        }
                    }
                    return bestSrc;
                }

                function collectSupportedActions() {
                    var list = [];
                    var keys = Object.keys(state.handlers);
                    for (var i = 0; i < keys.length; i++) {
                        if (typeof state.handlers[keys[i]] === 'function') {
                            list.push(keys[i]);
                        }
                    }
                    if (list.length === 0) {
                        return ['play', 'pause', 'nexttrack', 'previoustrack', 'seekto', 'stop'];
                    }
                    if (list.indexOf('play') === -1) list.push('play');
                    if (list.indexOf('pause') === -1) list.push('pause');
                    if (list.indexOf('seekto') === -1 && state.durationMs > 0) list.push('seekto');
                    return list;
                }

                function flushMediaSessionToNative() {
                    syncTimer = null;
                    var bridge = window.Android || window.MiniApp;
                    if (!bridge || typeof bridge.updateMediaSession !== 'function') return;
                    if (state.playbackState === 'none' && !state.hasExplicitSession) return;
                    try {
                        var payload = {
                            title: state.title || document.title || '',
                            artist: state.artist || '',
                            album: state.album || '',
                            artwork: state.artwork || '',
                            playbackState: state.playbackState || 'none',
                            positionMs: Math.max(0, Math.round(state.positionMs || 0)),
                            durationMs: (state.durationMs && isFinite(state.durationMs) && state.durationMs > 0)
                                ? Math.round(state.durationMs) : -1,
                            playbackRate: (state.playbackRate && isFinite(state.playbackRate) && state.playbackRate > 0)
                                ? state.playbackRate : 1.0,
                            actions: collectSupportedActions()
                        };
                        bridge.updateMediaSession(JSON.stringify(payload));
                    } catch (err) {
                        console.error('updateMediaSession bridge error:', err);
                    }
                }

                function scheduleSync(immediate) {
                    if (syncTimer) {
                        clearTimeout(syncTimer);
                        syncTimer = null;
                    }
                    if (immediate) {
                        flushMediaSessionToNative();
                    } else {
                        syncTimer = setTimeout(flushMediaSessionToNative, 24);
                    }
                }

                function applyMetadataObject(meta) {
                    if (!meta) {
                        state.title = '';
                        state.artist = '';
                        state.album = '';
                        state.artwork = '';
                    } else {
                        state.title = meta.title ? String(meta.title) : '';
                        state.artist = meta.artist ? String(meta.artist) : '';
                        state.album = meta.album ? String(meta.album) : '';
                        state.artwork = extractBestArtwork(meta.artwork);
                        state.hasExplicitSession = true;
                    }
                    scheduleSync(false);
                }

                // Ensure MediaMetadata constructor exists even in restricted contexts
                if (typeof window.MediaMetadata !== 'function') {
                    window.MediaMetadata = function(init) {
                        init = init || {};
                        this.title = init.title || '';
                        this.artist = init.artist || '';
                        this.album = init.album || '';
                        this.artwork = Array.isArray(init.artwork) ? init.artwork : [];
                    };
                }

                // Hook navigator.mediaSession (native or polyfilled)
                try {
                    var nativeMs = navigator.mediaSession;
                    if (!nativeMs) {
                        var polyfillMs = {
                            _metadata: null,
                            _playbackState: 'none',
                            setActionHandler: function(action, handler) {
                                if (typeof handler === 'function') {
                                    state.handlers[action] = handler;
                                    state.hasExplicitSession = true;
                                } else {
                                    delete state.handlers[action];
                                }
                                if (state.playbackState !== 'none') scheduleSync(false);
                            },
                            setPositionState: function(posState) {
                                if (posState && typeof posState === 'object') {
                                    if (typeof posState.position === 'number' && isFinite(posState.position)) {
                                        state.positionMs = posState.position * 1000;
                                    }
                                    if (typeof posState.duration === 'number' && isFinite(posState.duration)) {
                                        state.durationMs = posState.duration * 1000;
                                    }
                                    if (typeof posState.playbackRate === 'number' && isFinite(posState.playbackRate)) {
                                        state.playbackRate = posState.playbackRate;
                                    }
                                    scheduleSync(false);
                                }
                            }
                        };
                        Object.defineProperty(polyfillMs, 'metadata', {
                            get: function() { return this._metadata; },
                            set: function(val) {
                                this._metadata = val;
                                applyMetadataObject(val);
                            },
                            configurable: true
                        });
                        Object.defineProperty(polyfillMs, 'playbackState', {
                            get: function() { return this._playbackState; },
                            set: function(val) {
                                this._playbackState = val || 'none';
                                state.playbackState = String(val || 'none').toLowerCase();
                                state.hasExplicitSession = true;
                                scheduleSync(true);
                            },
                            configurable: true
                        });
                        Object.defineProperty(navigator, 'mediaSession', {
                            value: polyfillMs,
                            configurable: true
                        });
                    } else {
                        var proto = Object.getPrototypeOf(nativeMs);
                        var metaDesc = Object.getOwnPropertyDescriptor(proto, 'metadata') ||
                            Object.getOwnPropertyDescriptor(nativeMs, 'metadata');
                        var pbDesc = Object.getOwnPropertyDescriptor(proto, 'playbackState') ||
                            Object.getOwnPropertyDescriptor(nativeMs, 'playbackState');

                        var cachedMeta = nativeMs.metadata || null;
                        var cachedPb = nativeMs.playbackState || 'none';

                        try {
                            Object.defineProperty(nativeMs, 'metadata', {
                                configurable: true,
                                get: function() {
                                    return metaDesc && metaDesc.get ? metaDesc.get.call(this) : cachedMeta;
                                },
                                set: function(val) {
                                    cachedMeta = val;
                                    if (metaDesc && metaDesc.set) {
                                        try { metaDesc.set.call(this, val); } catch(e) {}
                                    }
                                    applyMetadataObject(val);
                                }
                            });
                        } catch(e) {}

                        try {
                            Object.defineProperty(nativeMs, 'playbackState', {
                                configurable: true,
                                get: function() {
                                    return pbDesc && pbDesc.get ? pbDesc.get.call(this) : cachedPb;
                                },
                                set: function(val) {
                                    cachedPb = val || 'none';
                                    if (pbDesc && pbDesc.set) {
                                        try { pbDesc.set.call(this, val); } catch(e) {}
                                    }
                                    state.playbackState = String(val || 'none').toLowerCase();
                                    state.hasExplicitSession = true;
                                    scheduleSync(true);
                                }
                            });
                        } catch(e) {}

                        var origSetActionHandler = typeof nativeMs.setActionHandler === 'function'
                            ? nativeMs.setActionHandler.bind(nativeMs) : null;
                        nativeMs.setActionHandler = function(action, handler) {
                            if (typeof handler === 'function') {
                                state.handlers[action] = handler;
                                state.hasExplicitSession = true;
                            } else {
                                delete state.handlers[action];
                            }
                            if (origSetActionHandler) {
                                try { origSetActionHandler(action, handler); } catch(e) {}
                            }
                            if (state.playbackState !== 'none') scheduleSync(false);
                        };

                        var origSetPositionState = typeof nativeMs.setPositionState === 'function'
                            ? nativeMs.setPositionState.bind(nativeMs) : null;
                        nativeMs.setPositionState = function(posState) {
                            if (origSetPositionState) {
                                try { origSetPositionState(posState); } catch(e) {}
                            }
                            if (posState && typeof posState === 'object') {
                                if (typeof posState.position === 'number' && isFinite(posState.position)) {
                                    state.positionMs = posState.position * 1000;
                                }
                                if (typeof posState.duration === 'number' && isFinite(posState.duration)) {
                                    state.durationMs = posState.duration * 1000;
                                }
                                if (typeof posState.playbackRate === 'number' && isFinite(posState.playbackRate)) {
                                    state.playbackRate = posState.playbackRate;
                                }
                                scheduleSync(false);
                            }
                        };
                    }
                } catch(e) {
                    console.warn('navigator.mediaSession hook error:', e);
                }

                // Passive <audio>/<video> listener so playback state & timeline always stay in sync
                function syncFromMediaElement(el, forcedState) {
                    if (!el || (el.tagName !== 'AUDIO' && el.tagName !== 'VIDEO')) return;
                    state.activeMediaEl = el;
                    state.hasExplicitSession = true;
                    if (typeof el.currentTime === 'number' && isFinite(el.currentTime)) {
                        state.positionMs = el.currentTime * 1000;
                    }
                    if (typeof el.duration === 'number' && isFinite(el.duration) && el.duration > 0) {
                        state.durationMs = el.duration * 1000;
                    }
                    if (typeof el.playbackRate === 'number' && isFinite(el.playbackRate) && el.playbackRate > 0) {
                        state.playbackRate = el.playbackRate;
                    }
                    if (forcedState) {
                        state.playbackState = forcedState;
                        scheduleSync(true);
                    } else {
                        scheduleSync(false);
                    }
                }

                document.addEventListener('play', function(e) {
                    syncFromMediaElement(e.target, 'playing');
                }, true);
                document.addEventListener('pause', function(e) {
                    var el = e.target;
                    if (el && (el.tagName === 'AUDIO' || el.tagName === 'VIDEO')) {
                        if (!el.ended) syncFromMediaElement(el, 'paused');
                    }
                }, true);
                document.addEventListener('ended', function(e) {
                    var el = e.target;
                    if (el && (el.tagName === 'AUDIO' || el.tagName === 'VIDEO')) {
                        syncFromMediaElement(el, 'paused');
                    }
                }, true);
                document.addEventListener('seeked', function(e) {
                    syncFromMediaElement(e.target, null);
                }, true);
                document.addEventListener('loadedmetadata', function(e) {
                    if (state.playbackState === 'playing' || state.playbackState === 'paused') {
                        syncFromMediaElement(e.target, null);
                    }
                }, true);
                document.addEventListener('durationchange', function(e) {
                    if (state.playbackState === 'playing' || state.playbackState === 'paused') {
                        syncFromMediaElement(e.target, null);
                    }
                }, true);

                // Inbound dispatcher invoked by native MediaSessionCompat.Callback
                window.__miniAppDispatchMediaAction = function(action, seekTimeSec) {
                    var details = { action: action };
                    if (action === 'seekto' && typeof seekTimeSec === 'number' && isFinite(seekTimeSec)) {
                        details.seekTime = seekTimeSec;
                        details.fastSeek = false;
                    } else if (action === 'seekforward' || action === 'seekbackward') {
                        details.seekOffset = 10;
                    }

                    var handledBySession = false;
                    var handler = state.handlers[action];
                    if (typeof handler === 'function') {
                        try {
                            handler(details);
                            handledBySession = true;
                        } catch (err) {
                            console.error('mediaSession handler error for ' + action, err);
                        }
                    }

                    // Fallback to active HTMLMediaElement if no custom navigator.mediaSession handler was registered
                    if (!handledBySession) {
                        var el = state.activeMediaEl || document.querySelector('video, audio');
                        if (el) {
                            try {
                                if (action === 'play') {
                                    var p = el.play();
                                    if (p && typeof p.catch === 'function') p.catch(function(){});
                                } else if (action === 'pause') {
                                    el.pause();
                                } else if (action === 'stop') {
                                    el.pause();
                                    try { el.currentTime = 0; } catch(e) {}
                                } else if (action === 'seekto' && typeof seekTimeSec === 'number' && isFinite(seekTimeSec)) {
                                    el.currentTime = seekTimeSec;
                                } else if (action === 'seekforward') {
                                    el.currentTime = Math.min(el.duration || (el.currentTime + 10), el.currentTime + 10);
                                } else if (action === 'seekbackward') {
                                    el.currentTime = Math.max(0, el.currentTime - 10);
                                }
                            } catch (mediaErr) {
                                console.error('HTMLMediaElement fallback error for ' + action, mediaErr);
                            }
                        }
                    }

                    if (typeof window.onMiniAppMediaAction === 'function') {
                        try { window.onMiniAppMediaAction(details); } catch (cbErr) {}
                    }
                    try {
                        window.dispatchEvent(new CustomEvent('miniapp_media_action', { detail: details }));
                    } catch (evtErr) {}
                };
            })();
        """.trimIndent()
    }

    fun buildMediaSessionActionScript(action: String, seekTimeMs: Long? = null): String {
        val escapedAction = JSONObject.quote(action)
        val seekSecExpr = if (seekTimeMs != null && seekTimeMs >= 0L) {
            (seekTimeMs.toDouble() / 1000.0).toString()
        } else {
            "null"
        }
        return """
            (function() {
                if (typeof window.__miniAppDispatchMediaAction === 'function') {
                    window.__miniAppDispatchMediaAction($escapedAction, $seekSecExpr);
                } else {
                    window.dispatchEvent(new CustomEvent('miniapp_media_action', {
                        detail: { action: $escapedAction, seekTime: $seekSecExpr }
                    }));
                }
            })();
        """.trimIndent()
    }

    fun buildSniffedMediaDispatchScript(itemJson: String): String {
        val escaped = JSONObject.quote(itemJson)
        return """
            (function() {
                try {
                    var item = JSON.parse($escaped);
                    window.LAST_SNIFFED_MEDIA = item;
                    if (typeof window.onSniffedMedia === 'function') {
                        try { window.onSniffedMedia(item); } catch(cbErr) { console.error(cbErr); }
                    }
                    window.dispatchEvent(new CustomEvent('miniapp_sniffed_media', {
                        detail: item
                    }));
                } catch(e) {
                    console.error('miniapp_sniffed_media dispatch error:', e);
                }
            })();
        """.trimIndent()
    }

    fun buildDownloadRequestedDispatchScript(itemJson: String): String {
        val escaped = JSONObject.quote(itemJson)
        return """
            (function() {
                try {
                    var item = JSON.parse($escaped);
                    window.LAST_DOWNLOAD_REQUEST = item;
                    if (typeof window.onDownloadRequested === 'function') {
                        try { window.onDownloadRequested(item); } catch(cbErr) { console.error(cbErr); }
                    }
                    window.dispatchEvent(new CustomEvent('miniapp_download_requested', {
                        detail: item
                    }));
                } catch(e) {
                    console.error('miniapp_download_requested dispatch error:', e);
                }
            })();
        """.trimIndent()
    }

    fun buildBrowserStateDispatchScript(stateJson: String): String {
        val escaped = JSONObject.quote(stateJson)
        return """
            (function() {
                try {
                    var st = JSON.parse($escaped);
                    window.BROWSER_STATE = st;
                    if (typeof window.onBrowserStateChanged === 'function') {
                        try { window.onBrowserStateChanged(st); } catch(cbErr) { console.error(cbErr); }
                    }
                    window.dispatchEvent(new CustomEvent('miniapp_browser_state', {
                        detail: st
                    }));
                } catch(e) {
                    console.error('miniapp_browser_state dispatch error:', e);
                }
            })();
        """.trimIndent()
    }

    fun buildPopupBlockedDispatchScript(payloadJson: String): String {
        val escaped = JSONObject.quote(payloadJson)
        return """
            (function() {
                try {
                    var info = JSON.parse($escaped);
                    window.LAST_POPUP_BLOCKED = info;
                    if (typeof window.onPopupBlocked === 'function') {
                        try { window.onPopupBlocked(info); } catch(cbErr) { console.error(cbErr); }
                    }
                    window.dispatchEvent(new CustomEvent('miniapp_popup_blocked', {
                        detail: info
                    }));
                } catch(e) {
                    console.error('miniapp_popup_blocked dispatch error:', e);
                }
            })();
        """.trimIndent()
    }

    fun buildOverlayModeDispatchScript(active: Boolean): String {
        return """
            (function() {
                try {
                    var detail = { active: $active };
                    if (typeof window.onOverlayModeChange === 'function') {
                        try { window.onOverlayModeChange(detail); } catch(cbErr) { console.error(cbErr); }
                    }
                    window.dispatchEvent(new CustomEvent('miniapp-overlay-mode', {
                        detail: detail
                    }));
                } catch(e) {
                    console.error('miniapp-overlay-mode dispatch error:', e);
                }
            })();
        """.trimIndent()
    }
}

