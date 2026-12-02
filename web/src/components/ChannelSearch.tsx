import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { useNavigate } from "react-router";
import { api } from "../api";
import type { Channel } from "../types";
import { useNowNext } from "../useNowNext";
import ChannelLogo from "./ChannelLogo";

const MAX_RESULTS = 30;

// Shared across instances; reset on failure so the next focus retries.
let channelsPromise: Promise<Channel[]> | null = null;
function loadChannels(): Promise<Channel[]> {
  channelsPromise ??= api.channels().catch((err) => {
    channelsPromise = null;
    throw err;
  });
  return channelsPromise;
}

interface Props {
  variant: "dropdown" | "overlay";
  /** Overlay only: called when the overlay should close. */
  onClose?: () => void;
}

export default function ChannelSearch({ variant, onClose }: Props) {
  const navigate = useNavigate();
  const listId = useId();
  const rootRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const [query, setQuery] = useState("");
  const [open, setOpen] = useState(variant === "overlay");
  const [channels, setChannels] = useState<Channel[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [active, setActive] = useState(0);
  const { nowNext, observe } = useNowNext();
  const overlay = variant === "overlay";

  function ensureLoaded() {
    if (channels) return;
    loadChannels()
      .then((list) => {
        setChannels(list);
        setError(null);
      })
      .catch((err) => setError(err instanceof Error ? err.message : String(err)));
  }

  useEffect(() => {
    if (overlay) {
      ensureLoaded();
      inputRef.current?.focus();
      document.body.classList.add("no-scroll");
      return () => document.body.classList.remove("no-scroll");
    }
  }, [overlay]);

  // Dropdown closes on outside click.
  useEffect(() => {
    if (overlay || !open) return;
    const onDown = (e: PointerEvent) => {
      if (!rootRef.current?.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("pointerdown", onDown);
    return () => document.removeEventListener("pointerdown", onDown);
  }, [overlay, open]);

  const results = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q || !channels) return [];
    return channels.filter((c) => c.name.toLowerCase().includes(q)).slice(0, MAX_RESULTS);
  }, [channels, query]);

  useEffect(() => setActive(0), [query]);

  function close() {
    setQuery("");
    setOpen(false);
    inputRef.current?.blur();
    onClose?.();
  }

  function select(c: Channel) {
    close();
    navigate(`/channels/${c.id}`, { state: { autoplay: true } });
  }

  function onKeyDown(e: KeyboardEvent<HTMLInputElement>) {
    if (e.key === "ArrowDown" && results.length) {
      e.preventDefault();
      setOpen(true);
      setActive((i) => (i + 1) % results.length);
    } else if (e.key === "ArrowUp" && results.length) {
      e.preventDefault();
      setActive((i) => (i - 1 + results.length) % results.length);
    } else if (e.key === "Enter" && results[active]) {
      e.preventDefault();
      select(results[active]);
    } else if (e.key === "Escape") {
      e.preventDefault();
      if (overlay || !query) close();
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

  if (overlay) {
    return (
      <div className="sheet-backdrop" role="dialog" aria-modal="true" aria-label="Search channels">
        <div className="sheet search-sheet" ref={rootRef}>
          <div className="sheet-header">
            {input}
            <button type="button" className="btn btn-ghost" onClick={close} aria-label="Close search">
              ✕
            </button>
          </div>
          <div className="search-sheet-body">{panel}</div>
        </div>
      </div>
    );
  }

  return (
    <div className="nav-search" ref={rootRef}>
      <svg className="nav-search-icon" viewBox="0 0 24 24" aria-hidden="true">
        <path d="M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM20 20l-4-4" />
      </svg>
      {input}
      {panel}
    </div>
  );
}
