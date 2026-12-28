"use strict";
const canvas = document.querySelector("#screen");
const status = document.querySelector("#status");
const back = document.querySelector("#back");
const context = canvas.getContext("2d", { alpha: false });
const client = crypto.randomUUID();
let decoder, configuration, waitingForKey = true, live = false;
let pointerId = null, lastPoint = null, nextMove = null, moveFrame = 0;
let sendQueue = Promise.resolve();

function showStatus(message, connected = false) {
  live = connected;
  status.textContent = message;
  status.dataset.live = String(connected);
  back.disabled = !connected;
}

function clearDecoder() {
  if (decoder && decoder.state !== "closed") decoder.close();
  decoder = null;
  waitingForKey = true;
}

function codecId(data) {
  for (let i = 2; i + 4 < data.length; i++) {
    if (data[i] === 1 && data[i - 1] === 0 && data[i - 2] === 0 && (data[i + 1] & 31) === 7) {
      return "avc1." + Array.from(data.subarray(i + 2, i + 5), byte => byte.toString(16).padStart(2, "0")).join("");
    }
  }
  throw new Error("无法读取 Android 视频编码参数");
}

function decodeBase64(text) {
  return typeof Uint8Array.fromBase64 === "function"
    ? Uint8Array.fromBase64(text) : Uint8Array.from(atob(text), char => char.charCodeAt(0));
}

function createDecoder() {
  const instance = new VideoDecoder({
    output(frame) {
      try {
        if (canvas.width !== frame.displayWidth || canvas.height !== frame.displayHeight) {
          canvas.width = frame.displayWidth;
          canvas.height = frame.displayHeight;
        }
        canvas.parentElement.style.setProperty("--ratio", String(canvas.width / canvas.height));
        context.drawImage(frame, 0, 0);
        if (!live) showStatus("Android 画面已连接", true);
      } finally { frame.close(); }
    },
    error(error) {
      console.error(error);
      clearDecoder();
      showStatus("正在恢复 Android 视频…");
    }
  });
  instance.configure({ codec: codecId(configuration), optimizeForLatency: true });
  return instance;
}

function send(type, point = {}) {
  sendQueue = sendQueue.then(async () => {
    const response = await fetch("/input", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ client, type, ...point }),
      signal: AbortSignal.timeout(3000)
    });
    if (!response.ok) throw new Error(await response.text());
  }).catch(error => {
    console.error(error);
    releasePointer();
    if (!live) return;
    status.textContent = "操作未送达，请重新点击";
  });
}

function point(event) {
  const bounds = canvas.getBoundingClientRect();
  return { x: (event.clientX - bounds.left) / bounds.width, y: (event.clientY - bounds.top) / bounds.height };
}

function flushMove() {
  if (moveFrame) cancelAnimationFrame(moveFrame);
  moveFrame = 0;
  if (nextMove) send("move", nextMove);
  nextMove = null;
}

function releasePointer() {
  if (moveFrame) cancelAnimationFrame(moveFrame);
  moveFrame = 0;
  nextMove = null;
  pointerId = null;
}

canvas.addEventListener("pointerdown", event => {
  if (!live || event.button !== 0 || pointerId !== null) return;
  event.preventDefault();
  pointerId = event.pointerId;
  lastPoint = point(event);
  canvas.setPointerCapture(pointerId);
  send("down", lastPoint);
});

canvas.addEventListener("pointermove", event => {
  if (event.pointerId !== pointerId) return;
  nextMove = lastPoint = point(event);
  if (!moveFrame) moveFrame = requestAnimationFrame(flushMove);
});

for (const type of ["pointerup", "pointercancel", "lostpointercapture"]) {
  canvas.addEventListener(type, event => {
    if (event.pointerId !== pointerId) return;
    flushMove();
    send("up", type === "pointerup" ? point(event) : lastPoint);
    releasePointer();
  });
}

back.addEventListener("click", () => send("back"));

if (!("VideoDecoder" in window)) {
  showStatus("当前浏览器无法解码投屏，请用 Chrome 或 Edge 打开本机链接");
} else {
  const stream = new EventSource("/stream?client=" + client);
  stream.addEventListener("display", event => {
    clearDecoder();
    configuration = null;
    releasePointer();
    const { width, height } = JSON.parse(event.data);
    canvas.width = width;
    canvas.height = height;
    canvas.parentElement.style.setProperty("--ratio", String(width / height));
    showStatus("正在接收 Android 画面…");
  });
  stream.addEventListener("config", event => {
    clearDecoder();
    configuration = decodeBase64(JSON.parse(event.data));
  });
  stream.addEventListener("frame", event => {
    if (!configuration) return;
    const { key, time, data } = JSON.parse(event.data);
    if (waitingForKey && !key) return;
    try {
      if (!decoder) decoder = createDecoder();
      const frame = decodeBase64(data);
      let bytes = frame;
      if (key) {
        bytes = new Uint8Array(configuration.length + frame.length);
        bytes.set(configuration);
        bytes.set(frame, configuration.length);
      }
      decoder.decode(new EncodedVideoChunk({ type: key ? "key" : "delta", timestamp: time, data: bytes }));
      waitingForKey = false;
    } catch (error) {
      console.error(error);
      clearDecoder();
      showStatus("正在等待可解码的 Android 画面…");
    }
  });
  stream.addEventListener("offline", () => {
    releasePointer();
    showStatus("Android 已断开，请重新启动本机投屏");
  });
  stream.onerror = () => {
    clearDecoder();
    configuration = null;
    releasePointer();
    showStatus("正在重新连接本机投屏…");
  };
}
