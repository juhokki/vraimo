# Vraimo

Schedule recordings from an Xtream Codes IPTV source. Recordings are saved as MPEG-TS (`.ts`) files, organised for a Plex "Other Videos" library.

## Requirements

- Node.js 22+
- ffmpeg on `PATH` (or set `ffmpegPath` in config)

## Setup

```sh
cp config.template.json config.json   # then edit
npm install
npm run dev      # server on :8080, frontend dev server on :5173
```

Production:

```sh
npm run build
npm start        # serves frontend and API on the configured port
```

Config is read from `config.json` in the project root, or from the path in the `CONFIG_PATH` environment variable. Relative paths in config are resolved against the config file's folder.

## Notes

- Only one recording runs at a time (provider connection limit = 1); overlapping schedules are rejected.
- If the stream breaks, ffmpeg is restarted and output is appended to the same file until the scheduled end.
- Files are written as `*.ts.partial` while recording and renamed to `.ts` when finished.
- Finished recordings are prepared for browser playback in the background: H.264 + AAC/MP3 recordings play directly from the original file (a small playlist in `dataDir/vod`); others get an AAC-audio copy in `dataDir/vod` (about the size of the recording).
