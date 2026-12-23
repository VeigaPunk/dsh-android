// A scripted stand-in for the DeepSeek API, so the app can be tested end to end without an account.
// Every "run: <command>" line of the user's message becomes one bash tool call, then a closing sentence. Usage: node llm.mjs [port]
import { createServer } from "node:http"

const text = (content) => (typeof content === "string" ? content : (content ?? []).filter((b) => b.type === "text").map((b) => b.text).join("\n"))

createServer(async (req, res) => {
  let body = ""
  for await (const chunk of req) body += chunk
  console.log(req.method, req.url, body.length)
  if (req.method !== "POST" || !req.url.endsWith("/messages")) return res.writeHead(404, { "content-type": "application/json" }).end("{}")
  const { messages, tools = [], model } = JSON.parse(body)
  if (process.env.DUMP) (await import("node:fs")).writeFileSync(process.env.DUMP, body)
  const last = messages.findLastIndex((m) => m.role === "user" && /^run: /m.test(text(m.content)))
  const commands = last < 0 ? [] : [...text(messages[last].content).matchAll(/^run: (.*)$/gm)].map((m) => m[1])
  const after = messages.slice(last + 1).flatMap((m) => (Array.isArray(m.content) ? m.content : []))
  const results = after.filter((b) => b.type === "tool_result")
  for (const r of results.slice(-1)) console.log("  result:", text(r.content).slice(0, 1500))
  const next = tools.some((t) => t.name === "bash") ? commands[results.length] : undefined
  const block = next
    ? { start: { type: "tool_use", id: `call_${Date.now()}`, name: "bash", input: {} }, delta: { type: "input_json_delta", partial_json: JSON.stringify({ command: next, description: "Test step" }) } }
    : { start: { type: "text", text: "" }, delta: { type: "text_delta", text: commands.length ? `Finished ${results.length} steps.` : "Hello from the test model." } }
  res.writeHead(200, { "content-type": "text/event-stream" })
  const send = (type, data) => res.write(`event: ${type}\ndata: ${JSON.stringify({ type, ...data })}\n\n`)
  send("message_start", { message: { id: `msg_${Date.now()}`, type: "message", role: "assistant", model, content: [], stop_reason: null, stop_sequence: null, usage: { input_tokens: 10, output_tokens: 1 } } })
  send("content_block_start", { index: 0, content_block: block.start })
  send("content_block_delta", { index: 0, delta: block.delta })
  send("content_block_stop", { index: 0 })
  send("message_delta", { delta: { stop_reason: next ? "tool_use" : "end_turn", stop_sequence: null }, usage: { output_tokens: 10 } })
  send("message_stop", {})
  res.end()
}).listen(Number(process.argv[2] ?? 8000), "127.0.0.1")
