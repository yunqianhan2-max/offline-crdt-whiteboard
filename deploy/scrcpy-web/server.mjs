import { execFile, spawn } from "node:child_process";
import { randomInt } from "node:crypto";
import { once } from "node:events";
import { access, readFile } from "node:fs/promises";
import { createServer } from "node:http";
import { connect } from "node:net";
import { resolve } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { parseArgs, promisify } from "node:util";

const run = promisify(execFile);
const { values } = parseArgs({ options: {
  "scrcpy-server": { type: "string" },
  device: { type: "string" },
  adb: { type: "string", default: "adb" },
  port: { type: "string", default: "18788" },
  help: { type: "boolean", short: "h" }
} });

if (values.help || !values["scrcpy-server"]) {
  console.log("node server.mjs --scrcpy-server <scrcpy-server> [--device <序列号>] [--adb <路径>] [--port <端口>]");
  process.exit(values.help ? 0 : 1);
}

const adbPath = values.adb;
const jar = resolve(values["scrcpy-server"]);
const host = "127.0.0.1";
const port = Number(values.port);
if (!Number.isInteger(port) || port < 1024 || port > 65535) throw new Error("端口必须是 1024 到 65535 的整数");
const origin = `http://${host}:${port}`;
const version = "5.2";
const session = randomInt(0x80000000).toString(16).padStart(8, "0");
const deviceJar = `/data/local/tmp/coboard-stream-${session}.jar`;
const adbOptions = { timeout: 15000, windowsHide: true };
let device = values.device;
const adb = (...args) => run(adbPath, ["-s", device, ...args], adbOptions);
const clients = new Map();
let forward, processOnDevice, video, control, stopping = false, jarPushed = false;
let dimensions = null, config = null, frames = [];
let videoBuffer = Buffer.alloc(0), codecRead = false, activeTouch = null;
let lastFrameBytes = 0;

const assets = {
  "/": ["text/html; charset=utf-8", await readFile(new URL("./index.html", import.meta.url))],
  "/stream.js": ["text/javascript; charset=utf-8", await readFile(new URL("./stream.js", import.meta.url))]
};

function event(name, data) {
  return `event: ${name}\ndata: ${JSON.stringify(data)}\n\n`;
}

function broadcast(message) {
  for (const response of clients.values()) {
    if (response.writableLength > 2 * 1024 * 1024) response.destroy();
    else response.write(message);
  }
}

function acceptVideo(chunk) {
  videoBuffer = Buffer.concat([videoBuffer, chunk]);
  if (!codecRead) {
    if (videoBuffer.length < 4) return;
    if (videoBuffer.toString("ascii", 0, 4) !== "h264") throw new Error("Android 没有返回 H.264 视频");
    videoBuffer = videoBuffer.subarray(4);
    codecRead = true;
  }
  while (videoBuffer.length >= 12) {
    const flags = videoBuffer[0];
    // scrcpy 5.2 prefixes each capture session with its display dimensions.
    if (flags & 0x80) {
      releaseTouch();
      dimensions = { width: videoBuffer.readUInt32BE(4), height: videoBuffer.readUInt32BE(8) };
      if (!dimensions.width || !dimensions.height || Math.max(dimensions.width, dimensions.height) > 4096) {
        throw new Error("Android 返回的画面尺寸无效");
      }
      videoBuffer = videoBuffer.subarray(12);
      config = null;
      frames = [];
      lastFrameBytes = 0;
      broadcast(event("display", dimensions));
      continue;
    }

    const size = videoBuffer.readUInt32BE(8);
    if (!size || size > 4 * 1024 * 1024) throw new Error("Android 视频包长度无效");
    if (videoBuffer.length < 12 + size) break;
    const time = Number(videoBuffer.readBigUInt64BE(0) & ((1n << 61n) - 1n));
    const bytes = videoBuffer.subarray(12, 12 + size);
    videoBuffer = videoBuffer.subarray(12 + size);
    if (flags & 0x40) {
      config = event("config", bytes.toString("base64"));
      frames = [];
      lastFrameBytes = 0;
      broadcast(config);
      continue;
    }
    const key = Boolean(flags & 0x20);
    const frame = event("frame", { time, key, data: bytes.toString("base64") });
    if (key) {
      frames = [];
      lastFrameBytes = 0;
    }
    if (key || frames.length) {
      lastFrameBytes += frame.length;
      frames.push(frame);
      if (lastFrameBytes > 4 * 1024 * 1024) frames = [];
    }
    broadcast(frame);
  }
}

