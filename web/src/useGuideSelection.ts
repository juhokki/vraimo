import { useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import type { PreviewSelection } from "./components/GuidePreview";
import { handOffPreview } from "./liveSession";
import type { Channel, EpgProgramme } from "./types";

// The selection per page, kept for the session so Back from a channel returns with the same preview (CH-08, CH-21).
const savedSelection = new Map<string, PreviewSelection | null>();

export const sameCell = (a: PreviewSelection | null, channel: Channel, programme: EpgProgramme | null) =>
  !!a && a.channel.id === channel.id && (a.programme?.start ?? null) === (programme?.start ?? null);

/**
 * The guide's selected cell and what choosing cells does (spec CH-17, CH-20). It belongs to the page, not to one
 * channel list, so changing category keeps the selection and its preview.
 *
 * @param page Key the selection is kept under ("/channels", or the search's path).
 * @param from Path of the current page, so the channel page's back link returns here.
 */
export function useGuideSelection(page: string, from: string) {
  const navigate = useNavigate();
  const [selection, setSelection] = useState<PreviewSelection | null>(() => savedSelection.get(page) ?? null);
  const [retryKey, setRetryKey] = useState(0);
  // The cell keyboard focus is on (CH-20): its text shows in the preview, without playing it.
  const [browsing, setBrowsing] = useState<PreviewSelection | null>(null);
  const failed = useRef(false);

  useEffect(() => {
    savedSelection.set(page, selection);
  }, [page, selection]);

  // When the preview plays that channel, its player goes along and plays on (CH-21).
  const open = (c: Channel) => {
    handOffPreview(c.id);
    void navigate(`/channels/${c.id}`, { state: { from, autoplay: true } });
  };

  // A programme on now or a "No programme" cell: the first choice selects it and starts the preview, the next
  // opens the channel (so a double click opens it at once). After a failed preview, choosing it retries.
  const choose = (c: Channel, p: EpgProgramme | null) => {
    if (!sameCell(selection, c, p)) setSelection({ channel: c, programme: p });
    else if (failed.current) setRetryKey((k) => k + 1);
    else open(c);
  };

  return {
    selection,
    choose,
    browse: setBrowsing,
    /** Props for <GuidePreview>. */
    preview: {
      selection,
      browsing,
      retryKey,
      onFailedChange: (f: boolean) => {
        failed.current = f;
      },
      onOpen: () => {
        if (selection) open(selection.channel);
      },
    },
  };
}
