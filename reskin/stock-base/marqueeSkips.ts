// Marquee: intro / recap / credits timings from TheIntroDB, with auto-skip.
import { useEffect, useState } from 'react';

export type SkipKind = 'intro' | 'recap' | 'credits';
export type Segment = { kind: SkipKind, from: number, to: number | null };

type Prefs = { auto: boolean, intro: boolean, recap: boolean, credits: boolean };
const KEY = 'marquee.skips';
const DEFAULTS: Prefs = { auto: true, intro: true, recap: true, credits: false };

export const getSkipPrefs = (): Prefs => {
    try { return { ...DEFAULTS, ...JSON.parse(localStorage.getItem(KEY) || '{}') }; } catch (e) { return { ...DEFAULTS }; }
};
export const setSkipPrefs = (patch: Partial<Prefs>) => {
    const next = { ...getSkipPrefs(), ...patch };
    try { localStorage.setItem(KEY, JSON.stringify(next)); } catch (e) { /* ignore */ }
    window.dispatchEvent(new Event('marquee-skips'));
    return next;
};
export const useSkipPrefs = (): [Prefs, (p: Partial<Prefs>) => void] => {
    const [prefs, setPrefs] = useState(getSkipPrefs);
    useEffect(() => {
        const on = () => setPrefs(getSkipPrefs());
        window.addEventListener('marquee-skips', on);
        return () => window.removeEventListener('marquee-skips', on);
    }, []);
    return [prefs, (p) => setPrefs(setSkipPrefs(p))];
};

const cache = new Map<string, Segment[]>();

// Same lookup as useSkipSegments, as a promise (used when handing playback to the TV app's player).
export const fetchSegments = async (videoId: string | null | undefined): Promise<Segment[]> => {
    if (typeof videoId !== 'string') return [];
    if (cache.has(videoId)) return cache.get(videoId)!;
    const [imdb, season, episode] = videoId.split(':');
    if (!/^tt\d+$/.test(imdb)) return [];
    const params = new URLSearchParams({ imdb_id: imdb });
    if (season && episode) { params.set('season', season); params.set('episode', episode); }
    try {
        const json = await fetch(`https://api.theintrodb.org/v4/media?${params}`).then((r) => r.ok ? r.json() : null);
        const out: Segment[] = [];
        (['recap', 'intro', 'credits'] as SkipKind[]).forEach((kind) => {
            const list = json && Array.isArray(json[kind]) ? json[kind] : [];
            list.forEach((x: any) => {
                if (typeof x?.start_ms !== 'number' && kind === 'credits') return;
                const from = typeof x?.start_ms === 'number' ? x.start_ms : 0;
                const to = typeof x?.end_ms === 'number' ? x.end_ms : null;
                if (kind !== 'credits' && to === null) return;
                out.push({ kind, from, to });
            });
        });
        cache.set(videoId, out);
        return out;
    } catch (e) { return []; }
};

// videoId looks like "tt0903747:1:2" for episodes or "tt0903747" for movies.
export const useSkipSegments = (videoId: string | null | undefined): Segment[] => {
    const [segments, setSegments] = useState<Segment[]>([]);
    useEffect(() => {
        setSegments([]);
        if (typeof videoId !== 'string') return;
        const [imdb, season, episode] = videoId.split(':');
        if (!/^tt\d+$/.test(imdb)) return;
        const key = videoId;
        if (cache.has(key)) { setSegments(cache.get(key)!); return; }
        const params = new URLSearchParams({ imdb_id: imdb });
        if (season && episode) { params.set('season', season); params.set('episode', episode); }
        let cancelled = false;
        fetch(`https://api.theintrodb.org/v4/media?${params}`)
            .then((r) => r.ok ? r.json() : null)
            .then((json) => {
                const out: Segment[] = [];
                (['recap', 'intro', 'credits'] as SkipKind[]).forEach((kind) => {
                    const list = json && Array.isArray(json[kind]) ? json[kind] : json && json[kind] ? [json[kind]] : [];
                    list.forEach((s: any) => {
                        const from = typeof s?.start_ms === 'number' ? s.start_ms : (kind === 'credits' ? null : 0);
                        const to = typeof s?.end_ms === 'number' ? s.end_ms : null;
                        if (from === null) return;
                        if (to !== null && to - from < 3000) return;
                        if (kind !== 'credits' && to === null) return;
                        out.push({ kind, from, to });
                    });
                });
                cache.set(key, out);
                if (!cancelled) setSegments(out);
            })
            .catch(() => { cache.set(key, []); });
        return () => { cancelled = true; };
    }, [videoId]);
    return segments;
};
