import "./senseiBridgeAdapter.js";
import "./index.css";
import React from "react";
import { createRoot } from "react-dom/client";
import App from "./App.jsx";

class ErrorBoundary extends React.Component {
  constructor(props) {
    super(props);
    this.state = { hasError: false, message: "" };
  }
  static getDerivedStateFromError(error) {
    return {
      hasError: true,
      message: error && error.message ? error.message : String(error)
    };
  }
  componentDidCatch(error) {
    console.error("OTHELLOSIS UI Error:", error);
  }
  render() {
    if (this.state.hasError) {
      return (
        <div style={{ padding: 24, fontFamily: "system-ui, sans-serif", color: "#fff", background: "#111827", minHeight: "100vh" }}>
          <h2 style={{ marginTop: 0, color: "#f87171" }}>Terjadi Error Tampilan</h2>
          <p style={{ color: "#d1d5db", wordBreak: "break-word" }}>{this.state.message}</p>
          <button
            onClick={function () { window.location.reload(); }}
            style={{ marginTop: 12, padding: "10px 16px", background: "#10b981", color: "#052e16", border: "none", borderRadius: 8, fontWeight: 700 }}
          >
            Muat Ulang
          </button>
        </div>
      );
    }
    return this.props.children;
  }
}

var rootEl = document.getElementById("root");
createRoot(rootEl).render(
  <ErrorBoundary>
    <App />
  </ErrorBoundary>
);
