import { useCallback, useEffect, useRef, useState } from "react";
import { api } from "./api";
import type { NowNext } from "./types";

const BATCH = 50;
const DEBOUNCE_MS = 300;

// Loads now/next EPG only for channel rows that are visible; rows must carry data-channel-id.
export function useNowNext() {
  const [data, setData] = useState<Record<number, NowNext>>({});
  const dataRef = useRef(data);
  dataRef.current = data;
  const requested = useRef(new Set<number>());
  const pending = useRef(new Set<number>());
  const elements = useRef(new Set<HTMLElement>());
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const observer = useRef<IntersectionObserver | null>(null);

  const flush = useCallback(async () => {
    const ids = [...pending.current];
    pending.current.clear();
    for (let i = 0; i < ids.length; i += BATCH) {
      const chunk = ids.slice(i, i + BATCH);
      try {
        const result = await api.nowNext(chunk);
        setData((prev) => {
          const next = { ...prev };
          for (const id of chunk) next[id] = result[id] ?? { now: null, next: null };
          return next;
        });
      } catch {
        for (const id of chunk) requested.current.delete(id);
      }
    }
  }, []);

  const enqueue = useCallback(
    (ids: number[]) => {
      for (const id of ids) {
        requested.current.add(id);
        pending.current.add(id);
      }
      if (pending.current.size === 0) return;
      if (timer.current) clearTimeout(timer.current);
      timer.current = setTimeout(() => void flush(), DEBOUNCE_MS);
    },
    [flush],
  );

  useEffect(() => {
    const io = new IntersectionObserver(
      (entries) => {
        const ids = entries
          .filter((e) => e.isIntersecting)
          .map((e) => Number((e.target as HTMLElement).dataset.channelId))
          .filter((id) => id && !requested.current.has(id));
        enqueue(ids);
      },
      { rootMargin: "200px 0px" },
    );
    observer.current = io;
    elements.current.forEach((el) => io.observe(el));

    const refresh = setInterval(() => {
      const nowIso = new Date().toISOString();
      const expired = Object.entries(dataRef.current)
        .filter(([, nn]) => nn.now && nn.now.end <= nowIso)
        .map(([id]) => Number(id));
      enqueue(expired);
    }, 60_000);

    return () => {
      io.disconnect();
      observer.current = null;
      clearInterval(refresh);
      if (timer.current) clearTimeout(timer.current);
    };
  }, [enqueue]);

  const observe = useCallback((el: HTMLElement | null) => {
    if (!el) return;
    elements.current.add(el);
    observer.current?.observe(el);
    return () => {
      elements.current.delete(el);
      observer.current?.unobserve(el);
    };
  }, []);

  return { nowNext: data, observe };
}
