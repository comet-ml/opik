import React, { useLayoutEffect } from "react";

// A tile shows what fits: items carry their place in the drop order as data-drop, lowest dropped first. It measures
// again only when the box's size or text changes. jsdom has no layout, so nothing is dropped in unit tests.
const useDropOverflow = (
  ref: React.RefObject<HTMLElement | null>,
  width: number,
  height: number,
  text: string,
) =>
  useLayoutEffect(() => {
    const box = ref.current;
    if (!box) return;
    const items = Array.from(
      box.querySelectorAll<HTMLElement>("[data-drop]"),
    ).sort((a, b) => Number(a.dataset.drop) - Number(b.dataset.drop));
    items.forEach((item) => (item.style.display = ""));
    for (const item of items) {
      if (box.scrollHeight <= box.clientHeight) break;
      item.style.display = "none";
    }
  }, [ref, width, height, text]);

export default useDropOverflow;
