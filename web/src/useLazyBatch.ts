import { useCallback, useEffect, useRef, useState } from "react";

const BATCH = 50;
const DEBOUNCE_MS = 300;

interface Options<T> {
  /** Scroll container whose viewport decides visibility; null/undefined = browser viewport. */
  root?: HTMLElement | null;
  rootMargin?: string;
  /** How often loaded entries are checked for staleness. */
  refreshMs?: number;
  /** Return true when a loaded entry should be fetched again. */
  isStale?: (value: T, loadedAt: number) => boolean;
}

// Loads per-channel data only for rows that become visible; rows must carry data-channel-id.
export function useLazyBatch<T>(
  fetchBatch: (ids: number[]) => Promise<Record<string, T>>,
  empty: T,
  { root, rootMargin = "200px 0px", refreshMs = 60_000, isStale }: Options<T> = {},
) {
  const [data, setData] = useState<Record<number, T>>({});
  // Ids being fetched for the first time (background refreshes of loaded ids don't count).
  const firstLoads = useRef(new Set<number>());
  const [loading, setLoading] = useState(false);
  const dataRef = useRef(data);
  dataRef.current = data;
  const loadedAt = useRef(new Map<number, number>());
  const requested = useRef(new Set<number>());
  const pending = useRef(new Set<number>());
  const elements = useRef(new Set<HTMLElement>());
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const observer = useRef<IntersectionObserver | null>(null);
  const fetchRef = useRef(fetchBatch);
  fetchRef.current = fetchBatch;
  const staleRef = useRef(isStale);
  staleRef.current = isStale;
  const emptyRef = useRef(empty);

  const flush = useCallback(async () => {
    const ids = [...pending.current];
    pending.current.clear();
    for (let i = 0; i < ids.length; i += BATCH) {
      const chunk = ids.slice(i, i + BATCH);
      try {
        const result = await fetchRef.current(chunk);
        const now = Date.now();
        for (const id of chunk) loadedAt.current.set(id, now);
        for (const id of chunk) firstLoads.current.delete(id);
        setData((prev) => {
          const next = { ...prev };
          for (const id of chunk) next[id] = result[id] ?? emptyRef.current;
          return next;
        });
      } catch {
        for (const id of chunk) {
          requested.current.delete(id);
          firstLoads.current.delete(id);
        }
      }
      setLoading(firstLoads.current.size > 0);
    }
  }, []);

  const enqueue = useCallback(
    (ids: number[]) => {
      for (const id of ids) {
        requested.current.add(id);
        pending.current.add(id);
        if (!(id in dataRef.current)) firstLoads.current.add(id);
      }
      setLoading(firstLoads.current.size > 0);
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
      { root: root ?? null, rootMargin },
    );
    observer.current = io;
    elements.current.forEach((el) => io.observe(el));

    const refresh = setInterval(() => {
      const check = staleRef.current;
      if (!check) return;
      const expired = Object.entries(dataRef.current)
        .filter(([id, value]) => check(value, loadedAt.current.get(Number(id)) ?? 0))
        .map(([id]) => Number(id));
      enqueue(expired);
    }, refreshMs);

    return () => {
      io.disconnect();
      observer.current = null;
      clearInterval(refresh);
      if (timer.current) clearTimeout(timer.current);
    };
  }, [enqueue, root, rootMargin, refreshMs]);

  const observe = useCallback((el: HTMLElement | null) => {
    if (!el) return;
    elements.current.add(el);
    observer.current?.observe(el);
    return () => {
      elements.current.delete(el);
      observer.current?.unobserve(el);
    };
  }, []);

  return { data, loading, observe };
}
