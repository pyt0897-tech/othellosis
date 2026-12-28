import React, { useState, useEffect, useMemo, useRef } from "react";
import { SENSEI_ACTION, SPECIAL_MOVES } from "./senseiBridgeAdapter.js";

var COLS = ["A", "B", "C", "D", "E", "F", "G", "H"];
var DIRS = [
  [-1, -1], [-1, 0], [-1, 1],
  [0, -1],           [0, 1],
  [1, -1],  [1, 0],  [1, 1]
];
var BLACK = 1;
var WHITE = -1;
var EMPTY = 0;

function createInitialBoard() {
  var b = [];
  for (var i = 0; i < 64; i++) b.push(EMPTY);
  b[3 * 8 + 3] = WHITE; // D4
  b[3 * 8 + 4] = BLACK; // E4
  b[4 * 8 + 3] = BLACK; // D5
  b[4 * 8 + 4] = WHITE; // E5
  return b;
}

function getFlips(board, idx, color) {
  if (idx < 0 || idx >= 64 || board[idx] !== EMPTY) return [];
  var r = Math.floor(idx / 8);
  var c = idx % 8;
  var flips = [];
  for (var d = 0; d < DIRS.length; d++) {
    var dr = DIRS[d][0];
    var dc = DIRS[d][1];
    var nr = r + dr;
    var nc = c + dc;
    var line = [];
    while (nr >= 0 && nr < 8 && nc >= 0 && nc < 8) {
      var val = board[nr * 8 + nc];
      if (val === -color) {
        line.push(nr * 8 + nc);
      } else if (val === color) {
        if (line.length > 0) {
          for (var k = 0; k < line.length; k++) flips.push(line[k]);
        }
        break;
      } else {
        break;
      }
      nr += dr;
      nc += dc;
    }
  }
  return flips;
}

function getLegalMoves(board, color) {
  var list = [];
  for (var i = 0; i < 64; i++) {
    if (getFlips(board, i, color).length > 0) {
      list.push(i);
    }
  }
  return list;
}

function countDiscs(board) {
  var black = 0;
  var white = 0;
  for (var i = 0; i < 64; i++) {
    if (board[i] === BLACK) black++;
    else if (board[i] === WHITE) white++;
  }
  return { black: black, white: white };
}

function idxToCoord(idx) {
  if (idx === SPECIAL_MOVES.PASS) return "PASS";
  if (idx < 0 || idx >= 64) return "-";
  var r = Math.floor(idx / 8);
  var c = idx % 8;
  return COLS[c] + String(r + 1);
}

function coordToIdx(text) {
  if (!text || text.length < 2) return -1;
  var col = COLS.indexOf(text.charAt(0).toUpperCase());
  var row = parseInt(text.charAt(1), 10) - 1;
  if (col < 0 || col > 7 || isNaN(row) || row < 0 || row > 7) return -1;
  return row * 8 + col;
}

// Pemetaan default sesuai urutan cetak board.cpp (bit 63 = A1 ... bit 0 = H8).
// WAJIB diuji terhadap onSetBoard lewat tombol Uji Koordinat f5 saat run APK pertama.
function idxToSenseiSquare(idx) {
  if (idx === SPECIAL_MOVES.PASS) return SPECIAL_MOVES.PASS;
  return 63 - idx;
}

function senseiSquareToIdx(sq) {
  if (sq === SPECIAL_MOVES.PASS) return SPECIAL_MOVES.PASS;
  if (sq < 0 || sq > 63) return -1;
  return 63 - sq;
}

function boardToSenseiString(board, turn) {
  var out = "";
  for (var i = 0; i < 64; i++) {
    if (board[i] === BLACK) out += "X";
    else if (board[i] === WHITE) out += "O";
    else out += "-";
  }
  return out + " " + (turn === BLACK ? "X" : "O");
}

function historyToSequence(moves) {
  var seq = "";
  for (var i = 0; i < moves.length; i++) {
    if (moves[i].idx >= 0 && moves[i].idx < 64) {
      seq += idxToCoord(moves[i].idx).toLowerCase();
    }
  }
  return seq;
}

function cloneSnapshot(snap) {
  return {
    board: snap.board.slice(),
    turn: snap.turn,
    lastMove: snap.lastMove,
    gameOver: snap.gameOver,
    moves: snap.moves.slice()
  };
}

function createInitialSnapshot() {
  return {
    board: createInitialBoard(),
    turn: BLACK,
    lastMove: -1,
    gameOver: false,
    moves: []
  };
}

function formatEval(v) {
  if (v === null || v === undefined || isNaN(v)) return "-";
  var rounded = Math.round(v * 100) / 100;
  return (rounded > 0 ? "+" : "") + rounded.toFixed(2);
}

function formatCompactCount(strVal) {
  var n = Number(strVal);
  if (!isFinite(n) || n <= 0) return "0";
  if (n >= 1e9) return (n / 1e9).toFixed(2) + "G";
  if (n >= 1e6) return (n / 1e6).toFixed(2) + "M";
  if (n >= 1e3) return (n / 1e3).toFixed(1) + "k";
  return String(Math.round(n));
}

