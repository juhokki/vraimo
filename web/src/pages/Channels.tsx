import { useCallback, useMemo, useState } from "react";
import { Link, useLocation, useSearchParams } from "react-router";
import { api } from "../api";
import ChannelLogo from "../components/ChannelLogo";
import { formatTime, progressPercent } from "../format";
import { useApi } from "../useApi";
import { useNowNext } from "../useNowNext";

const PAGE_SIZE = 100;

export default function Channels() {
  const location = useLocation();
  const [params, setParams] = useSearchParams();
  const categoryId = params.get("category") ?? "";
  const search = params.get("q") ?? "";
  const [limit, setLimit] = useState(PAGE_SIZE);
  const [refreshing, setRefreshing] = useState(false);

  function updateParam(key: string, value: string) {
    setParams(
      (prev) => {
        const next = new URLSearchParams(prev);
        if (value) next.set(key, value);
        else next.delete(key);
        return next;
      },
      { replace: true },
    );
    setLimit(PAGE_SIZE);
  }

  const categories = useApi(() => api.categories(), []);
  const channels = useApi(() => api.channels({ categoryId: categoryId || undefined }), [categoryId]);
  const { nowNext, observe } = useNowNext();

  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    const list = channels.data ?? [];
    return q ? list.filter((c) => c.name.toLowerCase().includes(q)) : list;
  }, [channels.data, search]);

  // Recreated whenever more rows render, so a still-visible sentinel triggers the next page too.
  const loadMoreRef = useCallback(
    (el: HTMLElement | null) => {
      if (!el) return;
      const io = new IntersectionObserver(
        (entries) => {
          if (entries.some((e) => e.isIntersecting)) setLimit((l) => l + PAGE_SIZE);
        },
        { rootMargin: "600px 0px" },
      );
      io.observe(el);
      return () => io.disconnect();
    },
    [limit, filtered],
  );

  async function refresh() {
    setRefreshing(true);
    try {
      await api.channels({ refresh: true });
      await Promise.all([categories.reload(), channels.reload()]);
    } finally {
      setRefreshing(false);
    }
  }

  return (
    <section>
      <div className="toolbar sticky">
        <input
          type="search"
          placeholder="Search channels"
          value={search}
          onChange={(e) => updateParam("q", e.target.value)}
          aria-label="Search channels"
        />
        <div className="row">
          <select
            value={categoryId}
            onChange={(e) => updateParam("category", e.target.value)}
            aria-label="Category"
          >
            <option value="">All categories</option>
            {categories.data?.map((c) => (
              <option key={c.id} value={c.id}>
                {c.name}
              </option>
            ))}
          </select>
          <button type="button" className="btn" onClick={refresh} disabled={refreshing} aria-label="Refresh channels">
            {refreshing ? "…" : "↻"}
          </button>
        </div>
      </div>

      {channels.error && <p className="error">{channels.error}</p>}
      {channels.loading && !channels.data && <p className="muted center">Loading channels…</p>}
      {channels.data && filtered.length === 0 && <p className="muted center">No channels found</p>}

      <ul className="channel-list">
        {filtered.slice(0, limit).map((c) => {
          const nn = nowNext[c.id];
          return (
            <li key={c.id} className="channel card" data-channel-id={c.id} ref={observe}>
              <Link to={`/channels/${c.id}`} state={{ from: location.search }} className="channel-link">
                <ChannelLogo src={c.logo} />
                <span className="channel-text">
                  <span className="channel-name truncate" title={c.name}>
                    {c.name}
                  </span>
                  {nn?.now && (
                    <>
                      <span className="channel-now muted small truncate">
                        {formatTime(nn.now.start)} {nn.now.title}
                      </span>
                      <span className="progress" aria-hidden="true">
                        <span style={{ width: `${progressPercent(nn.now.start, nn.now.end)}%` }} />
                      </span>
                    </>
                  )}
                </span>
              </Link>
            </li>
          );
        })}
      </ul>

      {filtered.length > limit && (
        <div ref={loadMoreRef} className="muted center small" aria-hidden="true">
          Loading more channels…
        </div>
      )}
    </section>
  );
}
