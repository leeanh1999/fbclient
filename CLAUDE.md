# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A "cloud phone" Facebook client for old J2ME phones (Nokia E6 / S60). The phone app is a thin
client that only shows images and forwards input; a Node server drives headless Chromium
(Playwright), renders facebook.com and returns screenshots.

```
[J2ME phone: client/] --HTTP /a, /img, /vs, /v/--> [server/server.js + Chromium] --> facebook.com
```

`README.md` is the protocol spec (ops, query params, `X-*` response headers, key map). Keep it in
sync when changing the wire protocol, because both sides must agree.

## Commands

No test suite or linter exists. CI smoke-tests the Docker image (`.github/workflows/docker.yml`)
and checks the J2ME bytecode (`.github/workflows/j2me.yml`).

Server (`server/`, Node 22, single file `server.js`):
```sh
cd server && npm install && npm start          # :8080
npx playwright install chromium                 # if Google Chrome is missing (or set CHANNEL=)
HOME_URL='data:text/html,<h1>x</h1>' npm start  # test without Facebook, like CI does
curl -D- -o f.jpg 'http://127.0.0.1:8080/a?id=dev&w=240&h=320&ov=100'   # fetch one frame
```
Running locally (no `NODE_ENV=production`), set `PROXY=socks5://host:port` to route Chromium and
yt-dlp through a proxy (e.g. where Facebook is blocked). Production/Docker always connects directly.

Client (`client/`, run from repo root, Git Bash on Windows):
```sh
bash client/build.sh                 # real phones -> client/build/FbClient(-bb).jar (JDK 11+, Maven: ECJ+ProGuard)
sh client/build-emu.sh               # emulators only -> client/dist/ (JDK + python, offline, stubs)
OUT=dist-new sh client/build-emu.sh  # when the emulator locks dist/FbClient.jar
VERSION=1.2.3 bash client/build.sh
```
The jar carries no server address: on its first start the app asks for it (a text box until one
is given), saves it in RMS, and Settings changes it later.
`client/res/` (app icon) is packed into the jar root. Every `Connector.open`/`createPlayer` URL must go
through `app.connUrl()` (BlackBerry transport suffix).

