// Marquee app (TV and phone): runs before the interface starts.
// On a TV it lays the page out at a set width (the TV shrinks it to fit, so the stock Stremio interface
// isn't oversized), switches off effects that are slow on TV graphics chips, and adds fast remote
// navigation for rows. On a phone nothing here changes the look.
const bridge: any = typeof window !== 'undefined' ? (window as any).MarqueeTV : null;
const isTv = !!bridge && (() => { try { return typeof bridge.isTv !== 'function' || bridge.isTv(); } catch (e) { return true; } })();

if (isTv) {
    const width = (() => { try { return Number(localStorage.getItem('marquee.tvWidth')) || 1440; } catch (e) { return 1440; } })();
    const meta = document.querySelector('meta[name="viewport"]');
    if (meta) meta.setAttribute('content', `width=${width}, user-scalable=no`);
    document.documentElement.classList.add('marquee-tv');
    const style = document.createElement('style');
    style.textContent = `
        html.marquee-tv *, html.marquee-tv *::before, html.marquee-tv *::after {
            backdrop-filter: none !important;
            -webkit-backdrop-filter: none !important;
            scroll-behavior: auto !important;
            transition: none !important;
            animation: none !important;
        }
        html.marquee-tv [data-mq-items] {
            overflow-x: auto !important;
            overflow-y: hidden !important;
            scrollbar-width: none;
            padding: 0.35rem 0 0.5rem;
        }
        html.marquee-tv [data-mq-items]::-webkit-scrollbar { display: none; }
        html.marquee-tv [data-mq-items] > * {
            display: block !important;
            flex: 0 0 9.5rem !important;
            width: 9.5rem !important;
            max-width: 9.5rem !important;
            box-sizing: border-box;
        }
        html.marquee-tv [data-mq-items][data-mq-shape="landscape"] > * { flex-basis: 17rem !important; width: 17rem !important; max-width: 17rem !important; }
    `;
    document.head.appendChild(style);

    // Remote navigation along rows: one poster per press, back to the first at the end of a row,
    // and up/down straight between rows, keeping the row fully in view.
    const focusIn = (el: Element | null | undefined) => {
        if (!el) return false;
        const f = (el.matches('a[href], button, [tabindex]:not([tabindex="-1"])') ? el : el.querySelector('a[href], button, [tabindex]:not([tabindex="-1"])')) as HTMLElement | null;
        if (!f) return false;
        f.focus({ preventScroll: true });
        return true;
    };
    const keepInRow = (card: Element) => {
        const items = card.parentElement as HTMLElement;
        const r = card.getBoundingClientRect(); const box = items.getBoundingClientRect();
        if (r.left < box.left + 40) items.scrollLeft -= (box.left + 40 - r.left);
        else if (r.right > box.right - 40) items.scrollLeft += (r.right - (box.right - 40));
    };
    const scroller = (el: Element) => {
        let p = el.parentElement;
        while (p && p !== document.body) {
            const o = getComputedStyle(p).overflowY;
            if ((o === 'auto' || o === 'scroll') && p.scrollHeight > p.clientHeight) return p;
            p = p.parentElement;
        }
        return null;
    };
    const alignRow = (items: Element) => {
        const row = (items.closest('[data-mq-row]') ?? items) as HTMLElement;
        const sc = scroller(row);
        if (!sc) return;
        const top = row.getBoundingClientRect().top - sc.getBoundingClientRect().top;
        const bottom = row.getBoundingClientRect().bottom - sc.getBoundingClientRect().bottom;
        if (top < 0) sc.scrollTop += top - 8;
        else if (bottom > 0) sc.scrollTop += bottom + 8;
    };
    window.addEventListener('keydown', (e) => {
        if (!['ArrowRight', 'ArrowLeft', 'ArrowUp', 'ArrowDown'].includes(e.key)) return;
        const target = e.target as Element;
        if (!(target instanceof Element)) return;
        const items = target.closest('[data-mq-items]') as HTMLElement | null;
        if (!items) return;
        const card = Array.from(items.children).find((c) => c.contains(target));
        if (!card) return;
        const done = () => { e.preventDefault(); e.stopPropagation(); };
        if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
            let next = e.key === 'ArrowRight' ? card.nextElementSibling : card.previousElementSibling;
            if (!next && e.key === 'ArrowRight') {
                if (items.dataset.mqComplete !== 'true') { done(); return; }
                items.scrollLeft = 0;
                next = items.firstElementChild;
            }
            if (!next) return;
            if (focusIn(next)) { keepInRow(next); done(); }
            return;
        }
        const all = Array.from(document.querySelectorAll('[data-mq-items]')).filter((el) => (el as HTMLElement).offsetParent !== null && el.children.length);
        const to = all[all.indexOf(items) + (e.key === 'ArrowDown' ? 1 : -1)];
        if (!to) return;
        const x = card.getBoundingClientRect().left;
        let best: Element | null = null; let bestD = Infinity;
        for (const c of Array.from(to.children)) {
            const d = Math.abs(c.getBoundingClientRect().left - x);
            if (d < bestD) { bestD = d; best = c; }
            if (d > bestD + 400) break;
        }
        if (focusIn(best)) { keepInRow(best!); alignRow(to); done(); }
    }, true);
}

export const isTvMode = isTv;
export {};
