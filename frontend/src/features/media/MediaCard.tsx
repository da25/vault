"use client";

import { useLayoutEffect, useRef, useState, type RefObject } from "react";
import Image from "next/image";
import { TrailerPlayer } from "./TrailerPlayer";
import { DebridEntryPicker } from "./DebridEntryPicker";
import type { Media } from "./queries";

function Artwork({ media, expanded = false, eager = false }: { media: Media; expanded?: boolean; eager?: boolean }) {
  const [failed, setFailed] = useState(false);
  const art = failed ? undefined : media.artwork_url;
  return art ? (
    <Image src={art} alt="" fill loading={expanded || eager ? "eager" : "lazy"} sizes={expanded ? "(max-width: 750px) 96vw, 840px" : "(max-width: 560px) 94vw, (max-width: 920px) 48vw, 32vw"} className="shelf-artwork" onError={() => setFailed(true)} />
  ) : (
    <span className="shelf-placeholder" aria-hidden="true">{!expanded && media.title}</span>
  );
}

type PreviewPhase = "open" | "closing";

export function MediaCard({ media, eager, phase, onSelect, onClose, onExited, sound }: {
  media: Media;
  eager: boolean;
  phase?: PreviewPhase;
  onSelect: (button: HTMLButtonElement) => void;
  onClose: () => void;
  onExited: (id: string) => void;
  sound: boolean;
}) {
  const trigger = useRef<HTMLButtonElement>(null);
  const trailerPositions = useRef(new Map<string, number>());
  const previewId = `media-preview-${media.id}`;

  return (
    <div className="shelf-card-slot" data-preview={phase}>
      <button ref={trigger} type="button" className="shelf-card" aria-label={media.title}
        aria-expanded={phase === "open"} aria-controls={phase === "open" ? previewId : undefined}
        onClick={(event) => onSelect(event.currentTarget)}>
        <Artwork media={media} eager={eager} />
      </button>
      {phase && <MediaPreview trailerPositions={trailerPositions} media={media} id={previewId} phase={phase} sound={sound}
        onClose={() => {
          trigger.current?.focus({ preventScroll: true });
          onClose();
        }} onExited={onExited} />}
    </div>
  );
}

function MediaPreview({ media, id, phase, onClose, onExited, sound, trailerPositions }: {
  trailerPositions: RefObject<Map<string, number>>;
  media: Media;
  id: string;
  phase: PreviewPhase;
  onClose: () => void;
  onExited: (id: string) => void;
  sound: boolean;
}) {
  const preview = useRef<HTMLElement>(null);
  const closeButton = useRef<HTMLButtonElement>(null);
  const closing = phase === "closing";

  useLayoutEffect(() => {
    const node = preview.current;
    const slot = node?.parentElement;
    if (!node || !slot) return;

    function position(node: HTMLElement, slot: HTMLElement) {
      const card = slot.getBoundingClientRect();
      const toolbarBottom = slot.closest("main")?.querySelector("header")?.getBoundingClientRect().bottom ?? 0;
      const gutter = 12;
      const topEdge = Math.max(gutter, toolbarBottom + gutter);
      const width = Math.max(card.width, Math.min(
        card.width * 1.75, 840, document.documentElement.clientWidth - 2 * gutter,
        (window.innerHeight - topEdge - gutter) * 16 / 9,
      ));
      const height = width * 9 / 16;
      const left = Math.max(gutter, Math.min(
        card.left + (card.width - width) / 2, document.documentElement.clientWidth - gutter - width,
      )) - card.left;
      // Keep the preview attached to its row even if the card has scrolled offscreen.
      const top = card.bottom <= topEdge || card.top >= window.innerHeight
        ? (card.height - height) / 2
        : Math.max(topEdge, Math.min(
          card.top + (card.height - height) / 2, window.innerHeight - gutter - height,
        )) - card.top;

      node.style.width = `${width}px`;
      node.style.left = `${left}px`;
      node.style.top = `${top}px`;
      node.style.setProperty("--preview-x", `${-left}px`);
      node.style.setProperty("--preview-y", `${-top}px`);
      node.style.setProperty("--preview-scale", String(card.width / width));
    }

    const reposition = () => position(node, slot);
    reposition();
    const observer = new ResizeObserver(reposition);
    observer.observe(slot);
    window.addEventListener("resize", reposition);
    return () => {
      observer.disconnect();
      window.removeEventListener("resize", reposition);
    };
  }, []);

  useLayoutEffect(() => {
    if (!closing) {
      closeButton.current?.focus({ preventScroll: true });
      return;
    }
    let cancelled = false;
    const transitions = preview.current?.getAnimations() ?? [];
    void Promise.allSettled(transitions.map((transition) => transition.finished)).then(() => {
      if (!cancelled) onExited(media.id);
    });
    return () => { cancelled = true; };
  }, [closing, media.id, onExited]);

  return (
    <section ref={preview} id={id} className="trailer-preview" aria-labelledby={`${id}-title`} inert={closing}>
      <div className="trailer-stage">
        <Artwork media={media} expanded />
        {!closing && media.youtube_trailer_key && <TrailerPlayer positions={trailerPositions} key={media.youtube_trailer_key} videoId={media.youtube_trailer_key} title={media.title} />}
        <div className="trailer-heading">
          <h2 id={`${id}-title`}>{media.title}{media.year && <span> · {media.year}</span>}</h2>
          <button ref={closeButton} type="button" className="trailer-close" onClick={onClose} aria-label="Close preview">
            <svg viewBox="0 0 20 20" aria-hidden="true"><path d="m5 5 10 10M15 5 5 15" /></svg>
          </button>
        </div>
        {!closing && <DebridEntryPicker mediaId={media.id} sound={sound} />}
      </div>
    </section>
  );
}