function touch(action, x, y) {
  const message = Buffer.alloc(32);
  message[0] = 2;
  message[1] = action;
  // Positive scrcpy pointer IDs are touch pointers, rather than Android mouse events.
  message.writeBigInt64BE(0n, 2);
  message.writeInt32BE(x, 10);
  message.writeInt32BE(y, 14);
  message.writeUInt16BE(dimensions.width, 18);
  message.writeUInt16BE(dimensions.height, 20);
  message.writeUInt16BE(action === 1 ? 0 : 0xffff, 22);
  control.write(message);
}

function releaseTouch() {
  if (!activeTouch) return;
  if (dimensions && control && !control.destroyed) touch(1, activeTouch.x, activeTouch.y);
  activeTouch = null;
}

function back() {
  const message = Buffer.alloc(28);
  message.writeUInt32BE(4, 2);
  message[15] = 1;
  message.writeUInt32BE(4, 16);
  control.write(message);
}

function reply(response, status, message) {
  response.writeHead(status, { "Content-Type": "text/plain; charset=utf-8" });
  response.end(message);
}

function sameOrigin(request) {
  return request.headers.host === `${host}:${port}` &&
    (!request.headers.origin || request.headers.origin === origin) &&
    request.headers["sec-fetch-site"] !== "cross-site";
}

async function input(request, response) {
  if (request.headers.origin !== origin || request.headers["content-type"] !== "application/json") {
    return reply(response, 403, "请从本机投屏页面操作");
  }
  if (!dimensions || !control || control.destroyed) return reply(response, 503, "Android 连接已断开");
  let text = "";
  for await (const part of request) {
    text += part;
    if (text.length > 1024) return reply(response, 413, "输入过长");
  }
  let command;
  try { command = JSON.parse(text); } catch { return reply(response, 400, "无效操作"); }
  if (!command || !clients.has(command.client)) return reply(response, 403, "请先连接画面");
  if (command.type === "back") {
    if (activeTouch && activeTouch.client !== command.client) return reply(response, 409, "另一窗口正在操作");
    releaseTouch();
    back();
    return reply(response, 200, "OK");
  }
  if (!["down", "move", "up"].includes(command.type) ||
      !Number.isFinite(command.x) || !Number.isFinite(command.y)) return reply(response, 400, "无效触控");
  if ((command.type !== "down" && activeTouch?.client !== command.client) ||
      (activeTouch && activeTouch.client !== command.client)) return reply(response, 409, "触控已结束或另一窗口正在操作");
  const x = Math.min(dimensions.width - 1, Math.max(0, Math.floor(command.x * dimensions.width)));
  const y = Math.min(dimensions.height - 1, Math.max(0, Math.floor(command.y * dimensions.height)));
  if (command.type === "down") releaseTouch();
  touch({ down: 0, up: 1, move: 2 }[command.type], x, y);
  activeTouch = command.type === "up" ? null : { client: command.client, x, y };
  reply(response, 200, "OK");
}

const server = createServer(async (request, response) => {
  try {
    if (!sameOrigin(request)) return reply(response, 403, "此页面只在本机使用");
    const url = new URL(request.url, origin);
    if (request.method === "GET" && Object.hasOwn(assets, url.pathname)) {
      const [type, data] = assets[url.pathname];
      response.writeHead(200, { "Content-Type": type, "Cache-Control": "no-store",
        "X-Content-Type-Options": "nosniff", "Cross-Origin-Resource-Policy": "same-origin",
        "Content-Security-Policy": "default-src 'self'; style-src 'unsafe-inline'; frame-ancestors 'none'" });
      return response.end(data);
    }
    if (request.method === "GET" && url.pathname === "/stream") {
      const id = url.searchParams.get("client");
      if (!id || !/^[a-f0-9-]{36}$/.test(id)) return reply(response, 400, "无效连接");
      clients.get(id)?.destroy();
      response.writeHead(200, { "Content-Type": "text/event-stream", "Cache-Control": "no-store",
        "X-Content-Type-Options": "nosniff", "Cross-Origin-Resource-Policy": "same-origin" });
      response.write(": ready\n\n");
      clients.set(id, response);
      const heartbeat = setInterval(() => response.write(": ping\n\n"), 12000);
      response.on("close", () => {
        clearInterval(heartbeat);
        if (clients.get(id) !== response) return;
        clients.delete(id);
        if (activeTouch?.client === id) releaseTouch();
      });
      if (dimensions) response.write(event("display", dimensions));
      if (config) response.write(config);
      for (const frame of frames) response.write(frame);
      return;
    }
    if (request.method === "POST" && url.pathname === "/input") return await input(request, response);
    reply(response, 404, "找不到页面");
  } catch (error) {
    console.error(error.message);
    if (!response.headersSent) reply(response, 500, "请求失败");
    else response.destroy();
  }
});

