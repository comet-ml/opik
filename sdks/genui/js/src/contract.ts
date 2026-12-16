import {
  MAX_VIEW_STATE_KEY_LENGTH,
  MAX_VIEW_STATE_KEYS,
  MAX_VIEW_STATE_LENGTH,
} from "./view.js";

export const PROTOCOL_VERSION = "2026-01-26";
export const VIEW_CSP =
  "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data: blob:";
const INIT_RETRY_MS = 1000;
const STATE_DEBOUNCE_MS = 300;

const BASE_STYLES =
  ":root{color-scheme:light}:root[data-theme=dark]{color-scheme:dark}html,body{margin:0}*,*::before,*::after{box-sizing:border-box}body{display:flow-root;font:var(--ov-type-body-small,12px/16px system-ui,sans-serif);color:var(--ov-text-primary);background:transparent}";

const bootstrapV1 = `
["RTCPeerConnection", "webkitRTCPeerConnection"].forEach(function (name) { Object.defineProperty(window, name, { value: undefined, writable: false, configurable: false }); });
var __parent = parent, __data = null, __received = false, __listeners = [], __theme = null, __themeListeners = [], __id = 0, __pending = {}, __ready = false;
function __send(msg) { msg.jsonrpc = "2.0"; __parent.postMessage(msg, "*"); }
function __log(text) { __send({ method: "notifications/message", params: { level: "error", data: String(text) } }); }
addEventListener("error", function (e) { __log(e.message || "Script error"); });
addEventListener("unhandledrejection", function (e) { __log(e.reason && e.reason.message || e.reason); });
function __notify(listeners, value) { listeners.forEach(function (fn) { try { fn(value); } catch (e) { __log(e && e.message || e); } }); }
function __request(method, params, cb) { var id = ++__id; __pending[id] = cb; __send({ id: id, method: method, params: params }); }
function __applyContext(ctx) {
  if (!ctx) return;
  var root = document.documentElement;
  var vars = ctx.styles && ctx.styles.variables;
  if (vars) for (var k in vars) if (k.indexOf("--") === 0 && typeof vars[k] === "string") root.style.setProperty(k, vars[k]);
  if (!ctx.theme) return;
  root.setAttribute("data-theme", ctx.theme);
  __theme = ctx.theme;
  __notify(__themeListeners, __theme);
}
window.onViewData = function (fn) { __listeners.push(fn); if (__received) __notify([fn], __data); };
window.onViewTheme = function (fn) { __themeListeners.push(fn); if (__theme) __notify([fn], __theme); };
var __state = {}, __stateReceived = false, __stateTimer = 0, __stateLogged = false, __keysLogged = false, __skippedLogged = false, __stateDirty = false, __stateListeners = [];
function __own(object, key) { return Object.prototype.hasOwnProperty.call(object, key); }
function __flushState() {
  clearTimeout(__stateTimer);
  __stateTimer = 0;
  if (!__stateReceived) return;
  __stateDirty = false;
  var saved = {};
  for (var k in __state) {
    if (!__own(__state, k)) continue;
    var item;
    try { item = JSON.stringify(__state[k]); } catch (e) { item = undefined; }
    if (item === undefined) {
      if (!__skippedLogged) __log("The view state value for " + k + " is not JSON and is not saved.");
      __skippedLogged = true;
      continue;
    }
    saved[k] = JSON.parse(item);
  }
  var keys = Object.keys(saved);
  if (keys.length > ${MAX_VIEW_STATE_KEYS}) {
    var dropped = keys.slice(0, keys.length - ${MAX_VIEW_STATE_KEYS});
    dropped.forEach(function (key) { delete saved[key]; });
    if (!__keysLogged) __log("The view state keeps at most ${MAX_VIEW_STATE_KEYS} keys; the oldest are not saved: " + dropped.join(", "));
    __keysLogged = true;
  }
  var text = JSON.stringify(saved);
  if (text.length > ${MAX_VIEW_STATE_LENGTH}) {
    if (!__stateLogged) __log("The view state is too large to save.");
    __stateLogged = true;
    return;
  }
  __send({ method: "opik/notifications/view-state-changed", params: { state: saved } });
}
window.opikViewState = {
  get: function (key) { return __own(__state, key) ? __state[key] : undefined; },
  set: function (key, value) {
    if (typeof key !== "string" || key.length > ${MAX_VIEW_STATE_KEY_LENGTH}) return;
    var next = {};
    for (var k in __state) if (__own(__state, k) && k !== key) next[k] = __state[k];
    if (value !== undefined) next[key] = value;
    __state = next;
    __stateDirty = true;
    clearTimeout(__stateTimer);
    __stateTimer = setTimeout(__flushState, ${STATE_DEBOUNCE_MS});
  },
  subscribe: function (fn) {
    __stateListeners.push(fn);
    return function () { var i = __stateListeners.indexOf(fn); if (i >= 0) __stateListeners.splice(i, 1); };
  }
};
addEventListener("pagehide", function () { if (__stateTimer) __flushState(); });
addEventListener("message", function (e) {
  var msg = e.data;
  if (e.source !== __parent || !msg || msg.jsonrpc !== "2.0") return;
  if (msg.id != null && !msg.method) { var cb = __pending[msg.id]; delete __pending[msg.id]; if (cb) cb(msg.result); return; }
  if (msg.id != null && msg.method === "ui/resource-teardown") { __send({ id: msg.id, result: {} }); return; }
  if (msg.id != null) { __send({ id: msg.id, error: { code: -32601, message: "Method not found" } }); return; }
  if (msg.method === "ui/notifications/host-context-changed") { __applyContext(msg.params); return; }
  if (msg.method === "opik/notifications/view-state") {
    if (__stateReceived) return;
    __stateReceived = true;
    var saved = msg.params && msg.params.state;
    if (saved && typeof saved === "object" && !Array.isArray(saved)) {
      var merged = {};
      for (var s in saved) if (__own(saved, s)) merged[s] = saved[s];
      for (var o in __state) if (__own(__state, o)) merged[o] = __state[o];
      __state = merged;
    }
    __notify(__stateListeners.slice(), undefined);
    if (__stateDirty) __flushState();
    return;
  }
  if (msg.method === "ui/notifications/tool-result") {
    var sc = msg.params && msg.params.structuredContent;
    __data = sc && "data" in sc ? sc.data : null;
    __received = true;
    __notify(__listeners, __data);
  }
});
function __initialize() {
  __request("ui/initialize", {
    appInfo: { name: "opik-genui-view", version: "1" },
    appCapabilities: {},
    protocolVersion: "${PROTOCOL_VERSION}"
  }, __onInitialized);
}
__initialize();
var __retry = setTimeout(function () { if (!__ready) __initialize(); }, ${INIT_RETRY_MS});
function __onInitialized(result) {
  if (__ready) return;
  __ready = true;
  clearTimeout(__retry);
  __applyContext(result && result.hostContext);
  __send({ method: "ui/notifications/initialized", params: {} });
  new ResizeObserver(function () {
    var box = document.body.getBoundingClientRect();
    __send({ method: "ui/notifications/size-changed", params: { width: Math.ceil(box.width), height: Math.ceil(box.height) } });
  }).observe(document.body);
}
`;

