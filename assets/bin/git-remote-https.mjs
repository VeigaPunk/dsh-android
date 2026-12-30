// Git's HTTPS transport on the Node runtime that is already here, so the app carries no curl and no second TLS library.
// Fetch uses protocol v2 (stateless-connect); push drives `git send-pack --stateless-rpc`.
import { spawn } from "node:child_process"
import { once } from "node:events"

const url = new URL(process.argv[3] ?? process.argv[2])
const git = (args) => {
  const child = spawn("git", args, { stdio: ["pipe", "pipe", "inherit"] })
  return { child, exited: once(child, "close").then(([code]) => code) }
}
const die = (message) => {
  console.error(`fatal: ${message}`)
  process.exit(128)
}

let login = url.username || url.password ? { username: decodeURIComponent(url.username), password: decodeURIComponent(url.password) } : null
url.username = url.password = ""
const base = url.href.replace(/\/$/, "")

async function credential(action, fields = {}) {
  const lines = Object.entries({ protocol: url.protocol.slice(0, -1), host: url.host, path: url.pathname.slice(1), ...fields })
  const input = lines.map(([k, v]) => `${k}=${v}\n`).join("") + "\n"
  const { child, exited } = git(["credential", action])
  child.stdin.end(input)
  let text = ""
  for await (const chunk of child.stdout.setEncoding("utf8")) text += chunk
  if ((await exited) !== 0) die(`no credentials for ${url.host}`)
  return Object.fromEntries(text.split("\n").filter(Boolean).map((l) => [l.slice(0, l.indexOf("=")), l.slice(l.indexOf("=") + 1)]))
}

const IDLE_TIMEOUT_MS = 120_000

async function request(path, init = {}) {
  const controller = new AbortController()
  let timer = null
  const clearIdle = () => {
    if (timer !== null) {
      clearTimeout(timer)
      timer = null
    }
  }
  const resetIdle = () => {
    clearIdle()
    timer = setTimeout(() => {
      timer = null
      controller.abort()
      die(`${base} timed out`)
    }, IDLE_TIMEOUT_MS)
  }
  const attempt = async () => {
    resetIdle()
    try {
      const response = await fetch(base + path, {
        ...init,
        signal: controller.signal,
        headers: {
          "User-Agent": "git/dsh-android",
          ...init.headers,
          ...(login && { Authorization: "Basic " + Buffer.from(`${login.username}:${login.password}`).toString("base64") }),
        },
      })
      resetIdle()
      return response
    } catch (error) {
      clearIdle()
      if (controller.signal.aborted) die(`${base} timed out`)
      throw error
    }
  }
  let response
  try {
    response = await attempt()
    if (response.status === 401 && !init.body) {
      clearIdle()
      login = await credential("fill", login ? { username: login.username } : {})
      response = await attempt()
      clearIdle()
      await credential(response.status === 401 ? "reject" : "approve", login)
    }
    if (!response.ok) die(`${base}: HTTP ${response.status} ${response.statusText}`)
  } catch (error) {
    clearIdle()
    throw error
  }

  // Wrap the body so every consumer resets the idle timer on each chunk and clears it when done.
  resetIdle()
  const reader = response.body ? response.body.getReader() : null
  let finished = false
  const body = (async function* () {
    try {
      for (; reader; ) {
        const { done, value } = await reader.read()
        if (done) {
          finished = true
          break
        }
        resetIdle()
        yield value
      }
    } catch (error) {
      if (controller.signal.aborted) die(`${base} timed out`)
      throw error
    } finally {
      clearIdle()
      if (!finished && reader) await reader.cancel().catch(() => {})
    }
  })()
  return {
    ok: response.ok,
    status: response.status,
    statusText: response.statusText,
    headers: response.headers,
    body,
    arrayBuffer: async () => {
      const chunks = []
      for await (const chunk of body) chunks.push(Buffer.from(chunk))
      return Buffer.concat(chunks)
    },
  }
}