function openSocket() {
  const socket = connect({ host, port: forward });
  socket.on("error", () => {});
  return socket;
}

async function awaitVideo() {
  for (let attempt = 0; attempt < 50; attempt++) {
    if (processOnDevice.exitCode !== null) throw new Error("scrcpy 未能在 Android 设备启动");
    const socket = openSocket();
    try {
      const [first] = await once(socket, "data", { signal: AbortSignal.timeout(600) });
      socket.pause();
      if (first[0] !== 0) throw new Error("scrcpy 握手失败");
      return { socket, first: first.subarray(1) };
    } catch {
      socket.destroy();
      await delay(100);
    }
  }
  throw new Error("等待 Android 视频连接超时");
}

async function shutdown(error) {
  if (stopping) return;
  stopping = true;
  if (error) console.error(error.message);
  releaseTouch();
  for (const client of clients.values()) client.end(event("offline", "Android 已断开"));
  if (server.listening) server.close();
  video?.destroy();
  control?.destroy();
  processOnDevice?.kill();
  if (forward) await adb("forward", "--remove", `tcp:${forward}`).catch(() => {});
  if (jarPushed) await adb("shell", "rm", "-f", deviceJar).catch(() => {});
  process.exitCode = error ? 1 : 0;
}

try {
  await access(jar);
  if (!device) {
    const { stdout } = await run(adbPath, ["devices"], adbOptions);
    const online = [...stdout.matchAll(/^(\S+)\s+device\r?$/gm)].map(match => match[1]);
    if (online.length !== 1) throw new Error("请连接并授权一台 Android 设备，或用 --device 指定设备序列号");
    [device] = online;
  }
  if ((await adb("get-state")).stdout.trim() !== "device") throw new Error("请选择一台已授权的 Android 设备");
  server.listen(port, host);
  await once(server, "listening");
  await adb("push", jar, deviceJar);
  jarPushed = true;
  forward = Number((await adb("forward", "tcp:0", `localabstract:scrcpy_${session}`)).stdout.trim());
  if (!Number.isInteger(forward) || forward < 1 || forward > 65535) throw new Error("无法建立 ADB 本机转发");
  processOnDevice = spawn(adbPath, ["-s", device, "shell", `CLASSPATH=${deviceJar}`,
    "app_process", "/", "com.genymobile.scrcpy.Server", version, `scid=${session}`, "log_level=warn",
    "tunnel_forward=true", "audio=false", "control=true", "send_device_meta=false",
    "clipboard_autosync=false", "max_size=1280", "max_fps=30", "video_bit_rate=2500000",
    "video_codec_options=i-frame-interval=1"],
  { windowsHide: true, stdio: ["ignore", "pipe", "pipe"] });
  processOnDevice.stdout.pipe(process.stdout, { end: false });
  processOnDevice.stderr.pipe(process.stderr, { end: false });
  processOnDevice.on("error", shutdown);
  processOnDevice.on("exit", () => shutdown(new Error("Android 投屏会话已结束")));
  const connection = await awaitVideo();
  video = connection.socket;
  control = openSocket();
  await once(control, "connect");
  control.resume();
  control.on("close", () => shutdown(new Error("Android 控制连接已关闭")));
  video.on("close", () => shutdown(new Error("Android 视频连接已关闭")));
  video.on("data", chunk => { try { acceptVideo(chunk); } catch (error) { shutdown(error); } });
  acceptVideo(connection.first);
  video.resume();
  console.log(`CoBoard 原版投屏 ${origin}/`);
  process.once("SIGINT", () => shutdown());
  process.once("SIGTERM", () => shutdown());
} catch (error) {
  await shutdown(error);
}
