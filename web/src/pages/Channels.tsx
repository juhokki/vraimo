import { useEffect, useMemo, useState, useSyncExternalStore, type ReactNode } from "react";
import { useLocation, useNavigate, useSearchParams } from "react-router";
import { api } from "../api";
import EpgGrid from "../components/EpgGrid";
import GuidePreview from "../components/GuidePreview";
import type { Category } from "../types";
import { useApi } from "../useApi";
import { useGuideSelection } from "../useGuideSelection";

type SectionKey = "favorites" | "all";
type Sections = Record<SectionKey, boolean>;
const SECTIONS_KEY = "vraimo.categorySections";
const DEFAULT_SECTIONS: Sections = { favorites: true, all: false };

// Per-viewer convenience only; storage may be unavailable (private mode etc.).
function loadSections(): Sections {
  try {
    return { ...DEFAULT_SECTIONS, ...(JSON.parse(localStorage.getItem(SECTIONS_KEY) ?? "{}") as Partial<Sections>) };
  } catch {
    return DEFAULT_SECTIONS;
  }
}

function SectionTitle({
  id,
  open,
  onToggle,
  children,
}: {
  id: string;
  open: boolean;
  onToggle: () => void;
  children: ReactNode;
}) {
  return (
    <h2 className="category-section-title">
      <button
        type="button"
        id={id}
        className={`category-section-toggle${open ? " open" : ""}`}
        aria-expanded={open}
        aria-controls={`${id}-list`}
        onClick={onToggle}
      >
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <path d="M9 6l6 6-6 6" />
        </svg>
        {children}
      </button>
    </h2>
  );
}

const STAR ="M12 3.5l2.6 5.3 5.9.9-4.3 4.1 1 5.8-5.2-2.7-5.2 2.7 1-5.8-4.3-4.1 5.9-.9z";

// Tablets and up show the category sidebar beside the guide (styles.css, 640 px block).
const desktopQuery = window.matchMedia("(min-width: 640px)");
const subscribe = (cb: () => void) => {
  desktopQuery.addEventListener("change", cb);
  return () => desktopQuery.removeEventListener("change", cb);
};
const useIsDesktop = () => useSyncExternalStore(subscribe, () => desktopQuery.matches);