function buildEvalParams(profileSec, threads, useBook, playMode, errorPlay, maxErrMove) {
  var action = SENSEI_ACTION.EVALUATES;
  if (playMode === "sensei-white") action = SENSEI_ACTION.PLAYS_WHITE;
  else if (playMode === "sensei-black") action = SENSEI_ACTION.PLAYS_BLACK;
  else if (playMode === "sensei-both") action = SENSEI_ACTION.PLAYS_BOTH;

  return {
    lower: -64,
    upper: 64,
    maxPositions: "0",
    maxTimeFirstEval: profileSec,
    maxTimeNextEvals: profileSec,
    maxTimeAnalysis: profileSec,
    maxTimePlay: profileSec,
    errorPlay: errorPlay,
    maxErrorMovePlay: maxErrMove,
    nThreads: threads,
    delta: 6.0,
    approx: false,
    useBook: useBook,
    reevaluateDuringAnalysis: false,
    thorFilters: { maxGames: 0, startYear: 0, endYear: 3000 },
    senseiAction: action,
    evaluateOnlyStartingPosition: false
  };
}

export default function App() {
  var bridge = typeof window !== "undefined" ? window.OthellosisSenseiBridge : null;

  var [theme, setTheme] = useState("dark");
  var [activeTab, setActiveTab] = useState("analysis"); // analysis | edit | saved | settings
  var [snapshots, setSnapshots] = useState([createInitialSnapshot()]);
  var [stepIdx, setStepIdx] = useState(0);

  // Edit board state
  var [editBrush, setEditBrush] = useState(BLACK);

  // Engine connection & live state
  var [nativeAvailable, setNativeAvailable] = useState(false);
  var [engineReady, setEngineReady] = useState(false);
  var [engineBusy, setEngineBusy] = useState(false);
  var [engineStatusText, setEngineStatusText] = useState("Memeriksa sambungan...");
  var [engineError, setEngineError] = useState("");
  var [engineInfo, setEngineInfo] = useState(null);
  var [annotation, setAnnotation] = useState(null);
  var [candidates, setCandidates] = useState([]);
  var [deviceMetrics, setDeviceMetrics] = useState(null);
  var [coordTestResult, setCoordTestResult] = useState("");

  // Settings
  var [profileSec, setProfileSec] = useState(3);
  var [nThreads, setNThreads] = useState(2);
  var [useBook, setUseBook] = useState(true);
  var [playMode, setPlayMode] = useState("local"); // local | sensei-white | sensei-black | sensei-both
  var [errorPlay, setErrorPlay] = useState(0);
  var [maxErrMove, setMaxErrMove] = useState(12);

  // Import/export & SQLite saved games
  var [sequenceInput, setSequenceInput] = useState("");
  var [saveTitle, setSaveTitle] = useState("Partai Baru");
  var [savedGames, setSavedGames] = useState([]);
  var [toast, setToast] = useState("");

  var current = snapshots[stepIdx] || snapshots[snapshots.length - 1];
  var currentRef = useRef(current);
  currentRef.current = current;
  var playModeRef = useRef(playMode);
  playModeRef.current = playMode;
  var engineReadyRef = useRef(engineReady);
  engineReadyRef.current = engineReady;
  var stepIdxRef = useRef(stepIdx);
  stepIdxRef.current = stepIdx;
  var settingsRef = useRef({
    profileSec: profileSec,
    nThreads: nThreads,
    useBook: useBook,
    playMode: playMode,
    errorPlay: errorPlay,
    maxErrMove: maxErrMove
  });
  settingsRef.current = {
    profileSec: profileSec,
    nThreads: nThreads,
    useBook: useBook,
    playMode: playMode,
    errorPlay: errorPlay,
    maxErrMove: maxErrMove
  };
  var onSenseiMoveRef = useRef(null);

  var legalMoves = useMemo(function () {
    return current.gameOver ? [] : getLegalMoves(current.board, current.turn);
  }, [current]);

  var counts = useMemo(function () {
    return countDiscs(current.board);
  }, [current]);

  function showToast(msg) {
    setToast(msg);
    setTimeout(function () {
      setToast(function (prev) { return prev === msg ? "" : prev; });
    }, 3000);
  }

  function applyLocalMove(snap, idx, isPass) {
    var nextBoard = snap.board.slice();
    var nextTurn = -snap.turn;
    var lastMove = snap.lastMove;
    var moves = snap.moves.slice();

    if (isPass) {
      moves.push({ idx: SPECIAL_MOVES.PASS, color: snap.turn });
      lastMove = SPECIAL_MOVES.PASS;
    } else {
      var flips = getFlips(nextBoard, idx, snap.turn);
      if (flips.length === 0) return null;
      nextBoard[idx] = snap.turn;
      for (var i = 0; i < flips.length; i++) nextBoard[flips[i]] = snap.turn;
      moves.push({ idx: idx, color: snap.turn });
      lastMove = idx;
    }

    var gameOver = false;
    var oppLegal = getLegalMoves(nextBoard, nextTurn);
    if (oppLegal.length === 0) {
      var selfLegal = getLegalMoves(nextBoard, snap.turn);
      if (selfLegal.length === 0) {
        gameOver = true;
      } else {
        // Automatic forced pass
        moves.push({ idx: SPECIAL_MOVES.PASS, color: nextTurn });
        lastMove = SPECIAL_MOVES.PASS;
        nextTurn = snap.turn;
      }
    }

    return {
      board: nextBoard,
      turn: nextTurn,
      lastMove: lastMove,
      gameOver: gameOver,
      moves: moves
    };
  }

  function commitMoveLocal(idx, syncToEngine, isAutomatic) {
    var snapNow = currentRef.current;
    var next = applyLocalMove(snapNow, idx, idx === SPECIAL_MOVES.PASS);
    if (!next) return false;

    var baseIdx = stepIdxRef.current;
    var nextIdx = baseIdx + 1;
    stepIdxRef.current = nextIdx;
    currentRef.current = next;

    setSnapshots(function (prev) {
      var safeBase = Math.min(baseIdx + 1, prev.length);
      var base = prev.slice(0, safeBase);
      base.push(next);
      return base;
    });
    setStepIdx(nextIdx);

    if (syncToEngine && engineReadyRef.current && bridge) {
      var sq = idxToSenseiSquare(idx);
      bridge.playMove(sq, !!isAutomatic).then(function () {
        if (!isAutomatic && shouldSenseiPlay(next.turn, next.gameOver, playModeRef.current)) {
          requestSenseiEvaluate();
        } else if (isAutomatic && playModeRef.current === "sensei-both" && !next.gameOver) {
          requestSenseiEvaluate();
        }
      }).catch(function (err) {
        setEngineError("Gagal mengirim langkah ke Sensei: " + (err.message || err));
      });
    }
    return true;
  }
  onSenseiMoveRef.current = commitMoveLocal;

  function shouldSenseiPlay(turn, gameOver, mode) {
    if (gameOver) return false;
    if (mode === "sensei-both") return true;
    if (mode === "sensei-white" && turn === WHITE) return true;
    if (mode === "sensei-black" && turn === BLACK) return true;
    return false;
  }

  function syncBoardToEngine(snap) {
    if (!bridge || !engineReadyRef.current) return Promise.resolve();
    var seq = historyToSequence(snap.moves);
    if (seq.length > 0) {
      return bridge.pasteSequence(seq);
    }
    return bridge.pasteBoard(boardToSenseiString(snap.board, snap.turn));
  }

  function requestSenseiEvaluate() {
    if (!bridge || !engineReadyRef.current) {
      showToast("Othello Sensei belum terhubung.");
      return;
    }
    setEngineError("");
    setEngineBusy(true);
    var cfg = settingsRef.current;
    var params = buildEvalParams(cfg.profileSec, cfg.nThreads, cfg.useBook, cfg.playMode, cfg.errorPlay, cfg.maxErrMove);
    bridge.setEvaluateParams(params).then(function () {
      return bridge.evaluate();
    }).catch(function (err) {
      setEngineBusy(false);
      setEngineError("Gagal memulai analisis: " + (err.message || err));
    });
  }

  function stopSensei() {
    if (!bridge || !engineReadyRef.current) return;
    bridge.stop().catch(function () {});
    setEngineBusy(false);
  }

  function initSenseiEngine() {
    if (!bridge || !bridge.isNativeAvailable()) {
      setNativeAvailable(false);
      setEngineReady(false);
      setEngineStatusText("BELUM TERHUBUNG — aplikasi sedang dibuka di browser/Preview, bukan APK Android.");
      return;
    }
    setNativeAvailable(true);
    setEngineError("");
    setEngineStatusText("Menghubungkan ke Othello Sensei offline...");
    bridge.init({ nThreads: nThreads, useBook: useBook }).then(function (res) {
      setEngineReady(true);
      setEngineInfo(res);
      setEngineStatusText(
        "TERHUBUNG (Othello Sensei asli • init " + Math.round(res.initTimeMs || 0) + " ms" +
        (res.bookLoaded ? " • Book aktif" : " • Tanpa Book") + ")"
      );
      return refreshDeviceMetrics();
    }).then(function () {
      return refreshSavedGames();
    }).catch(function (err) {
      setEngineReady(false);
      var msg = err && err.message ? err.message : String(err);
      setEngineError(msg);
      setEngineStatusText("GAGAL TERHUBUNG");
    });
  }

  function refreshDeviceMetrics() {
    if (!bridge || !bridge.isNativeAvailable()) return Promise.resolve();
    return bridge.getDeviceMetrics().then(function (m) {
      if (m) setDeviceMetrics(m);
    }).catch(function () {});
  }

  function refreshSavedGames() {
    if (!bridge || !bridge.isNativeAvailable()) return Promise.resolve();
    return bridge.listGamesFromDb(100).then(function (res) {
      setSavedGames(res && res.games ? res.games : []);
    }).catch(function () {});
  }

  // Initial check & event listeners
  useEffect(function () {
    if (!bridge || !bridge.isNativeAvailable()) {
      setNativeAvailable(false);
      setEngineReady(false);
      setEngineStatusText("BELUM TERHUBUNG — mode lokal browser/Preview (tanpa engine tiruan).");
      return;
    }
    setNativeAvailable(true);
    var subAnn = null;
    var subBoard = null;
    var subMsg = null;

    bridge.onUpdateAnnotations(function (ev) {
      if (!ev) return;
      if (ev.finished) setEngineBusy(false);

      bridge.getCurrentAnnotations(ev.threadId).then(function (ann) {
        setAnnotation(ann);
      }).catch(function () {});

      bridge.getChildrenEvaluations(ev.threadId).then(function (children) {
        setCandidates(children || []);
      }).catch(function () {});

      if (ev.finished && ev.move !== undefined && ev.move !== SPECIAL_MOVES.NONE) {
        if (shouldSenseiPlay(currentRef.current.turn, currentRef.current.gameOver, playModeRef.current)) {
          var moveIdx = senseiSquareToIdx(ev.move);
          if ((moveIdx === SPECIAL_MOVES.PASS || (moveIdx >= 0 && moveIdx < 64)) && onSenseiMoveRef.current) {
            onSenseiMoveRef.current(moveIdx, true, true);
          }
        }
      }
    }).then(function (s) { subAnn = s; });

    bridge.onSetBoard(function (ev) {
      if (!ev) return;
      setCoordTestResult(
        "playerHex=" + ev.playerHex + " | opponentHex=" + ev.opponentHex +
        " | giliran=" + (ev.blackTurn ? "Hitam" : "Putih") + " | lastMove=" + ev.lastMove
      );
    }).then(function (s) { subBoard = s; });

    bridge.onEngineMessage(function (ev) {
      if (ev && ev.message) showToast("Sensei: " + ev.message);
    }).then(function (s) { subMsg = s; });

    initSenseiEngine();

    return function () {
      if (subAnn && subAnn.remove) subAnn.remove();
      if (subBoard && subBoard.remove) subBoard.remove();
      if (subMsg && subMsg.remove) subMsg.remove();
    };
  }, []);

  function handleCellClick(idx) {
    if (activeTab === "edit") {
      var edited = cloneSnapshot(current);
      edited.board[idx] = editBrush;
      edited.lastMove = -1;
      edited.gameOver = getLegalMoves(edited.board, edited.turn).length === 0 &&
                        getLegalMoves(edited.board, -edited.turn).length === 0;
      edited.moves = [];
      stepIdxRef.current = 0;
      setSnapshots([edited]);
      setStepIdx(0);
      if (engineReady && bridge) {
        bridge.setSquare(idxToSenseiSquare(idx), editBrush === BLACK ? -1 : editBrush === WHITE ? 1 : 0).catch(function () {});
      }
      return;
    }

    if (current.gameOver) return;
    if (playMode !== "local" && shouldSenseiPlay(current.turn, current.gameOver, playMode)) {
      showToast("Sedang giliran Othello Sensei.");
      return;
    }
    var ok = commitMoveLocal(idx, true);
    if (!ok) {
      showToast("Langkah tidak legal.");
    }
  }

  function handleUndo() {
    if (stepIdx <= 0) return;
    stopSensei();
    var ni = stepIdx - 1;
    stepIdxRef.current = ni;
    setStepIdx(ni);
    if (engineReady && bridge) bridge.undo().catch(function () {});
  }

  function handleRedo() {
    if (stepIdx >= snapshots.length - 1) return;
    stopSensei();
    var ni = stepIdx + 1;
    stepIdxRef.current = ni;
    setStepIdx(ni);
    if (engineReady && bridge) bridge.redo().catch(function () {});
  }

  function handleRestart() {
    stopSensei();
    var initSnap = createInitialSnapshot();
    stepIdxRef.current = 0;
    setSnapshots([initSnap]);
    setStepIdx(0);
    setAnnotation(null);
    setCandidates([]);
    setEngineError("");
    if (engineReady && bridge) {
      bridge.newGame().catch(function () {});
    }
  }

  function handleApplyParamsAndPlay() {
    if (!engineReady || !bridge) {
      showToast("Pengaturan tersimpan lokal. Aktifkan Sensei di APK untuk menjalankan.");
      return;
    }
    var params = buildEvalParams(profileSec, nThreads, useBook, playMode, errorPlay, maxErrMove);
    bridge.setEvaluateParams(params).then(function () {
      showToast("Pengaturan diterapkan ke Othello Sensei.");
      return syncBoardToEngine(current);
    }).then(function () {
      if (shouldSenseiPlay(current.turn, current.gameOver, playMode)) {
        requestSenseiEvaluate();
      }
    }).catch(function (err) {
      setEngineError(err && err.message ? err.message : String(err));
    });
  }

  function handleImportSequence() {
    var clean = (sequenceInput || "").replace(/\s+/g, "").toLowerCase();
    if (!clean || clean.length % 2 !== 0) {
      showToast("Format salah. Contoh: e6f4c3c4");
      return;
    }
    var snap = createInitialSnapshot();
    var list = [snap];
    for (var i = 0; i < clean.length; i += 2) {
      var idx = coordToIdx(clean.slice(i, i + 2));
      if (idx < 0) {
        showToast("Koordinat tidak dikenal: " + clean.slice(i, i + 2));
        return;
      }
      var next = applyLocalMove(snap, idx, false);
      if (!next) {
        showToast("Langkah ilegal pada urutan: " + clean.slice(i, i + 2));
        return;
      }
      snap = next;
      list.push(snap);
    }
    stepIdxRef.current = list.length - 1;
    setSnapshots(list);
    setStepIdx(list.length - 1);
    if (engineReady && bridge) {
      bridge.pasteSequence(clean).catch(function () {});
    }
    showToast("Urutan permainan dimuat (" + (list.length - 1) + " langkah).");
  }

  function handleSaveGame() {
    var seq = historyToSequence(current.moves);
    if (!nativeAvailable || !bridge) {
      showToast("SQLite offline hanya aktif saat aplikasi dipasang sebagai APK.");
      return;
    }
    bridge.saveGameToDb({
      black: saveTitle || "Hitam",
      white: playMode === "sensei-white" ? "Sensei" : "Putih",
      tournament: "OTHELLOSIS",
      notes: "",
      black_disks: counts.black,
      year: new Date().getFullYear(),
      round: "",
      sequence: seq,
      review_json: ""
    }).then(function () {
      showToast("Permainan disimpan ke SQLite HP.");
      return refreshSavedGames();
    }).catch(function (err) {
      showToast("Gagal simpan: " + (err.message || err));
    });
  }

  function handleTestCoordF5() {
    if (!engineReady || !bridge) {
      showToast("Engine belum aktif (uji di APK).");
      return;
    }
    bridge.pasteSequence("f5").then(function () {
      showToast("Mengirim f5 ke Othello Sensei. Cek hasil playerHex/opponentHex.");
    }).catch(function (err) {
      setEngineError(err && err.message ? err.message : String(err));
    });
  }

  function renderPanelContent() {
    if (activeTab === "edit") {
      return (
        <div className="panel">
          <h3>Mode Atur Papan (Manual)</h3>
          <p className="muted" style={{ margin: 0 }}>
            Pilih jenis bidak lalu ketuk kotak papan. Setelah selesai, kirim posisi ke engine.
          </p>
          <div className="seg-row">
            <button className={"seg-btn" + (editBrush === BLACK ? " active" : "")} onClick={function () { setEditBrush(BLACK); }}>Hitam</button>
            <button className={"seg-btn" + (editBrush === WHITE ? " active" : "")} onClick={function () { setEditBrush(WHITE); }}>Putih</button>
            <button className={"seg-btn" + (editBrush === EMPTY ? " active" : "")} onClick={function () { setEditBrush(EMPTY); }}>Kosong</button>
          </div>
          <div className="seg-row">
            <button className="btn" onClick={function () {
              var s = cloneSnapshot(current);
              s.turn = -s.turn;
              stepIdxRef.current = 0;
              setSnapshots([s]);
              setStepIdx(0);
              if (engineReady && bridge) bridge.invertTurn().catch(function () {});
            }}>
              Ganti Giliran ({current.turn === BLACK ? "Hitam" : "Putih"})
            </button>
            <button className="btn btn-primary" onClick={function () {
              if (engineReady && bridge) {
                syncBoardToEngine(current).then(function () {
                  showToast("Posisi papan dikirim ke Sensei.");
                }).catch(function (err) {
                  setEngineError(err && err.message ? err.message : String(err));
                });
              } else {
                showToast("Tersimpan lokal (engine belum terhubung).");
              }
            }}>
              Kirim ke Engine
            </button>
          </div>
          <button className="btn" onClick={function () { setActiveTab("analysis"); }}>
            Kembali ke Bermain / Analisis
          </button>
        </div>
      );
    }

    if (activeTab === "saved") {
      var curSeq = historyToSequence(current.moves);
      return (
        <div className="panel">
          <h3>Simpan, Import & Export</h3>
          <div className="field-row">
            <label>Urutan langkah (contoh: f5d6c3...)</label>
            <input
              type="text"
              value={sequenceInput}
              onChange={function (e) { setSequenceInput(e.target.value); }}
              placeholder={curSeq || "f5d6c3d3c4"}
            />
          </div>
          <div className="seg-row">
            <button className="btn btn-primary" onClick={handleImportSequence}>Import Urutan</button>
            <button className="btn" onClick={function () {
              setSequenceInput(curSeq);
              if (navigator.clipboard && navigator.clipboard.writeText) {
                navigator.clipboard.writeText(curSeq).catch(function () {});
              }
              showToast("Notasi disalin: " + (curSeq || "(kosong)"));
            }}>Salin Notasi</button>
          </div>

          <div className="card" style={{ display: "flex", flexDirection: "column", gap: 8 }}>
            <div className="field-row">
              <label>Simpan ke SQLite HP (Offline)</label>
              <input
                type="text"
                value={saveTitle}
                onChange={function (e) { setSaveTitle(e.target.value); }}
                placeholder="Judul / Nama Pemain Hitam"
              />
            </div>
            <button className="btn btn-primary" onClick={handleSaveGame}>Simpan Permainan</button>
          </div>

          <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
            <div className="muted">Riwayat tersimpan ({savedGames.length}):</div>
            {savedGames.length === 0 ? (
              <div className="muted">{nativeAvailable ? "Belum ada partai tersimpan." : "Database SQLite aktif setelah menjadi APK."}</div>
            ) : savedGames.map(function (g) {
              return (
                <div key={g.id} className="saved-item">
                  <div>
                    <div style={{ fontWeight: 700 }}>{g.black} vs {g.white}</div>
                    <div className="muted">Hitam {g.black_disks} - Putih {64 - g.black_disks}</div>
                  </div>
                  <div style={{ display: "flex", gap: 4 }}>
                    <button className="btn btn-sm" onClick={function () {
                      setSequenceInput(g.sequence || "");
                      showToast("Notasi dimuat ke kolom Import.");
                    }}>Buka</button>
                    <button className="btn btn-sm btn-danger" onClick={function () {
                      bridge.deleteGameFromDb(g.id).then(refreshSavedGames).catch(function () {});
                    }}>Hapus</button>
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      );
    }

    if (activeTab === "settings") {
      return (
        <div className="panel">
          <h3>Pengaturan Engine & Perangkat</h3>
          <div className="field-row">
            <label>Mode Bermain (SenseiAction)</label>
            <select value={playMode} onChange={function (e) { setPlayMode(e.target.value); }}>
              <option value="local">Dua Pemain (Lokal)</option>
              <option value="sensei-white">Lawan Sensei (Kamu Hitam)</option>
              <option value="sensei-black">Lawan Sensei (Kamu Putih)</option>
              <option value="sensei-both">Sensei vs Sensei</option>
            </select>
          </div>

          <div className="field-row">
            <label>Waktu Analisis per Posisi</label>
            <div className="seg-row">
              {[1, 3, 10].map(function (s) {
                return (
                  <button key={s} className={"seg-btn" + (profileSec === s ? " active" : "")} onClick={function () { setProfileSec(s); }}>
                    {s} detik
                  </button>
                );
              })}
            </div>
          </div>

          <div className="field-row">
            <label>Jalur Hitung (Thread CPU)</label>
            <div className="seg-row">
              {[1, 2, 4].map(function (t) {
                return (
                  <button key={t} className={"seg-btn" + (nThreads === t ? " active" : "")} onClick={function () { setNThreads(t); }}>
                    {t} thread
                  </button>
                );
              })}
            </div>
            <span className="muted">1 = hemat baterai, 2 = seimbang (default), 4 = setelah benchmark.</span>
          </div>

          <div className="field-inline">
            <span>Pakai Opening Book (jika tersedia)</span>
            <input type="checkbox" checked={useBook} onChange={function (e) { setUseBook(e.target.checked); }} />
          </div>

          <div className="field-row">
            <label>Error bermain AI (0 = terkuat): {errorPlay} bidak</label>
            <input type="number" min="0" max="64" value={errorPlay} onChange={function (e) { setErrorPlay(Math.max(0, Number(e.target.value) || 0)); }} />
          </div>

          <div className="field-row">
            <label>Batas error maksimal per langkah: {maxErrMove} bidak</label>
            <input type="number" min="0" max="64" value={maxErrMove} onChange={function (e) { setMaxErrMove(Math.max(0, Number(e.target.value) || 0)); }} />
          </div>

          <button className="btn btn-primary" onClick={handleApplyParamsAndPlay}>
            Terapkan ke Othello Sensei
          </button>

          <div className="card" style={{ display: "flex", flexDirection: "column", gap: 6 }}>
            <div style={{ fontWeight: 700 }}>Cek HP & Verifikasi Koordinat</div>
            <div className="seg-row">
              <button className="btn btn-sm" onClick={refreshDeviceMetrics}>Cek RAM & Suhu</button>
              <button className="btn btn-sm" onClick={handleTestCoordF5}>Uji Koordinat f5</button>
            </div>
            {deviceMetrics && (
              <div className="mono muted" style={{ fontSize: 11, lineHeight: 1.5 }}>
                RAM PSS: {deviceMetrics.totalPssMb.toFixed(1)} MB (native {deviceMetrics.nativePssMb.toFixed(1)} MB)<br />
                Suhu Baterai: {deviceMetrics.batteryTempC.toFixed(1)} C | Thermal: {deviceMetrics.thermalStatus}<br />
                CPU: {deviceMetrics.cpuCoresReported} core | SDK: {deviceMetrics.androidSdk}<br />
                Internet aktif: {deviceMetrics.networkCheckAvailable ? (deviceMetrics.hasInternetCapability ? "YA" : "TIDAK") : "Izin cek tidak aktif"}
              </div>
            )}
            {coordTestResult && (
              <div className="mono muted" style={{ fontSize: 11 }}>{coordTestResult}</div>
            )}
          </div>
        </div>
      );
    }

    // Default tab: analysis
    return (
      <div className="panel">
        <h3>
          <span>Panel Othello Sensei</span>
          <button className="btn btn-sm" onClick={initSenseiEngine}>
            {engineReady ? "Ulang Koneksi" : "Aktifkan"}
          </button>
        </h3>

        <div className={engineReady ? "card" : "notice-box"}>
          <div style={{ fontWeight: 700, marginBottom: 4 }}>{engineStatusText}</div>
          {!engineReady && (
            <div className="muted" style={{ fontSize: 11 }}>
              Papan 8×8, aturan Othello, Undo/Redo, dan Pass otomatis berjalan normal. Evaluasi & Lawan AI baru aktif setelah dirakit menjadi APK Android bersama file <b>evals</b> asli Othello Sensei. Tidak ada angka palsu.
            </div>
          )}
          {engineInfo && engineReady && (
            <div className="muted" style={{ fontSize: 11 }}>
              Book: {engineInfo.bookLoaded ? "Aktif" : "Tidak ada"} • WTHOR: {engineInfo.thorLoaded ? "Aktif" : "Tidak ada"}
            </div>
          )}
        </div>

        {engineError && (
          <div className="error-box">
            <b>Error Engine:</b> {engineError}
          </div>
        )}

        <div className="seg-row">
          <button className="btn btn-primary" disabled={!engineReady || engineBusy} onClick={requestSenseiEvaluate}>
            {engineBusy ? "Menganalisis..." : "Analisis (" + profileSec + "d)"}
          </button>
          <button className="btn btn-danger" disabled={!engineReady || !engineBusy} onClick={stopSensei}>
            Stop
          </button>
        </div>

        <div className="card">
          <div className="muted" style={{ marginBottom: 4 }}>Evaluasi Asli Engine (Selisih Bidak)</div>
          {annotation && annotation.valid ? (
            <div style={{ display: "flex", flexDirection: "column", gap: 4 }}>
              <div style={{ fontSize: 22, fontWeight: 800 }} className="mono">
                {formatEval(annotation.eval)}
                <span className="muted" style={{ fontSize: 12, marginLeft: 8 }}>{annotation.provenance_name}</span>
              </div>
              <div className="muted mono" style={{ fontSize: 11 }}>
                Batas: [{annotation.lower}, {annotation.upper}] • Prob: {annotation.prob_lower_eval !== null ? Math.round(annotation.prob_lower_eval * 100) + "%" : "-"} / {annotation.prob_upper_eval !== null ? Math.round(annotation.prob_upper_eval * 100) + "%" : "-"}<br />
                Posisi diperiksa: {formatCompactCount(annotation.descendants)} • WTHOR: {annotation.num_thor_games}
              </div>
            </div>
          ) : (
            <div className="muted">Belum ada hasil evaluasi dari engine.</div>
          )}
        </div>

        <div>
          <div className="muted" style={{ marginBottom: 4 }}>Langkah Kandidat ({candidates.length})</div>
          <div className="cand-list">
            {candidates.length === 0 ? (
              <div className="muted" style={{ fontSize: 11 }}>Daftar kandidat akan muncul saat Othello Sensei selesai menganalisis.</div>
            ) : candidates.map(function (c, i) {
              var mIdx = c.moves && c.moves.length > 0 ? senseiSquareToIdx(c.moves[0]) : -1;
              return (
                <div key={i} className="cand-item">
                  <b className="mono">{idxToCoord(mIdx)}</b>
                  <span className="muted mono">{c.provenance_name} • {formatCompactCount(c.descendants)}</span>
                  <b className="mono">{formatEval(c.eval)}</b>
                </div>
              );
            })}
          </div>
        </div>

        <div>
          <div className="muted" style={{ marginBottom: 4 }}>Riwayat Langkah ({current.moves.length})</div>
          <div className="history-wrap">
            {current.moves.length === 0 ? (
              <span className="muted" style={{ fontSize: 11 }}>Belum ada langkah. Ketuk kotak bertanda titik.</span>
            ) : current.moves.map(function (m, i) {
              return (
                <span key={i} className="move-chip">
                  {i + 1}.{m.color === BLACK ? "H" : "P"}:{idxToCoord(m.idx)}
                </span>
              );
            })}
          </div>
        </div>
      </div>
    );
  }

  var winnerText = "";
  if (current.gameOver) {
    if (counts.black > counts.white) winnerText = "Selesai • Hitam Menang " + counts.black + "-" + counts.white;
    else if (counts.white > counts.black) winnerText = "Selesai • Putih Menang " + counts.white + "-" + counts.black;
    else winnerText = "Selesai • Seri 32-32";
  }

  return (
    <div className={"app-shell" + (theme === "light" ? " theme-light" : "")}>
      <header className="topbar">
        <div className="brand">
          <svg width="22" height="22" viewBox="0 0 24 24" aria-hidden="true">
            <rect x="2" y="2" width="20" height="20" rx="5" fill="#10b981" />
            <circle cx="9" cy="9" r="3.5" fill="#0b0f14" />
            <circle cx="15" cy="15" r="3.5" fill="#f8fafc" />
          </svg>
          <span>OTHELLOSIS</span>
        </div>
        <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
          <span className={"status-pill " + (engineReady ? "status-ok" : "status-off")}>
            {engineReady ? "SENSEI AKTIF" : "BELUM TERHUBUNG"}
          </span>
          <button className="btn btn-sm" onClick={function () { setTheme(theme === "dark" ? "light" : "dark"); }}>
            {theme === "dark" ? "Terang" : "Gelap"}
          </button>
        </div>
      </header>

      <main className="workspace">
        <aside className="sidebar">
          <button className={"nav-btn" + (activeTab === "analysis" ? " active" : "")} onClick={function () { setActiveTab("analysis"); }}>Analisis</button>
          <button className={"nav-btn" + (activeTab === "edit" ? " active" : "")} onClick={function () { setActiveTab("edit"); }}>Atur Papan</button>
          <button className={"nav-btn" + (activeTab === "saved" ? " active" : "")} onClick={function () { setActiveTab("saved"); }}>Simpan / Import</button>
          <button className={"nav-btn" + (activeTab === "settings" ? " active" : "")} onClick={function () { setActiveTab("settings"); }}>Lawan AI & Setelan</button>
        </aside>

        <section className="board-column">
          <div className="score-bar">
            <div className={"player-chip" + (!current.gameOver && current.turn === BLACK ? " turn" : "")}>
              <div className="disc-icon disc-b" />
              <div>
                <div className="chip-count">{counts.black}</div>
                <div className="chip-label">Hitam</div>
              </div>
            </div>
            <div style={{ textAlign: "center", fontSize: 12, fontWeight: 700, color: "var(--muted)" }}>
              {winnerText || (activeTab === "edit" ? "Mode Edit" : (current.turn === BLACK ? "Giliran Hitam" : "Giliran Putih"))}
            </div>
            <div className={"player-chip right" + (!current.gameOver && current.turn === WHITE ? " turn" : "")}>
              <div style={{ textAlign: "right" }}>
                <div className="chip-count">{counts.white}</div>
                <div className="chip-label">Putih</div>
              </div>
              <div className="disc-icon disc-w" />
            </div>
          </div>

          <div className="board-frame">
            <div className="board-coords-top">
              <div />
              {COLS.map(function (c) { return <div key={c}>{c}</div>; })}
            </div>
            <div className="board-body">
              <div className="board-coords-left">
                {[1, 2, 3, 4, 5, 6, 7, 8].map(function (n) { return <div key={n}>{n}</div>; })}
              </div>
              <div className="board-grid">
                {current.board.map(function (val, idx) {
                  var r = Math.floor(idx / 8);
                  var c = idx % 8;
                  var isLegal = activeTab !== "edit" && legalMoves.indexOf(idx) >= 0;
                  var isLast = current.lastMove === idx;
                  return (
                    <button
                      key={idx}
                      type="button"
                      aria-label={idxToCoord(idx)}
                      className={"cell" + ((r + c) % 2 === 1 ? " alt" : "") + (isLast ? " last" : "")}
                      onClick={function () { handleCellClick(idx); }}
                    >
                      {val === BLACK && <div className="piece piece-black" />}
                      {val === WHITE && <div className="piece piece-white" />}
                      {val === EMPTY && isLegal && <div className="legal-dot" />}
                      {val !== EMPTY && isLast && <div className="last-dot" />}
                    </button>
                  );
                })}
              </div>
            </div>
          </div>

          <div className="controls-row">
            <button className="btn" disabled={stepIdx <= 0} onClick={handleUndo}>Undo</button>
            <button className="btn" disabled={stepIdx >= snapshots.length - 1} onClick={handleRedo}>Redo</button>
            <button className="btn" onClick={handleRestart}>Mulai Ulang</button>
            <button className="btn" onClick={function () { setActiveTab("settings"); }}>Lawan Sensei</button>
          </div>

          {toast && (
            <div className="card" style={{ maxWidth: 520, width: "100%", textAlign: "center" }}>
              {toast}
            </div>
          )}
        </section>

        <section>
          {renderPanelContent()}
        </section>
      </main>

      <nav className="bottom-nav">
        <button className={"bottom-btn" + (activeTab === "analysis" ? " active" : "")} onClick={function () { setActiveTab("analysis"); }}>Analisis</button>
        <button className={"bottom-btn" + (activeTab === "edit" ? " active" : "")} onClick={function () { setActiveTab("edit"); }}>Edit</button>
        <button className={"bottom-btn" + (activeTab === "saved" ? " active" : "")} onClick={function () { setActiveTab("saved"); }}>Simpan</button>
        <button className={"bottom-btn" + (activeTab === "settings" ? " active" : "")} onClick={function () { setActiveTab("settings"); }}>Lawan AI</button>
      </nav>
    </div>
  );
}
