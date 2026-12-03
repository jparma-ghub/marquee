// Marquee TV app bridge. Inside the Android TV app, window.MarqueeTV is provided by the app and plays
// videos in its built-in player (4K HEVC, MKV, DTS). Elsewhere this does nothing.
import { fetchSegments, getSkipPrefs } from './marqueeSkips';

declare global {
    interface Window {
        MarqueeTV?: { play: (cfg: string) => void, version?: () => string },
        __marqueeTvResult?: (json: string) => void,
    }
}

export const isTvApp = () => typeof window !== 'undefined' && !!window.MarqueeTV;

// Stremio stores colours as #RRGGBBAA; the TV player reads rgba().
const toRgba = (hex: string | null | undefined, fallback: string) => {
    if (typeof hex !== 'string' || !/^#[0-9a-f]{6,8}$/i.test(hex)) return fallback;
    const n = (i: number) => parseInt(hex.slice(i, i + 2), 16);
    const a = hex.length === 9 ? n(7) / 255 : 1;
    return `rgba(${n(1)},${n(3)},${n(5)},${a.toFixed(2)})`;
};

export type TvResult = { positionMs: number, durationMs: number, ended: boolean, next?: boolean, error?: string };

export const playOnTv = async (opts: {
    url: string, title: string, videoId: string | null, startMs: number, hasNext: boolean,
    subtitles: { url: string, lang: string }[], settings: any, headers?: Record<string, string>,
    onResult: (r: TvResult) => void,
}) => {
    const segments = await Promise.race([fetchSegments(opts.videoId), new Promise<any[]>((r) => setTimeout(() => r([]), 2500))]);
    const prefs = getSkipPrefs();
    const s = opts.settings || {};
    const bg = toRgba(s.subtitlesBackgroundColor, 'rgba(0,0,0,0)');
    window.__marqueeTvResult = (json: string) => {
        window.__marqueeTvResult = undefined;
        try { opts.onResult(JSON.parse(json)); } catch (e) { opts.onResult({ positionMs: 0, durationMs: 0, ended: false, error: 'Bad result' }); }
    };
    window.MarqueeTV!.play(JSON.stringify({
        url: opts.url,
        title: opts.title,
        videoId: opts.videoId,
        startMs: Math.max(0, Math.round(opts.startMs || 0)),
        hasNext: opts.hasNext,
        headers: opts.headers || {},
        subs: opts.subtitles.filter((x) => typeof x?.url === 'string').map((x) => ({ url: x.url, lang: x.lang || '' })),
        subStyle: {
            color: toRgba(s.subtitlesTextColor, 'rgba(255,255,255,1)'),
            bg: /,0\.00\)$/.test(bg) ? 'none' : bg,
            size: String((Number(s.subtitlesSize) || 100) / 100),
            lang: s.subtitlesLanguage || 'eng',
        },
        autoSkip: prefs.auto ? { intro: prefs.intro, recap: prefs.recap, credits: prefs.credits } : {},
        segments: segments
            .filter((x) => (prefs as any)[x.kind])
            .map((x) => ({ kind: x.kind, startMs: x.from, endMs: x.to === null ? -1 : x.to })),
    }));
};
