// Penghubung antara tampilan OTHELLOSIS (src/App.jsx) dan plugin native Android
// OthellosisSensei (libui.so + libothellosis_jni.so).
// Jika dibuka di browser biasa (tanpa APK), status selalu jujur: BELUM TERHUBUNG.

export var SENSEI_ACTION = {
  INVALID: 0,
  INACTIVE: 1,
  EVALUATES: 2,
  PLAYS_BLACK: 3,
  PLAYS_WHITE: 4,
  PLAYS_BOTH: 5
};

export var SPECIAL_MOVES = {
  PASS: 64,
  START: 65,
  SETUP: 66,
  NONE: 255
};

function getNativePlugin() {
  if (typeof window === "undefined") return null;
  if (!window.Capacitor || !window.Capacitor.Plugins) return null;
  return window.Capacitor.Plugins.OthellosisSensei || null;
}

function parseJsonSafe(raw, fallback) {
  try {
    if (typeof raw !== "string") return fallback;
    return JSON.parse(raw);
  } catch (err) {
    return fallback;
  }
}

function addListenerSafe(eventName, cb) {
  var p = getNativePlugin();
  if (!p || typeof p.addListener !== "function") {
    return Promise.resolve(null);
  }
  try {
    return Promise.resolve(p.addListener(eventName, cb));
  } catch (err) {
    console.warn("OTHELLOSIS listener error (" + eventName + "):", err);
    return Promise.resolve(null);
  }
}

