// Marquee: fill the calendar with popular movies arriving on streaming, rent or buy, and new episodes of
// popular shows, from the Marquee Collections add-on. Your own library's episodes stay as they are.
import { useEffect, useMemo, useState } from 'react';

const RELEASES_URL = 'https://jparma-ghub.github.io/marquee/addon/calendar.json';

type Release = { date: string, type: string, id: string, name: string, poster?: string, label: string, season?: number, episode?: number };

let cache: Release[] | null = null;

const useReleases = (calendar: any) => {
    const [releases, setReleases] = useState<Release[]>(cache || []);
    useEffect(() => {
        if (cache) return;
        fetch(RELEASES_URL).then((r) => r.ok ? r.json() : []).then((list) => { cache = Array.isArray(list) ? list : []; setReleases(cache); }).catch(() => {});
    }, []);
    return useMemo(() => {
        const sel = calendar.selected;
        if (!sel || releases.length === 0) return calendar;
        const byDay = new Map<number, any[]>();
        releases.forEach((r) => {
            const [y, m, d] = r.date.split('-').map(Number);
            if (y !== sel.year || m !== sel.month) return;
            const href = r.type === 'series' && r.season ? `#/detail/series/${r.id}/${r.id}:${r.season}:${r.episode}` : `#/detail/${r.type}/${r.id}`;
            const item = {
                id: `marquee:${r.id}:${r.season || 0}:${r.episode || 0}`, name: r.name, poster: r.poster, title: r.label,
                season: r.season, episode: r.episode, deepLinks: { metaDetailsStreams: href, metaDetailsVideos: href },
            };
            byDay.set(d, [...(byDay.get(d) || []), item]);
        });
        if (byDay.size === 0) return calendar;
        const items = (calendar.items || []).map((day: any) => {
            const extra = byDay.get(day.date.day) || [];
            const seen = new Set(day.items.map((i: any) => `${i.id}:${i.season || 0}:${i.episode || 0}`));
            return { ...day, items: [...day.items, ...extra.filter((e) => !seen.has(e.id.replace('marquee:', '')))] };
        });
        return { ...calendar, items };
    }, [calendar, releases]);
};

export default useReleases;