// A buffered reader over git's packet-line framing.
function reader(stream) {
  const source = (async function* () { yield* stream })()
  let buffer = Buffer.alloc(0)
  const need = async (n) => {
    while (buffer.length < n) {
      const { done, value } = await source.next()
      if (done) return false
      buffer = Buffer.concat([buffer, value])
    }
    return true
  }
  const take = (n) => {
    const out = buffer.subarray(0, n)
    buffer = buffer.subarray(n)
    return out
  }
  return {
    async line() {
      for (let at; ; ) {
        if ((at = buffer.indexOf(10)) >= 0) return take(at + 1).toString().trimEnd()
        if (!(await need(buffer.length + 1))) return null
      }
    },
    // One packet as { head, body }, where body is null for flush and the other special packets.
    async packet() {
      if (!(await need(4))) return null
      const length = parseInt(buffer.subarray(0, 4).toString(), 16)
      if (Number.isNaN(length)) die("malformed packet")
      if (length < 4) return { head: take(4), body: null, flush: length === 0 }
      if (!(await need(length))) die("connection closed early")
      return { head: take(4), body: take(length - 4) }
    },
    async rest() {
      while (await need(buffer.length + 1));
      return take(buffer.length)
    },
  }
}

// Git closes the pipe when it has what it needs; that is the end of the job, not an error.
process.stdout.on("error", () => process.exit(0))
const send = (stream, data) => new Promise((resolve) => stream.write(data, resolve))
const write = (data) => send(process.stdout, data)

async function advertisement(service, headers) {
  const response = await request(`/info/refs?service=${service}`, { headers })
  if (!response.headers.get("content-type")?.includes(`x-${service}-advertisement`)) die(`${base} is not a git repository`)
  const body = Buffer.from(await response.arrayBuffer())
  if (body.subarray(4, 14).toString() !== "# service=") return body
  return body.subarray(parseInt(body.subarray(0, 4).toString(), 16) + 4)
}

const post = (service, body, headers) =>
  request(`/${service}`, {
    method: "POST",
    body,
    headers: { "Content-Type": `application/x-${service}-request`, Accept: `application/x-${service}-result`, ...headers },
  })

async function connect(service) {
  const v2 = { "Git-Protocol": "version=2" }
  const refs = await advertisement(service, v2)
  if (!refs.subarray(4, 13).equals(Buffer.from("version 2"))) die(`${url.host} does not support git protocol v2`)
  await write("\n")
  await write(refs)
  for (;;) {
    const parts = []
    for (let packet; ; ) {
      packet = await stdin.packet()
      if (!packet) return
      parts.push(packet.head, packet.body ?? Buffer.alloc(0))
      if (packet.flush) break
    }
    const response = await post(service, Buffer.concat(parts), v2)
    for await (const chunk of response.body) await write(chunk)
    await write("0002")
  }
}

let remoteRefs
async function list() {
  remoteRefs = await advertisement("git-receive-pack")
  const packets = reader([remoteRefs])
  let out = ""
  for (let packet; (packet = await packets.packet())?.body; ) {
    const [hash, name] = packet.body.toString().split("\0")[0].trim().split(" ")
    if (name && name !== "capabilities^{}" && !name.startsWith(".have")) out += `${hash} ${name}\n`
  }
  await write(out + "\n")
}

const flags = new Set()
async function push(specs) {
  const service = "git-receive-pack"
  const framed = specs.map((s) => (Buffer.byteLength(s) + 4).toString(16).padStart(4, "0") + s).join("") + "0000"
  const { child, exited } = git(["send-pack", "--stateless-rpc", "--helper-status", "--thin", ...flags, "--stdin", base])
  await send(child.stdin, framed)
  await send(child.stdin, remoteRefs)
  const out = reader(child.stdout)
  for (let packet; (packet = await out.packet())?.body; ) {
    const parts = []
    for (; packet?.body; packet = await out.packet()) parts.push(packet.body)
    const response = await post(service, Buffer.concat(parts))
    await send(child.stdin, Buffer.from(await response.arrayBuffer()))
  }
  child.stdin.end()
  await write(Buffer.concat([await out.rest(), Buffer.from("\n")]))
  await exited
}

const stdin = reader(process.stdin)
for (let line; (line = await stdin.line()) !== null; ) {
  const [command, ...args] = line.split(" ")
  if (line === "") break
  if (command === "capabilities") await write("stateless-connect\npush\noption\n\n")
  else if (command === "option") {
    const [name, value] = args
    const flag = { "dry-run": "--dry-run", atomic: "--atomic" }[name]
    if (flag && value === "true") flags.add(flag)
    await write(flag || ["progress", "verbosity"].includes(name) ? "ok\n" : "unsupported\n")
  } else if (command === "stateless-connect") {
    await connect(args[0])
    break
  } else if (command === "list") await list()
  else if (command === "push") {
    const specs = [line.slice(5)]
    while ((line = await stdin.line())) specs.push(line.slice(5))
    await push(specs)
  } else die(`unsupported command: ${command}`)
}
process.exit(0)
