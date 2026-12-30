const EXPAND_SCALE = 1.75;
const MAX_EXPAND_WIDTH = 920;
const BOX_POSITION_EPSILON_PX = 0.5;
const BOX_SCALE_EPSILON = 0.002;
const STAGE_GUTTER_PX = 16;
const STAGE_TOP_EDGE_PX = 60;
const MIN_ORIGIN_SCALE_DELTA = 0.001;

export interface StageBox {
  width: number;
  left: number;
  top: number;
  scale: number;
  originX: string;
  originY: string;
}

export function sameBox(a: StageBox | null, b: StageBox): boolean {
  return (
    a !== null &&
    Math.abs(a.width - b.width) < BOX_POSITION_EPSILON_PX &&
    Math.abs(a.left - b.left) < BOX_POSITION_EPSILON_PX &&
    Math.abs(a.top - b.top) < BOX_POSITION_EPSILON_PX &&
    Math.abs(a.scale - b.scale) < BOX_SCALE_EPSILON &&
    a.originX === b.originX &&
    a.originY === b.originY
  );
}

/**
 * Computes the shelf-anchored expanded `StageBox` geometry for a movie card.
 * Called in the click handler before state updates so layout is read while clean (no forced reflow).
 */
export function measureStageBox(
  anchor: HTMLElement | null | undefined,
  shelf: HTMLElement | null | undefined,
): StageBox | null {
  if (!anchor || !shelf) return null;
  const card = anchor.getBoundingClientRect();
  const shelfRect = shelf.getBoundingClientRect();
  const shelfStyle = getComputedStyle(shelf);
  const padL = parseFloat(shelfStyle.paddingLeft) || 0;
  const padR = parseFloat(shelfStyle.paddingRight) || 0;
  const padT = parseFloat(shelfStyle.paddingTop) || 0;
  const padB = parseFloat(shelfStyle.paddingBottom) || 0;

  const cardLeftInShelf = card.left - shelfRect.left;
  const cardTopInShelf = card.top - shelfRect.top;
  const minLeft = padL;
  const maxRight = shelfRect.width - padR;
  const availableWidth = Math.max(card.width, maxRight - minLeft);

  const width = Math.max(
    card.width,
    Math.min(
      card.width * EXPAND_SCALE,
      MAX_EXPAND_WIDTH,
      availableWidth,
      ((window.innerHeight - STAGE_TOP_EDGE_PX - STAGE_GUTTER_PX) * 16) / 9,
    ),
  );
  const height = (width * 9) / 16;
  const leftInShelf = Math.max(
    minLeft,
    Math.min(cardLeftInShelf + (card.width - width) / 2, maxRight - width),
  );

  const minTop = padT;
  const maxBottom = shelfRect.height - padB;
  const maxTop =
    maxBottom - minTop >= height
      ? maxBottom - height
      : Math.max(minTop, cardTopInShelf + (card.height - height) / 2);
  const topInShelf = Math.max(
    minTop,
    Math.min(cardTopInShelf + (card.height - height) / 2, maxTop),
  );

  const relLeft = leftInShelf - cardLeftInShelf;
  const relTop = topInShelf - cardTopInShelf;
  const scale = card.width / width;
  const denom = 1 - scale;
  return {
    width,
    left: leftInShelf,
    top: topInShelf,
    scale,
    originX:
      denom > MIN_ORIGIN_SCALE_DELTA
        ? `${Math.max(0, Math.min(100, (-relLeft / denom / width) * 100))}%`
        : "50%",
    originY:
      denom > MIN_ORIGIN_SCALE_DELTA
        ? `${Math.max(0, Math.min(100, (-relTop / denom / height) * 100))}%`
        : "50%",
  };
}
