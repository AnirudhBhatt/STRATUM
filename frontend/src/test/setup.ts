import '@testing-library/jest-dom/vitest';
import { cleanup } from '@testing-library/react';
import { afterEach } from 'vitest';

afterEach(() => cleanup());

// jsdom lacks these browser APIs that Radix, cmdk and Recharts use.
class ResizeObserverStub {
  observe() {}
  unobserve() {}
  disconnect() {}
}
globalThis.ResizeObserver ??= ResizeObserverStub as unknown as typeof ResizeObserver;
Element.prototype.scrollIntoView ??= function scrollIntoView() {};
Element.prototype.hasPointerCapture ??= () => false;
Element.prototype.releasePointerCapture ??= () => {};
window.matchMedia ??= ((query: string) => ({
  matches: false, media: query, onchange: null,
  addListener: () => {}, removeListener: () => {}, addEventListener: () => {}, removeEventListener: () => {}, dispatchEvent: () => false,
})) as typeof window.matchMedia;
// Motion's whileInView needs IntersectionObserver; report nothing as intersecting.
class IntersectionObserverStub {
  readonly root = null;
  readonly rootMargin = '';
  readonly thresholds = [];
  observe() {}
  unobserve() {}
  disconnect() {}
  takeRecords() { return []; }
}
globalThis.IntersectionObserver ??= IntersectionObserverStub as unknown as typeof IntersectionObserver;
// jsdom has no SVG geometry. The 2D topology view animates particles along edge paths with these,
// and a frame that lands during a test would otherwise throw an uncaught error.
const svgGeometry = SVGElement.prototype as unknown as Pick<SVGPathElement, 'getTotalLength' | 'getPointAtLength'>;
svgGeometry.getTotalLength ??= () => 0;
svgGeometry.getPointAtLength ??= () => ({ x: 0, y: 0 }) as DOMPoint;
