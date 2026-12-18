import { useSyncExternalStore } from "react";
import { api } from "./api";
import type { StreamSession } from "./types";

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
 * The guide preview's playing viewer (spec CH-21). Opening that channel hands it, and the player playing it, to the
 * channel page, which plays on instead of starting again. Not taken within a few seconds, it is removed.
 */
let previewLive: { channelId: number; session: StreamSession } | null = null;
let handoff: { channelId: number; session: StreamSession; timer: ReturnType<typeof setTimeout> } | null = null;

/** The preview plays [session] for [channelId] (null: it plays nothing). */
export function setPreviewLive(channelId: number, session: StreamSession | null): void {
  if (session) previewLive = { channelId, session };
  else if (previewLive?.channelId === channelId) previewLive = null;
}

/** Opening [channelId]: if the preview plays it, its viewer and player go to the channel page. */
export function handOffPreview(channelId: number): void {
  const p = previewLive;
  if (!p || p.channelId !== channelId) return;
  previewLive = null;
  if (handoff) dropHandoff();
  const { session } = p;
  const timer = setTimeout(() => {
    if (handoff?.session === session) dropHandoff();
  }, PARK_MS);
  handoff = { channelId, session, timer };
}

function dropHandoff() {
  if (!handoff) return;
  clearTimeout(handoff.timer);
  const id = handoff.session.sessionId;
  handoff = null;
  setLeaveOnPageHide(id, false);
  void api.stopLive(id).catch(() => {});
}

/** Whether the viewer, or the player of the stream at [playlistUrl], is on its way to the channel page. */
export const isHandedOff = (viewerId: string) => handoff?.session.sessionId === viewerId;
export const isStreamHandedOff = (playlistUrl: string) => handoff?.session.playlistUrl === playlistUrl;

/** The handed-over viewer if it plays [channelId], without taking it. */
export const peekHandoff = (channelId: number): StreamSession | null =>
  handoff?.channelId === channelId ? handoff.session : null;

/** Takes the handed-over viewer when it plays [channelId]; one for another channel is parked instead. */
export function claimHandoff(channelId: number): StreamSession | null {
  if (!handoff) return null;
  clearTimeout(handoff.timer);
  const { session } = handoff;
  const mine = handoff.channelId === channelId;
  handoff = null;
  if (mine) return session;
  setLeaveOnPageHide(session.sessionId, false);
  parkViewer(session.sessionId);
  return null;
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