Docker / deploy: `docker build server`; the published image is `ghcr.io/leeanh1999/fbclient`
(**amd64 + arm64**, merged from two native CI jobs; now an i5-8500 / 16 GB x86 Linux server, before a
Synology NAS; host port 5080). `deploy.sh` runs on that server. A push to main that
changes `client/**` rebuilds the app: if it also changes `server/**` it makes a new GitHub release
(`v<a>.<b+1>.<run number>`), otherwise it replaces `FbClient(-bb).jar/.jad` in the latest release
(MIDlet-Version = that release's a.b + the run number, always increasing).

Rooted Android phone (arm64, e.g. Redmi Note 5) instead of the NAS: no Docker there, so
`android/pull-image.py` pulls the published image from GHCR and unpacks it as a rootfs, and
`android/fbclient.sh` runs it in a chroot (port 5080; data bound from `/data/local/fbclient/data`;
Magisk `service.d` autostart) plus `android/files.py` on port 8090, which serves the latest release's
`FbClient.jad/.jar` for OTA installs (`FbClient-bb` to BlackBerry browsers asking for the same link). On the phone (Termux, `pkg install python`):
`su -c "sh /sdcard/fbclient/fbclient.sh update"`. From the PC over SSH (Termux sshd, 8022):
`PHONE=<ip> SSH_USER=<u> bash android/deploy-phone.sh [update|scripts|local|status|log|rollback]`.

## Client constraints (MIDP 2.0 / CLDC 1.1)

- Source level 1.3, target 1.1 (ECJ), then ProGuard preverifies to class version 45 + StackMap.
  CI fails otherwise. No generics, autoboxing, enhanced for, varargs, enums, `String.format`,
  collections beyond `Vector`/`Hashtable`, or other Java 5+/J2SE-only APIs.
- **No nested, inner or anonymous classes** (CI rejects any `*$*.class`; KEmulator fails on them).
  Use top-level package-private classes instead (see `UiTask`, which dispatches UI work by an
  int `kind` through `Display.callSerially`).
- `client/stubs/` are hand-written API stubs used only by `build-emu.sh`. Vendor API stubs
  (`stubs/com/nokia`) are also compiled against by `build.sh`, never packed: reach
  them only from a helper loaded by name (`Class.forName`, see `Lights`), never referenced directly:
  `build.sh` makes `FbClient.jar` and `FbClient-bb.jar` without `NokiaLights` (BlackBerry refuses any
  jar mentioning `com.nokia`). No BlackBerry API (`net.rim`): it is signed, and BlackBerry would not
  start the unsigned app using it (`Backlight`). CI checks both jars. If you use a MIDP/MMAPI
  method that the stubs lack, add it there too. `fix_sb.py` patches the emulator build
  (`StringBuilder`→`StringBuffer`, class version 48).

Client structure (`client/src/fbc/`): `FbMidlet` (settings in RMS, forms, server URL) ·
`BrowserCanvas` (draws frames, focus rectangle, touch/key handling) · `Net` (single background
worker thread with an action queue; after each action it polls frames every 250 ms until 3 are
unchanged or 6 s pass) · `TextFrame` (text mode: draws the server's text lines with phone
fonts over a text-free screenshot) · `PageView` (page mode: parses and paints drawing commands,
scrolled locally) · `ImageLoader` (page mode images from `/img`, own thread, cached by key) · `FocusRing` (D-pad
outline) · `VideoView` (native MMAPI player)
· `FeedCanvas` / `FeedPost` (own News Feed screen: posts from `/f` as data, laid out and drawn
here; the start screen and Home) · `ChatCanvas` / `ChatItem` (own Messenger screen from `/m`:
chat list and thread, polled; Messenger) · `ReaderCanvas` / `ReaderRow` (every other page from
`/p`: rows of text runs, images, inputs, flowed and drawn here). The browser view (`BrowserCanvas`)
is only for logging in and Messenger's PIN (`X-Need` / `X-State`, `FbMidlet.assist`), plus key 9 in
the reader; it asks `/a` without `m=` and shows plain screenshots (text in the image; page and text
mode drew it with phone fonts, which cut lines short with "...") · `ControlList` (login / 2FA /
PIN pages on keypad phones: the page's fields, radios and buttons from `/c` as a native List; key 0,
FIRE with nothing focused or Menu > Type text; `/a op=pick` / `op=fill`) · `ImageSource` (those screens' images for `ImageLoader`)
· `Splash` / `SplashTick` (logo loading screen: the browser view switching Facebook/Messenger,
the feed and chat screens opened from another screen until their first reply)
· `Kinetic` (touch scrolling that goes on after a swipe, stepped in each screen's paint) · `FrameTick`
(animation frames: `FbMidlet.again()` from a paint asks for one more, repainted 25 ms later from its
thread; not `repaint()` in `paint()`, which BlackBerry drops, nor chained `callSerially`, which
kept key events waiting) · `PlayerClose` (frees a video player off the UI thread) · `Lights`
(keeps the screen lit during video: Nokia `DeviceControl` via `NokiaLights`, loaded by name only
where the class exists; `flashBacklight` every 20 s on other phones, ended with `flashBacklight(0)` on close; none on
BlackBerry, where it blinks the light. BlackBerry's back key reaches the player as `cmdPageBack`)
· `MenuOverlay` / `Icons` (vector-drawn UI) · `TextFont` (all text the app draws: the phone's
own fonts, SMALL / MEDIUM / LARGE picked from the CSS px size by `TextFrame`, one size up or down
with Settings > Text size) · `Emoji` (phone fonts lack emoji: the server sends each as a Private
Use Area character plus an `X char key w h` line; `TextFont` draws those characters as `/img`
images, so every screen shows emoji).

## Server architecture (`server/server.js`)

- `sessions` Map keyed by the phone's `id` (clientId). Each session has **one** Chrome
  (`launchBrowser`) on the persistent profile `<DATA_DIR>/profiles/<id>-mob`, with a tab per view
  (`launchView`): `mob`, m.facebook.com as a phone, and `desk`, Messenger (`DESKTOP_URL`, or when the
  `MESSENGER_WALL` text appears) in a tab emulated as a desktop browser through CDP (user agent,
  client hints, no touch) at the phone's width; plus one tab for `/img`. The old `<id>-desk` profile
  is unused (Messenger asks for its PIN once on this profile). Every view tab blocks tracking, ads
  and feed video downloads (`BLOCKED_URLS`, `Network.setBlockedURLs`). `reapIdle` closes the unused
  view's tab after `DESK_IDLE_MIN` / `MOB_IDLE_MIN`, the whole browser after `IDLE_MIN`. A crashed
view tab or a Chrome that exited (e.g. killed under a container memory limit) marks the session
`dead`, and the next request relaunches it (`openSession`); a crashed `/img` tab is just replaced.
- `pageHelpers()` is an init script injected into every page. It runs **in the browser**, not
  Node. It blocks inline video, hides "open app" buttons, and implements D-pad focus navigation as
  `window.__fbc`, used by `op=move/activate/click`.
- `/app/` (before the `TOKEN` check): the latest release's `FbClient(-bb).jad/.jar` for OTA installs,
  fetched into `<DATA_DIR>/app` at start and every `APP_UPDATE_HOURS` (`updateApp`, `serveApp`).
- `handle()` routes `/ping`, `/a` (one action + screenshot; `runAction` switch on `op`), `/img`,
  `/vs` and `/v/<k>.mp4` (video).
- Text mode (`m=t`): `__fbc.textDump` lists visible text lines, the screenshot hides glyphs
  (`HIDE_TEXT_CSS`) and the body is text (`X-Text` bytes) + image. Falls back to a plain screenshot.
- Page mode (`m=p&sy=`): `__fbc.pageDump` returns drawing commands for a long stretch plus image
  recipes (`addRecipes`, per session); `placeView` (mobile) or `__fbc.paneTo` (desktop: the inner
  scrolling pane is the document) puts the server's view at the phone's `sy` before each action.
  `/img` renders recipes in an extra tab of the session's mobile browser (`imgPage`, left alone by
  the popup handler) into PNG/JPEG sheets. `__fbc.dumpKey` lets polls skip unchanged dumps. Check changes by rendering a dump next to a screenshot of the same state.
- Feed screen (`/f`, `feedAction`): `__fbc.feedDump` reads posts from m.facebook.com's Bloks
  feed by layout (`[data-tracking-duration-id]` blocks: avatar + bold title, body, media, button
  row); keys are content hashes (the attribute changes on scroll). `__fbc.feedTarget` finds where
  to tap for like/open. A post opens by its comment button (a tap on long text only
  unfolds "See more"); an open only counts once the URL changed, otherwise the reader would show the
  feed. Keys use the first 40 characters of the text, so unfolding keeps them. The feed arrives over a WebSocket, so there is no API to intercept.
- Reader (`/p`, `readerAction`): `__fbc.readerDump` reads any page into rows of items; pressable
  elements get `data-fbc-k` keys that `op=press/type/video` act on (`__fbc.readerTarget`).
- Chat screen (`/m`, `chatAction`): `__fbc.chatList` / `chatThread` read Messenger's desktop
  view at phone width (message text from each `[role=article]`'s aria-label, own messages by
  position). Threads must be opened by tapping their row; a URL shows the list at this width. A session
  started by `/m` opens only the Messenger tab; switching between the feed and Messenger reuses the
  other tab where it was (no reload), and `chatReady` waits for it to render instead of reloading it.
- Responses use a hash so the client gets `204` when the frame is unchanged. Overscan (`ov`)
  renders a taller image in the mobile view, and `X-Oy` gives the view offset.
- Video: the server never plays video in Chromium. It finds the MP4 URL, downloads it with yt-dlp
  into `<DATA_DIR>/video/` (24 h cache), and streams the growing file once the `moov` atom + 128 KB
  arrive (`mp4Head`, `streamGrowingVideo`).

UI text on Facebook is Vietnamese. Regexes such as `MESSENGER_WALL` match both Vietnamese and
English strings.

## Conventions

- Commit messages: short Vietnamese without diacritics (e.g. `Phim dieu huong nhanh hon, ...`).
- `.sh` files and `Dockerfile` must stay LF (`.gitattributes`); CRLF breaks the container.
- Never commit `server/data/` (Facebook logins per phone).
- CI by path: `server/**` builds only the Docker image (`docker.yml`), `client/**` only the app
  (`j2me.yml`); docs-only commits build nothing.
