import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { useNavigate } from "react-router";
import { loadChannels, matchChannels } from "../channelIndex";
import type { Channel } from "../types";
import { useNowNext } from "../useNowNext";
import ChannelLogo from "./ChannelLogo";

const MAX_RESULTS = 30;

interface Props {
  /** dropdown: the field in the top bar (large screens); page: the Search page (small screens). */
  variant: "dropdown" | "page";
}

export default function ChannelSearch({ variant }: Props) {
  const navigate = useNavigate();
  const listId = useId();
  const rootRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const [query, setQuery] = useState("");
  const [open, setOpen] = useState(variant === "page");
  const [channels, setChannels] = useState<Channel[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  // Highlighted result; -1 = none, so nothing is highlighted until the user moves the highlight.
  const [active, setActive] = useState(-1);
  const { nowNext, observe } = useNowNext();
  const page = variant === "page";

  function ensureLoaded() {
    if (channels) return;
    loadChannels()
      .then((list) => {
        setChannels(list);
        setError(null);
      })
      .catch((err) => setError(err instanceof Error ? err.message : String(err)));
  }

  // The Search page loads the channels and focuses the field as soon as it opens.
  useEffect(() => {
    if (!page) return;
    ensureLoaded();
    inputRef.current?.focus();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- only when the Search page opens
  }, [page]);

  // Dropdown closes on outside click.
  useEffect(() => {
    if (page || !open) return;
    const onDown = (e: PointerEvent) => {
      if (!rootRef.current?.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("pointerdown", onDown);
    return () => document.removeEventListener("pointerdown", onDown);
  }, [page, open]);

  const results = useMemo(() => matchChannels(channels ?? [], query, MAX_RESULTS), [channels, query]);

  // Set once the user moves the highlight with the arrow keys: Enter then opens that result.
  const [picked, setPicked] = useState(false);
  useEffect(() => {
    setActive(-1);
    setPicked(false);
  }, [query]);

  function reset() {
    setQuery("");
    if (!page) {
      setOpen(false);
      inputRef.current?.blur();
    }
  }

  function select(c: Channel) {
    reset();
    void navigate(`/channels/${c.id}`, { state: { autoplay: true } });
  }

  // Also with an empty query or no matches: the results page then says "No channels found".
  function showResults() {
    const q = query.trim();
    reset();
    void navigate(`/search/results?q=${encodeURIComponent(q)}`, { state: { fromSearch: true } });
  }

  function onKeyDown(e: KeyboardEvent<HTMLInputElement>) {
    if (e.key === "ArrowDown" && results.length) {
      e.preventDefault();
      setOpen(true);
      setPicked(true);
      setActive((i) => (i + 1) % results.length);
    } else if (e.key === "ArrowUp" && results.length) {
      e.preventDefault();
      setPicked(true);
      setActive((i) => (i <= 0 ? results.length - 1 : i - 1));
    } else if (e.key === "Enter") {
      e.preventDefault();
      // A picked result, or the only one, opens; otherwise (several, none or no query) the results page.
      if (picked && results[active]) select(results[active]);
      else if (results.length === 1) select(results[0]);
      else showResults();
    } else if (e.key === "Escape") {
      e.preventDefault();
      // The page stays open (Back leaves it); the dropdown clears first, then closes.
      if (!page && !query) reset();
      else setQuery("");
    }
  }

  useEffect(() => {
    document.getElementById(`${listId}-${active}`)?.scrollIntoView({ block: "nearest" });
  }, [active, listId]);

  const showPanel = open && query.trim() !== "";

  const input = (
    <input
      ref={inputRef}
      type="search"
      className="nav-search-input"
      placeholder="Search channels"
      enterKeyHint="search"
      value={query}
      onChange={(e) => {
        setQuery(e.target.value);
        setOpen(true);
      }}
      onFocus={() => {
        ensureLoaded();
        setOpen(true);
      }}
      onKeyDown={onKeyDown}
      role="combobox"
      aria-label="Search channels"
      aria-expanded={showPanel}
      aria-controls={listId}
      aria-autocomplete="list"
      aria-activedescendant={showPanel && results[active] ? `${listId}-${active}` : undefined}
    />
  );

  // Opens the search results page, always available, even with no query or no matches (spec SRCH-07).
  const allButton = (
    <button
      type="button"
      className="search-all-btn"
      onPointerDown={(e) => e.preventDefault()}
      onClick={showResults}
      aria-label="Show all results"
      title="Show all results"
    >
      <svg viewBox="0 0 24 24" aria-hidden="true">
        <path d="M5 12h14M13 6l6 6-6 6" />
      </svg>
    </button>
  );

  const panel = showPanel && (
    <div className="search-results">
      {error && <p className="error small">{error}</p>}
      {!channels && !error && <p className="muted small search-msg">Loading channels…</p>}
      {channels && results.length === 0 && <p className="muted small search-msg">No channels found</p>}
      {results.length > 0 && (
        <ul id={listId} role="listbox" aria-label="Channels" className="search-list">
          {results.map((c, i) => {
            const now = nowNext[c.id]?.now;
            return (
              <li
                key={c.id}
                id={`${listId}-${i}`}
                role="option"
                aria-selected={i === active}
                className={`search-item${i === active ? " active" : ""}`}
                data-channel-id={c.id}
                ref={observe}
                onPointerDown={(e) => e.preventDefault()}
                onClick={() => select(c)}
                onPointerEnter={() => setActive(i)}
              >
                <ChannelLogo src={c.logo} />
                <span className="channel-text">
                  <span className="truncate">{c.name}</span>
                  {now && <span className="muted small truncate">{now.title}</span>}
                </span>
              </li>
            );
          })}
        </ul>
      )}
    </div>
  );

  if (page) {
    return (
      <section className="search-view" ref={rootRef}>
        <h1 className="page-title">Search</h1>
        <div className="search-field">
          {input}
          {allButton}
        </div>
        {panel}
      </section>
    );
  }

  return (
    <div className="nav-search" ref={rootRef}>
      <svg className="nav-search-icon" viewBox="0 0 24 24" aria-hidden="true">
        <path d="M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM20 20l-4-4" />
      </svg>
      {input}
      {allButton}
      {panel}
    </div>
  );
}