export function createSenseiBridgeAdapter() {
  return {
    isNativeAvailable: function () {
      return getNativePlugin() !== null;
    },

    getEngineStatus: function () {
      var p = getNativePlugin();
      if (!p) {
        return Promise.resolve({
          nativeLoaded: false,
          initialized: false,
          nativeLoadError: "Plugin Android native belum tersedia (dibuka di browser biasa).",
          lastError: "",
          lastThreadId: 0
        });
      }
      return p.getEngineStatus();
    },

    init: function (options) {
      var p = getNativePlugin();
      if (!p) return Promise.reject(new Error("Plugin Android OthellosisSensei tidak tersedia."));
      return p.init(options || {});
    },

    setEvaluateParams: function (params) {
      var p = getNativePlugin();
      if (!p) return Promise.reject(new Error("Engine belum terhubung."));
      var thor = params.thorFilters || { maxGames: 0, startYear: 0, endYear: 3000 };
      return p.setEvaluateParams({
        lower: params.lower,
        upper: params.upper,
        maxPositions: String(params.maxPositions || "0"),
        maxTimeFirstEval: params.maxTimeFirstEval,
        maxTimeNextEvals: params.maxTimeNextEvals,
        maxTimeAnalysis: params.maxTimeAnalysis,
        maxTimePlay: params.maxTimePlay,
        errorPlay: params.errorPlay,
        maxErrorMovePlay: params.maxErrorMovePlay,
        nThreads: params.nThreads,
        delta: params.delta,
        approx: !!params.approx,
        useBook: !!params.useBook,
        reevaluateDuringAnalysis: !!params.reevaluateDuringAnalysis,
        thorMaxGames: thor.maxGames,
        thorStartYear: thor.startYear,
        thorEndYear: thor.endYear,
        senseiAction: params.senseiAction,
        evaluateOnlyStartingPosition: !!params.evaluateOnlyStartingPosition
      });
    },

    newGame: function () {
      var p = getNativePlugin();
      return p ? p.newGame() : Promise.resolve(null);
    },
    playMove: function (square, automatic) {
      var p = getNativePlugin();
      if (!p) return Promise.reject(new Error("Engine belum terhubung."));
      return p.playMove({ square: square, automatic: !!automatic });
    },
    undo: function () {
      var p = getNativePlugin();
      return p ? p.undo() : Promise.resolve(null);
    },
    redo: function () {
      var p = getNativePlugin();
      return p ? p.redo() : Promise.resolve(null);
    },
    setCurrentMove: function (moveIndex) {
      var p = getNativePlugin();
      return p ? p.setCurrentMove({ moveIndex: moveIndex }) : Promise.resolve(null);
    },
    pasteSequence: function (sequence) {
      var p = getNativePlugin();
      return p ? p.pasteSequence({ sequence: sequence }) : Promise.reject(new Error("Engine belum terhubung."));
    },
    pasteBoard: function (board) {
      var p = getNativePlugin();
      return p ? p.pasteBoard({ board: board }) : Promise.reject(new Error("Engine belum terhubung."));
    },
    getSequence: function () {
      var p = getNativePlugin();
      if (!p) return Promise.resolve("");
      return p.getSequence().then(function (res) {
        return res && typeof res.sequence === "string" ? res.sequence : "";
      });
    },
    setSquare: function (square, color) {
      var p = getNativePlugin();
      return p ? p.setSquare({ square: square, color: color }) : Promise.resolve(null);
    },
    invertTurn: function () {
      var p = getNativePlugin();
      return p ? p.invertTurn() : Promise.resolve(null);
    },
    evaluate: function () {
      var p = getNativePlugin();
      return p ? p.evaluate() : Promise.reject(new Error("Engine belum terhubung."));
    },
    analyze: function () {
      var p = getNativePlugin();
      return p ? p.analyze() : Promise.reject(new Error("Engine belum terhubung."));
    },
    resetAnalyzedGame: function () {
      var p = getNativePlugin();
      return p ? p.resetAnalyzedGame() : Promise.resolve(null);
    },
    stop: function () {
      var p = getNativePlugin();
      return p ? p.stop() : Promise.resolve(null);
    },
    shutdown: function () {
      var p = getNativePlugin();
      return p ? p.shutdown() : Promise.resolve(null);
    },

    getCurrentAnnotations: function (threadId) {
      var p = getNativePlugin();
      if (!p) return Promise.resolve(null);
      var arg = threadId === undefined ? {} : { threadId: threadId };
      return p.getCurrentAnnotations(arg).then(function (res) {
        return parseJsonSafe(res && res.json, null);
      });
    },
    getChildrenEvaluations: function (threadId) {
      var p = getNativePlugin();
      if (!p) return Promise.resolve([]);
      var arg = threadId === undefined ? {} : { threadId: threadId };
      return p.getChildrenEvaluations(arg).then(function (res) {
        return parseJsonSafe(res && res.json, []);
      });
    },
    getGameToSave: function () {
      var p = getNativePlugin();
      if (!p) return Promise.resolve({ success: false, game: "", error: "Engine belum terhubung." });
      return p.getGameToSave();
    },
    getDeviceMetrics: function () {
      var p = getNativePlugin();
      if (!p) return Promise.resolve(null);
      return p.getDeviceMetrics();
    },

    saveGameToDb: function (record) {
      var p = getNativePlugin();
      if (!p) return Promise.reject(new Error("SQLite hanya tersedia di APK Android."));
      return p.saveGameToDb(record);
    },
    listGamesFromDb: function (limit) {
      var p = getNativePlugin();
      if (!p) return Promise.resolve({ games: [] });
      return p.listGamesFromDb({ limit: limit || 100 });
    },
    loadGameFromDb: function (id) {
      var p = getNativePlugin();
      if (!p) return Promise.reject(new Error("SQLite hanya tersedia di APK Android."));
      return p.loadGameFromDb({ id: id });
    },
    deleteGameFromDb: function (id) {
      var p = getNativePlugin();
      if (!p) return Promise.reject(new Error("SQLite hanya tersedia di APK Android."));
      return p.deleteGameFromDb({ id: id });
    },

    onSetBoard: function (cb) {
      return addListenerSafe("onSetBoard", cb);
    },
    onUpdateAnnotations: function (cb) {
      return addListenerSafe("onUpdateAnnotations", cb);
    },
    onUpdateTimers: function (cb) {
      return addListenerSafe("onUpdateTimers", cb);
    },
    onEngineMessage: function (cb) {
      return addListenerSafe("onEngineMessage", cb);
    }
  };
}

if (typeof window !== "undefined") {
  window.OthellosisSenseiBridge = createSenseiBridgeAdapter();
}