const libraryScript = (code: string) =>
  `<script>${code.replace(/<\/script/gi, "<\\/script")}</script>`;

export interface DocumentOptions {
  fill?: boolean;
}

const documentV1 = (
  html: string,
  libraries: readonly string[],
  { fill = false }: DocumentOptions = {},
): string =>
  `<!doctype html><html${fill ? " data-ov-fill" : ""}><head><meta charset="utf-8">` +
  `<meta http-equiv="Content-Security-Policy" content="${VIEW_CSP}">` +
  `<style>${BASE_STYLES}</style>` +
  `<script>${bootstrapV1}</script>` +
  libraries.map(libraryScript).join("") +
  "</head><body>" +
  html +
  "</body></html>";

export const CONTRACTS: ReadonlyMap<
  number,
  (
    html: string,
    libraries: readonly string[],
    options?: DocumentOptions,
  ) => string
> = new Map([[1, documentV1]]);

export const ENGINE_VERSION = Math.max(...CONTRACTS.keys());

export const buildViewDocument = (
  engineVersion: number,
  html: string,
  libraries: readonly string[] = [],
  options: DocumentOptions = {},
): string | null =>
  CONTRACTS.get(engineVersion)?.(html, libraries, options) ?? null;

export const unknownVersionMessage = (engineVersion: number) =>
  `The view was written for HTML contract version ${engineVersion}, which this host does not know; it knows versions 1 to ${ENGINE_VERSION}.`;
