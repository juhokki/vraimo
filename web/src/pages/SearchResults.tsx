import { useEffect, useMemo, useState } from "react";
import { useLocation, useNavigate, useSearchParams } from "react-router";
import { loadChannels, matchChannels } from "../channelIndex";
import EpgGrid from "../components/EpgGrid";
import GuidePreview from "../components/GuidePreview";
import type { Channel } from "../types";
import { useGuideSelection } from "../useGuideSelection";

const MAX_RESULTS = 50;

// Every channel matching a search, with their guide (spec SRCH-07).
export default function SearchResults() {
  const [params] = useSearchParams();
  const navigate = useNavigate();
  const location = useLocation();
  const query = params.get("q")?.trim() ?? "";
  const [channels, setChannels] = useState<Channel[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    loadChannels()
      .then((list) => {
        setChannels(list);
        setError(null);
      })
      .catch((err) => setError(err instanceof Error ? err.message : String(err)));
  }, []);

  const from = `/search/results?${params}`;
  const guide = useGuideSelection(from, from);

  const results = useMemo(() => matchChannels(channels ?? [], query, MAX_RESULTS), [channels, query]);

  function back() {
    // Opened from search: return to that page. Otherwise (a link, or back from a channel) go to Channels.
    if ((location.state as { fromSearch?: boolean } | null)?.fromSearch) void navigate(-1);
    else void navigate("/channels");
  }

  return (
    <section className="epg-page is-open search-page">
      <div className="epg-panel">
        <div className="epg-panel-head">
          <button type="button" className="back-link epg-back" onClick={back} aria-label="Back" title="Back">
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <path d="M15 18l-6-6 6-6" />
            </svg>
          </button>
          <h1 className="page-title truncate epg-heading">{query ? `Results for “${query}”` : "Search results"}</h1>
        </div>
        <GuidePreview {...guide.preview} />
        {error && <p className="error">{error}</p>}
        {!channels && !error && (
          <div className="loading-state" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>Loading channels…</span>
          </div>
        )}
        {channels && results.length === 0 && <p className="muted center">No channels found</p>}
        {results.length > 0 && <EpgGrid channels={results} from={from} selection={guide.selection} onChoose={guide.choose} onBrowse={guide.browse} />}
      </div>
    </section>
  );
}
