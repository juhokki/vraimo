import { createContext, useContext, type ReactNode } from "react";
import { api } from "./api";
import type { LiveStatus } from "./types";
import { useApi } from "./useApi";

const POLL_MS = 5_000;

interface Value {
  status: LiveStatus | null;
  reload: () => Promise<void>;
}

const LiveStatusContext = createContext<Value>({ status: null, reload: async () => {} });

/** Polls who is watching / recording, shared by the banner, channel page and record dialogs. */
export function LiveStatusProvider({ children }: { children: ReactNode }) {
  const { data, reload } = useApi(() => api.liveStatus(), [], POLL_MS);
  return <LiveStatusContext.Provider value={{ status: data, reload }}>{children}</LiveStatusContext.Provider>;
}

export function useLiveStatus(): Value {
  return useContext(LiveStatusContext);
}

/** Number of other devices watching the live stream (the server excludes this browser). */
export function useOtherViewers(): number {
  return useLiveStatus().status?.live?.others ?? 0;
}
