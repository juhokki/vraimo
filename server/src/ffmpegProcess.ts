import type { ChildProcess } from "node:child_process";

// After its startup, ffmpeg treats the first SIGTERM as "finish up": it does not interrupt a read that is
// blocked (a -follow file waiting for data, an HTTP reconnect), so it can take until -rw_timeout to exit,
// or never exit. A second signal interrupts the I/O and still lets it close its outputs cleanly.
const SECOND_SIGNAL_MS = 1_500;
const KILL_MS = 5_000;

/** Stops an ffmpeg process: SIGTERM, again after 1.5 s, SIGKILL after 5 s if it is still running. */
export function terminateFfmpeg(child: ChildProcess): void {
  if (child.exitCode !== null || child.signalCode !== null) return;
  child.kill("SIGTERM");
  const again = setTimeout(() => child.kill("SIGTERM"), SECOND_SIGNAL_MS);
  const kill = setTimeout(() => {
    console.warn(`[ffmpeg] pid ${child.pid} still running ${KILL_MS / 1000} s after SIGTERM, sending SIGKILL`);
    child.kill("SIGKILL");
  }, KILL_MS);
  child.once("exit", () => {
    clearTimeout(again);
    clearTimeout(kill);
  });
}
