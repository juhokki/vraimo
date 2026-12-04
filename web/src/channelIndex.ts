import { api } from "./api";
import type { Channel } from "./types";

// All channels, shared by search and the search results page; reset on failure so the next use retries.
let channelsPromise: Promise<Channel[]> | null = null;

export function loadChannels(): Promise<Channel[]> {
  channelsPromise ??= api.channels().catch((err) => {
    channelsPromise = null;
    throw err;
  });
  return channelsPromise;
}

/** Channels whose name contains the query, ignoring case (spec SRCH-02). */
export function matchChannels(channels: Channel[], query: string, limit: number): Channel[] {
  const q = query.trim().toLowerCase();
  if (!q) return [];
  return channels.filter((c) => c.name.toLowerCase().includes(q)).slice(0, limit);
}
