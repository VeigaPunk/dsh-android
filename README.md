# DSH for Android

[DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) (`dsh`) 0.3.0-rc.4 in one APK. The whole agent runs on the phone: no Termux, no computer to connect to, and no server between you and DeepSeek.

This is an unofficial build. It is built on DeepSeek Harness, and it is not made or endorsed by DeepSeek.

<img src="screenshot.png" width="280" alt="DSH open on Android">

## Install

1. Download [`dsh-0.3.0-rc.4-arm64-v8a.apk`](dsh-0.3.0-rc.4-arm64-v8a.apk) on the phone and open it. Allow your browser to install apps if Android asks.
2. Open DSH. The first start unpacks the agent, which takes a moment.
3. Sign in to DeepSeek or paste an API key, then type what you want built. You can also [use an Open Design plan](#use-it-with-an-open-design-plan).

Needs a 64-bit ARM phone with Android 9 or newer and about 500 MB of space. Play Protect may warn that the app was built for an older version of Android; [this is why](#why-it-targets-an-older-android).

## Use it with an Open Design plan

DSH also works with other model providers. [Open Design](https://go.open-design.ai/?utm_source=affiliate&utm_medium=creator&utm_campaign=affiliate_evergreen&utm_content=aff_043) plans include coding models, DeepSeek's among them, behind one API key. That is a referral link: we may earn a commission if you subscribe, at no extra cost to you.

1. Subscribe, then create a key at [open-design.ai/cloud/api-keys](https://open-design.ai/cloud/api-keys). It starts with `sk-amr-`.
2. In DSH, open Settings, then Models, then Add model provider, and choose Custom model API.
3. Fill in the form and leave the API protocol on OpenAI Chat Completions:

| Field | Value |
|---|---|
| Provider ID | `opendesign` |
| Display name | `Open Design` |
| Base URL | `https://amr-link.open-design.ai/v1` |
| API key | your key |

4. Press Fetch available models, keep the ones you want, and press Update list. Then press Create provider.
5. Pick one of the new models, such as `deepseek-v4.1-flash`, for your session.

Which models you can use, and how much, depends on your plan.

These steps were tested with DSH 0.3.0-rc.4 on a computer, in a phone-sized window, against a stand-in for Open Design's API. They have not yet been tried on a phone or with a real key. [Open an issue](https://github.com/VeigaPunk/dsh-android/issues) if something does not match.

### Em português

O DSH também funciona com outros provedores de modelos. Os planos do [Open Design](https://go.open-design.ai/?utm_source=affiliate&utm_medium=creator&utm_campaign=affiliate_evergreen&utm_content=aff_043) incluem modelos de programação, entre eles os da DeepSeek, com uma única chave de API. Esse é um link de indicação: podemos receber uma comissão se você assinar, sem custo extra para você.

1. Assine e crie uma chave em [open-design.ai/cloud/api-keys](https://open-design.ai/cloud/api-keys). Ela começa com `sk-amr-`.
2. No DSH, abra Settings, depois Models, depois Add model provider, e escolha Custom model API.
3. Preencha o formulário com os valores da tabela acima e deixe o protocolo em OpenAI Chat Completions.
4. Toque em Fetch available models, escolha os modelos e toque em Update list. Depois toque em Create provider.
5. Escolha um dos novos modelos na sua sessão, como `deepseek-v4.1-flash`.

Os modelos e os limites dependem do seu plano. Os passos foram testados em um computador com um servidor de teste, ainda não em um celular nem com uma chave real.

## The agent has full access inside the app

On a computer, DSH limits which files a command may change with a sandbox made for Linux, macOS or Windows. It has none for Android, and refuses to run commands when its sandbox is on. So this app starts DSH with the **full access** permission: it runs commands and changes files without asking first.

What still limits it is Android itself. An app without root can only reach its own private storage, so the agent cannot touch your photos, messages or other apps. If you give the app the Storage permission, it can also change everything in shared storage. It can always use the network. Keep the only copy of important work somewhere else, such as a git remote.

## What is inside

| Part | What it is | Origin |
|---|---|---|
| Agent and interface | DeepSeek Harness 0.3.0-rc.4, its web interface shown in Android's WebView | published npm package, [repacked](harness/pack.sh) |
| `node` | Node 24.24.0 compiled for Android | upstream source and [Termux's patches](native/patches/node.patch) |
| `bash` | bash 5.3.15 | upstream source, [three lines changed](native/patches/bash.patch) |
| `git` | git 2.98.0, without curl, OpenSSL, Perl or Python | upstream source, unchanged |
| `rg` | ripgrep 15.1.0, which DSH uses for search | upstream source, unchanged |
| `npm`, `npx`, `pnpm` | npm 11.21.3 and pnpm 11.28.5 | published npm packages |
| The app | [`Main.java`](src/dev/veigapunk/dsh/Main.java), [`Agent.java`](src/dev/veigapunk/dsh/Agent.java) and [`Download.java`](src/dev/veigapunk/dsh/Download.java) | this repository |
| HTTPS for git | [`git-remote-https.mjs`](assets/bin/git-remote-https.mjs), on the Node that is already there | this repository |

The app uses no AndroidX, no Kotlin, no Gradle and no other library. It adds no analytics, ads or updater of its own.

`harness/pack.sh` makes these changes to the published package:

- The terminal and file lock add-ons are compiled for Android, and one small add-on is replaced by a Node option.
- The terminal panel is allowed on Android, where DSH refuses to open it.
- A small preloaded library ([`compat.c`](native/compat.c)) supplies two things Android lacks: `/usr/bin/env` in scripts, and the hard links DSH uses to save sessions.
- Images are handled by sharp's WebAssembly build.
- Left out because they have no Android build: opening Office documents and offline speech recognition.
- [`android.mjs`](harness/android.mjs) tells the agent that it is on a phone, and tells the app when an agent is working.

## Good to know

- `git`, `rg`, `node`, `npm`, `npx` and `pnpm` work in the agent's shell and in the terminal panel, next to Android's own commands. There is no compiler, Python or package manager for system packages.
- npm packages that compile native code, or that only ship programs for desktop Linux, do not work.
- Projects live in the app's private storage, and uninstalling the app deletes them. Push them somewhere with git.
- The agent keeps running while you use other apps, and a notification shows that it is on. It keeps the processor awake only while an agent is working. Press Stop in the notification to end it.
- The local server listens only on the phone itself and needs a token that changes on every start, so other apps cannot use it.
- This DSH version reports no usage statistics to DeepSeek from its web interface. If you press a feedback button on an answer, DSH sends that feedback, which can include the conversation.
- git saves HTTPS passwords unencrypted in the app's private storage.

### What has been tested

The full app ran on an Android 17 emulator: agent runs, git, the terminal, downloads and an update over an older build. The ARM programs in the APK ran a full agent session under emulation, against Android 9's system libraries. Both used a scripted model. The app has not yet been tried on a physical phone or with the real DeepSeek API.

### Why it targets an older Android

Apps that target Android 10 or newer cannot run programs from their own storage. That would break ordinary agent work: running a script it just wrote, or a tool from an npm package. The app therefore targets Android 9, as Termux does. It still runs on current Android versions.

## Build it

`make.sh` builds every part from source and signs the result with your key. It needs the Android SDK and NDK, a JDK, clang 19 or newer, ninja, Python, Rust, and Node with npm.

```sh
export ANDROID_HOME=… KEYSTORE=release.p12 KEYSTORE_PASSWORD_FILE=password
./make.sh          # arm64 phones
./make.sh x64      # emulators
```

To try the app without an account, run `node test/llm.mjs` on your computer, then `adb reverse tcp:8000 tcp:8000`, and put `DEEPSEEK_BASE_URL=http://127.0.0.1:8000/v1` in `~/.dsh/.env` on the phone.

## Licences

The code in this repository is MIT. DeepSeek Harness is MIT, Node is MIT with [other components](licenses/node.txt), ripgrep is MIT or Unlicense, bash is GPL-3.0 and git is GPL-2.0. The APK runs bash and git as separate programs. Their complete sources are the unmodified [git v2.98.0](https://github.com/git/git/tree/v2.98.0) and [bash 5.3 with its official patches](https://archive.ubuntu.com/ubuntu/pool/main/b/bash/), plus the patch and build scripts in [`native/`](native). The full texts are in [`licenses/`](licenses).
