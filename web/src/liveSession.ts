import { useSyncExternalStore } from "react";
import { api } from "./api";

/** The live stream this browser tab is playing, if any (viewerId = the sessionId from startLive). */
export interface MyLive {
  viewerId: string;
  channelId: number;
}

let current: MyLive | null = null;
const listeners = new Set<() => void>();

export function setMyLive(value: MyLive | null): void {
  current = value;
  listeners.forEach((l) => l());
}

export function getMyLive(): MyLive | null {
  return current;
}

const subscribe = (l: () => void) => {
  listeners.add(l);
  return () => listeners.delete(l);
};

export function useMyLive(): MyLive | null {
  return useSyncExternalStore(subscribe, getMyLive);
}

/**
 * A viewer whose page stopped showing live TV (the guide's preview, the channel page). It is removed a few
 * seconds later unless the next live start takes it over as `replaces`, so moving between the preview and the
 * channel page keeps the stream running (spec: server rules, parked viewer).
 */
const PARK_MS = 3_000;
let parked: { viewerId: string; timer: ReturnType<typeof setTimeout> } | null = null;

export function parkViewer(viewerId: string): void {
  if (parked?.viewerId === viewerId) clearTimeout(parked.timer);
  else if (parked) void api.stopLive(parked.viewerId).catch(() => {});
  const timer = setTimeout(() => {
    if (parked?.viewerId === viewerId) parked = null;
    void api.stopLive(viewerId).catch(() => {});
  }, PARK_MS);
  parked = { viewerId, timer };
}

/** Takes the parked viewer, if any, to pass as `replaces`. */
export function claimParked(): string | undefined {
  if (!parked) return undefined;
  clearTimeout(parked.timer);
  const { viewerId } = parked;
  parked = null;
  return viewerId;
}

/**
 * Viewers to remove when the page itself goes away (closed, reloaded, another site): no timer or React cleanup runs
 * then. The parked viewer is always among them; pages add the viewer they play (the guide's preview).
 */
const leaveOnPageHide = new Set<string>();

export function setLeaveOnPageHide(viewerId: string, leave: boolean): void {
  if (leave) leaveOnPageHide.add(viewerId);
  else leaveOnPageHide.delete(viewerId);
}

window.addEventListener("pagehide", () => {
  const ids = new Set(leaveOnPageHide);
  if (parked) ids.add(parked.viewerId);
  for (const id of ids) void api.stopLive(id, true).catch(() => {});
});
