import { onChangeOf } from './management-dom.js';

// Repaint the current sample set without restarting the view's refresh cycle.
export function observeChart(canvas, draw) {
  onChangeOf(canvas, (element, _, onCleanup) => {
    if (!element) return;
    const observer = new ResizeObserver(draw);
    observer.observe(element);
    window.addEventListener('managementthemechange', draw);
    onCleanup(() => {
      observer.disconnect();
      window.removeEventListener('managementthemechange', draw);
    });
  }, { flush: 'post' });
}

export function chartPalette(element) {
  const style = getComputedStyle(element);
  const color = name => style.getPropertyValue(name).trim();
  return {
    font: '11px ' + style.fontFamily,
    text: color('--muted'),
    grid: color('--line'),
    missing: color('--chart-missing'),
    partial: color('--chart-partial'),
    traffic: color('--traffic-series') || color('--series-1'),
    color,
  };
}
