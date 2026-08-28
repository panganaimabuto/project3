import "@testing-library/jest-dom/vitest";

// jsdom implements no layout, so scrollIntoView does not exist on elements.
// The chat transcript calls it to keep the newest message in view. Stubbing it
// here rather than guarding in the component keeps a jsdom limitation out of
// production code.
if (!Element.prototype.scrollIntoView) {
  Element.prototype.scrollIntoView = function scrollIntoView() {
    /* no layout in jsdom */
  };
}