export default function Channels() {
  const location = useLocation();
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const isDesktop = useIsDesktop();

  const [favError, setFavError] = useState<string | null>(null);
  const [sections, setSections] = useState<Sections>(loadSections);

  function toggleSection(key: SectionKey) {
    setSections((prev) => {
      const next = { ...prev, [key]: !prev[key] };
      try {
        localStorage.setItem(SECTIONS_KEY, JSON.stringify(next));
      } catch {
        // Not persisted; still toggles for this visit.
      }
      return next;
    });
  }

  const categories = useApi(() => api.categories(), []);
  const favorites = useApi(() => api.favoriteCategories(), []);
  // Local copy so toggling is instant; synced from the server whenever it (re)loads.
  // Synced during render (not in an effect) so the list never renders a frame without the loaded favorites.
  const [favIds, setFavIds] = useState<Set<string>>(new Set());
  const [favSource, setFavSource] = useState<string[] | null>(null);
  if (favorites.data && favorites.data !== favSource) {
    setFavSource(favorites.data);
    setFavIds(new Set(favorites.data));
  }
  // Provider order, same as "All categories".
  const favoriteList = useMemo(
    () => categories.data?.filter((c) => favIds.has(c.id)) ?? [],
    [categories.data, favIds],
  );
  // Desktop default: first favorite, else first category (only once favorites have settled).
  const firstCategory = favorites.loading ? "" : (favoriteList[0]?.id ?? categories.data?.[0]?.id ?? "");
  // Phones: no category in the URL = category list; desktop always shows a category.
  const categoryId = params.get("category") || (isDesktop ? firstCategory : "");
  // Phones: the guide stays beside the category list, showing the category that was open (CH-06).
  const [lastCategory, setLastCategory] = useState("");
  if (categoryId && categoryId !== lastCategory) setLastCategory(categoryId);
  const shownCategory = categoryId || lastCategory;
  const browsing = !isDesktop && !categoryId;
  const channels = useApi(
    () => (shownCategory ? api.channels({ categoryId: shownCategory }) : Promise.resolve(null)),
    [shownCategory],
  );

  // The section the category was picked from is kept in the URL (and so in the channel page's back link),
  // so returning scrolls to that entry rather than the same category in the other section.
  const section: SectionKey = params.get("section") === "all" ? "all" : "favorites";
  const guideFrom = `/channels?category=${encodeURIComponent(shownCategory ?? "")}${section === "all" ? "&section=all" : ""}`;
  // The guide's selection and preview belong to the page, so changing category keeps them (CH-20).
  const guide = useGuideSelection("/channels", guideFrom);

  function selectCategory(id: string, from: SectionKey) {
    const next = new URLSearchParams(params);
    next.set("category", id);
    if (from === "all") next.set("section", "all");
    else next.delete("section");
    // On phones opening a category is a new history entry, so the system back button returns to the list.
    void navigate({ search: `?${next}` }, { replace: isDesktop, state: isDesktop ? null : { fromList: true } });
  }

  function backToList() {
    if ((location.state as { fromList?: boolean } | null)?.fromList) {
      void navigate(-1);
    } else {
      setParams(
        (prev) => {
          const next = new URLSearchParams(prev);
          next.delete("category");
          next.delete("section");
          return next;
        },
        { replace: true },
      );
    }
  }

  // Desktop: keep the default category in the URL so the channel page's back link returns to it.
  useEffect(() => {
    if (isDesktop && !params.get("category") && firstCategory) {
      selectCategory(firstCategory, favIds.has(firstCategory) ? "favorites" : "all");
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once the categories load, or the layout changes
  }, [firstCategory, isDesktop]);

  // Desktop: bring the active category into view in the sidebar, in the section it was picked from.
  // Waits for favorites: before they render, only the "All categories" entry exists.
  useEffect(() => {
    if (!categoryId || !isDesktop || favorites.loading) return;
    const item = `[data-category-id="${CSS.escape(categoryId)}"]`;
    const el =
      document.querySelector<HTMLElement>(`[data-section="${section}"] ${item}`) ??
      document.querySelector<HTMLElement>(item);
    const list = el?.closest<HTMLElement>(".category-list");
    if (!el || !list) return;
    // Scroll only the list itself so the page never shifts.
    const r = el.getBoundingClientRect();
    const lr = list.getBoundingClientRect();
    if (r.top < lr.top || r.bottom > lr.bottom) list.scrollTop += r.top - lr.top - (lr.height - r.height) / 2;
  }, [categoryId, section, categories.data, favIds, favorites.loading, isDesktop, sections]);

  async function toggleFavorite(id: string) {
    const wasFavorite = favIds.has(id);
    const update = (add: boolean) =>
      setFavIds((prev) => {
        const next = new Set(prev);
        if (add) next.add(id);
        else next.delete(id);
        return next;
      });
    update(!wasFavorite);
    setFavError(null);
    try {
      await (wasFavorite ? api.removeFavoriteCategory(id) : api.addFavoriteCategory(id));
    } catch (err) {
      update(wasFavorite);
      setFavError(`Could not update favorites: ${err instanceof Error ? err.message : String(err)}`);
    }
  }

  const activeName = categories.data?.find((c) => c.id === shownCategory)?.name;
  const isFavorite = favIds.has(shownCategory);

  // The star marks favorites inside "All categories"; it would be redundant in the Favorites section.
  const renderItem = (c: Category, from: SectionKey) => (
    <li key={c.id}>
      <button
        type="button"
        className={`category-item${c.id === categoryId ? " active" : ""}`}
        aria-pressed={c.id === categoryId}
        data-category-id={c.id}
        title={c.name}
        onClick={() => selectCategory(c.id, from)}
      >
        <span className="truncate">{c.name}</span>
        {from === "all" && favIds.has(c.id) && (
          <svg className="category-star" viewBox="0 0 24 24" aria-label="Favorite">
            <path d={STAR} />
          </svg>
        )}
        <svg className="category-chevron" viewBox="0 0 24 24" aria-hidden="true">
          <path d="M9 6l6 6-6 6" />
        </svg>
      </button>
    </li>
  );

  return (
    <section className={`epg-page${categoryId ? " is-open" : ""}`}>
      <aside className="category-panel" inert={!isDesktop && !browsing}>
        <div className="category-head">
          <h1 className="page-title">Categories</h1>
        </div>
        {categories.error && <p className="error">{categories.error}</p>}
        {categories.loading && !categories.data && (
          <div className="loading-state" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>Loading categories…</span>
          </div>
        )}
        {categories.data && (
          <ul className="category-list">
            <li className="category-section">
              <SectionTitle id="fav-categories" open={sections.favorites} onToggle={() => toggleSection("favorites")}>
                Favorites
              </SectionTitle>
              {sections.favorites &&
                (favoriteList.length > 0 ? (
                  <ul id="fav-categories-list" aria-labelledby="fav-categories" data-section="favorites">
                    {favoriteList.map((c) => renderItem(c, "favorites"))}
                  </ul>
                ) : (
                  <p id="fav-categories-list" className="category-hint muted small">
                    Tap ☆ on a category to add it here
                  </p>
                ))}
            </li>
            <li className="category-section">
              <SectionTitle id="all-categories" open={sections.all} onToggle={() => toggleSection("all")}>
                All categories
              </SectionTitle>
              {sections.all && (
                <ul id="all-categories-list" aria-labelledby="all-categories" data-section="all">
                  {categories.data.map((c) => renderItem(c, "all"))}
                </ul>
              )}
            </li>
          </ul>
        )}
      </aside>

      {/* Phones: the guide beside the list is dimmed; tapping it slides the list away again. */}
      {browsing && shownCategory && (
        <button
          type="button"
          className="epg-scrim"
          aria-label="Back to the guide"
          onClick={() => selectCategory(shownCategory, section)}
        />
      )}
      <div className="epg-panel" inert={browsing}>
        <div className="epg-panel-head">
          <button type="button" className="back-link epg-back" onClick={backToList} aria-label="Back to categories">
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <path d="M15 18l-6-6 6-6" />
            </svg>
          </button>
          {activeName && <h1 className="page-title truncate epg-heading">{activeName}</h1>}
          {activeName && (
            <button
              type="button"
              className={`btn btn-ghost star-btn${isFavorite ? " on" : ""}`}
              onClick={() => void toggleFavorite(shownCategory)}
              aria-pressed={isFavorite}
              aria-label={isFavorite ? "Remove from favorites" : "Add to favorites"}
              title={isFavorite ? "Remove from favorites" : "Add to favorites"}
            >
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d={STAR} />
              </svg>
            </button>
          )}
        </div>
        {favError && <p className="error epg-notice">{favError}</p>}
        {/* Above the list's states, so it keeps playing through a category change (CH-20). */}
        {shownCategory && <GuidePreview {...guide.preview} />}
        {channels.error && <p className="error">{channels.error}</p>}
        {channels.loading && !channels.data && shownCategory && (
          <div className="loading-state" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>Loading channels…</span>
          </div>
        )}
        {channels.data && channels.data.length === 0 && <p className="muted center">No channels in this category</p>}
        {shownCategory && channels.data && channels.data.length > 0 && (
          <EpgGrid
            channels={channels.data}
            from={guideFrom}
            loading={channels.loading}
            selection={guide.selection}
            onChoose={guide.choose}
            onBrowse={guide.browse}
          />
        )}
      </div>
    </section>
  );
}
