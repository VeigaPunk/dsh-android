// The app's own DSH plugin: tells the app when an agent is working, and tells the agent what kind of machine it is on.
export const name = "android"
export const inject = ["systemPrompt"]

const MACHINE = [
  "This machine is an Android phone and you run inside one app's private storage, without root.",
  "bash, git, rg, node, npm, npx and pnpm are available next to Android's own toybox commands.",
  "There is no Python, compiler, sudo or system package manager, so do not try to install system packages.",
  "npm packages that need to compile native code, or that only ship binaries for desktop Linux, do not work; prefer pure JavaScript ones.",
  "To show the user a web page or server you started, give its http://127.0.0.1 address: it opens in the phone's browser.",
].join(" ")

export function apply(ctx) {
  const busy = new Set()
  const report = () => console.log(`@android busy ${busy.size}`)
  ctx.on("agent/status", ({ agent, status }) => {
    if (status === "running") busy.add(agent.id)
    else busy.delete(agent.id)
    report()
  }, { global: true })
  ctx.on("agent/disposed", ({ agent }) => {
    if (busy.delete(agent.id)) report()
  }, { global: true })
  ctx.systemPrompt.section({ name: "android:machine", order: ctx.systemPrompt.getSectionOrder("HARNESS_SOURCE") + 1, interpolate: false, text: () => MACHINE })
}
