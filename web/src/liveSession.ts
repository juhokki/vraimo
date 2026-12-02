import { useSyncExternalStore } from "react";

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
