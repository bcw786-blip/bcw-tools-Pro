// calculator.js - fully labelled calculator. Every key is one swipe stop
// with a spoken name ("plus", "equals", "square root"...). History is kept.
// Expressions are parsed by hand below - never eval().
import { el, button, announce } from "../ui.js";
import { toolScreen, statusLine } from "./common.js";

// Small safe parser: numbers, + - * / %, parentheses, unary minus.
export function evaluateExpression(expr) {
  const tokens = expr.match(/\d*\.?\d+|[+\-*/%()]/g) || [];
  if (tokens.join("") !== expr.replace(/\s/g, "")) throw new Error("Invalid expression");
  let pos = 0;
  const peek = () => tokens[pos];
  function parseExpr() {
    let v = parseTerm();
    while (peek() === "+" || peek() === "-") { const op = tokens[pos++]; const r = parseTerm(); v = op === "+" ? v + r : v - r; }
    return v;
  }
  function parseTerm() {
    let v = parseFactor();
    while (["*", "/", "%"].includes(peek())) {
      const op = tokens[pos++]; const r = parseFactor();
      if ((op === "/" || op === "%") && r === 0) throw new Error("Cannot divide by zero");
      v = op === "*" ? v * r : op === "/" ? v / r : v % r;
    }
    return v;
  }
  function parseFactor() {
    const tok = tokens[pos++];
    if (tok === undefined) throw new Error("Incomplete expression");
    if (tok === "-") return -parseFactor();
    if (tok === "+") return parseFactor();
    if (tok === "(") { const v = parseExpr(); if (tokens[pos++] !== ")") throw new Error("Missing closing bracket"); return v; }
    const n = Number(tok);
    if (Number.isNaN(n)) throw new Error("Invalid number");
    return n;
  }
  const result = parseExpr();
  if (pos !== tokens.length) throw new Error("Invalid expression");
  return result;
}

export function calculatorTool(ctx) {
  const status = statusLine();
  const display = el("p", {
    class: "big-display", role: "status", "aria-label": "Calculator display, 0", text: "0",
  });
  const historyBox = el("div", {}, el("p", { text: "No calculations yet." }));
  const history = [];
  let expr = "";

  function show() {
    display.textContent = expr || "0";
    display.setAttribute("aria-label", `Calculator display, ${expr || "0"}`);
  }
  function press(value, spoken) {
    expr += value; show(); announce(spoken || value);
  }
  function equals() {
    if (!expr) return;
    try {
      const result = evaluateExpression(expr);
      const rounded = Math.round(result * 1e10) / 1e10;
      history.unshift(`${expr} = ${rounded}`);
      historyBox.replaceChildren(
        el("p", { class: "hint", text: `History, ${history.length}` }),
        ...history.slice(0, 20).map((h) => el("p", { class: "detail-field", text: h })),
      );
      announce(`${expr} equals ${rounded}`);
      expr = String(rounded); show();
    } catch (e) { status.err(e.message); announce(e.message, true); }
  }
  function unary(label, fn) {
    try {
      const value = evaluateExpression(expr || "0");
      const result = fn(value);
      if (!Number.isFinite(result)) throw new Error("Result is not a number");
      announce(`${label} of ${value} equals ${result}`);
      expr = String(Math.round(result * 1e10) / 1e10); show();
    } catch (e) { status.err(e.message); announce(e.message, true); }
  }

  const keys = [
    ["Clear all", "C", () => { expr = ""; show(); announce("Cleared"); }],
    ["Backspace", "⌫", () => { expr = expr.slice(0, -1); show(); announce(expr || "0"); }],
    ["Open bracket", "(", () => press("(", "Open bracket")],
    ["Close bracket", ")", () => press(")", "Close bracket")],
    ["7", "7", () => press("7")], ["8", "8", () => press("8")], ["9", "9", () => press("9")],
    ["Divide", "÷", () => press("/", "Divide")],
    ["4", "4", () => press("4")], ["5", "5", () => press("5")], ["6", "6", () => press("6")],
    ["Multiply", "×", () => press("*", "Multiply")],
    ["1", "1", () => press("1")], ["2", "2", () => press("2")], ["3", "3", () => press("3")],
    ["Minus", "−", () => press("-", "Minus")],
    ["0", "0", () => press("0")],
    ["Decimal point", ".", () => press(".", "Decimal point")],
    ["Percent, remainder", "%", () => press("%", "Percent")],
    ["Plus", "+", () => press("+", "Plus")],
    ["Square root", "√", () => unary("Square root", Math.sqrt)],
    ["Square", "x²", () => unary("Square", (v) => v * v)],
    ["Plus or minus, change sign", "+/-", () => unary("Change sign", (v) => -v)],
    ["Equals", "=", equals],
  ];
  const grid = el("div", { class: "calc-grid" });
  for (const [label, visible, fn] of keys) {
    grid.append(button(label, fn, { visible, primary: label === "Equals" }));
  }
  return toolScreen(ctx, "Calculator", [
    display, status.node, grid,
    el("h3", { text: "History" }), historyBox,
    button("Clear history", () => {
      history.length = 0;
      historyBox.replaceChildren(el("p", { text: "No calculations yet." }));
      announce("History cleared");
    }),
  ]);
}
