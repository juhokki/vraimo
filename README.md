# Vraimo

IPTV player that runs on a Node.js server and serves multiple clients. The goal of the project is to be able to play IPTV streams on different devices and provide a reliable way to record streams.

**Website:** https://juhokki.github.io/vraimo/

## Requirements

- Node.js 22.22+
- ffmpeg on `PATH` (or set `ffmpegPath` in config)

## Setup

```sh
cp config.template.json config.json   # then edit
npm install
npm run dev      # server on :8080, frontend dev server on :5173
npm run lint     # ESLint for the server and the web client
```

Production:

```sh
npm run build
npm start        # serves frontend and API on the configured port
```

Config is read from `config.json` in the project root, or from the path in the `CONFIG_PATH` environment variable. Relative paths in config are resolved against the config file's folder.

### Running as a systemd service

Example unit, assuming the project is checked out and built in `/opt/vraimo` and runs as a `vraimo` user. Save it as `/etc/systemd/system/vraimo.service`:

```ini
[Unit]
Description=Vraimo IPTV server
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=vraimo
Group=vraimo
WorkingDirectory=/opt/vraimo
ExecStart=/usr/bin/node server/dist/index.js
# Optional: keep the config outside the checkout
# Environment=CONFIG_PATH=/etc/vraimo/config.json
Environment=NODE_ENV=production
Restart=on-failure
RestartSec=5
# Give ffmpeg time to finish recordings and clean up on stop
TimeoutStopSec=30

[Install]
WantedBy=multi-user.target
```

Then enable and start it:

```sh
sudo systemctl daemon-reload
sudo systemctl enable --now vraimo
journalctl -u vraimo -f      # follow the logs
```

To update the server to a new release, copy `deploy.env.template` to `deploy.env`, fill it in and run `/deploy` in Claude Code (see [docs/deploy.md](docs/deploy.md)).

`ExecStart` runs node directly rather than `npm start` so that SIGTERM from `systemctl stop` reaches the server, which then stops recordings and live streams cleanly. Use `which node` to find the right node path if it isn't `/usr/bin/node` (for example with nvm).

## Clients

- Web
- Android

[docs/client-spec.md](docs/client-spec.md) lists what every client must do, page by page, as a checklist for building and verifying clients. The web client in [web/](web/) is the reference implementation.

### Android client

A native app for phones, tablets and Android TV / Google TV (Android 14+) is in [android/](android/). It covers everything the web interface does, and has a separate remote-friendly UI on TV.

Build it with the Android SDK and a JDK 17+ (for example the one bundled with Android Studio):

```sh
cd android
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/debug/app-debug.apk
./gradlew lint               # Android Lint; any warning fails (exceptions in app/lint.xml)
```

Or open the `android` folder in Android Studio. On first launch, enter the server address, e.g. `http://192.168.1.10:8080`. You can change it later under Settings.

#### Testing on the emulator

With the server running (`npm run dev`):

```sh
emulator -list-avds              # in <Android SDK>/emulator
emulator -avd <name>             # wait for the home screen
cd android
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb reverse tcp:8080 tcp:8080    # repeat after each emulator restart
```

Open Vraimo on the emulator and enter `localhost:8080` as the server address. On a TV emulator, the arrow keys act as the D-pad, Enter selects and Esc goes back.

The emulator's hardware video decoder (`c2.goldfish.h264.decoder`) may fail to play streams ("could not decode the video"); real devices are not affected. Start the emulator with `-feature -HardwareDecoder` to use Android's software decoder instead, e.g. `emulator -avd <name> -feature -HardwareDecoder`.

## Notes

- Only one recording runs at a time (provider connection limit = 1); overlapping schedules are rejected.
- If the stream breaks, ffmpeg is restarted and output is appended to the same file until the scheduled end.
- Files are written as `*.ts.partial` while recording and renamed to `.ts` when finished.
- Finished recordings are prepared for browser playback in the background: H.264 + AAC/MP3 recordings play directly from the original file (a small playlist in `dataDir/vod`); others get an AAC-audio copy in `dataDir/vod` (about the size of the recording).

## License

[MIT](LICENSE)
