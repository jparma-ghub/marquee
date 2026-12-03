// Marquee: Discover opens as scrolling rows grouped by category (Popular & new, Streaming services,
// Awards, Genres, Critics' picks, your other add-ons). "See all" opens Stremio's full grid for that catalog.
import React, { useEffect, useMemo, useRef, useState } from 'react';
import Icon from '@stremio/stremio-icons/react';
import { useProfile } from 'stremio/common';
import { Button, MetaItem } from 'stremio/components';
import styles from './DiscoverRows.less';

type Row = { key: string, title: string, base: string, transportUrl: string, type: string, id: string, genre?: string };
type Section = { name: string, rows: Row[] };

const YEAR = new Date().getFullYear();
const CINEMETA_GENRES = ['Action', 'Comedy', 'Drama', 'Crime', 'Thriller', 'Horror', 'Sci-Fi', 'Romance', 'Animation', 'Documentary'];
const typeLabel = (t: string) => t === 'series' ? 'Shows' : t === 'movie' ? 'Movies' : t;
const baseOf = (u: string) => u.replace(/\/manifest\.json(\?.*)?$/, '');
const OPEN_KEY = 'marquee.discover.closed';

const loadClosed = (): string[] => { try { return JSON.parse(localStorage.getItem(OPEN_KEY) || '[]'); } catch (e) { return []; } };

const buildSections = (addons: Addon[]): Section[] => {
    const popular: Row[] = [], services: Row[] = [], awards: Row[] = [], genres: Row[] = [], critics: Row[] = [], others: Row[] = [];
    const row = (a: Addon, c: any, title: string, genre?: string): Row => ({
        key: `${a.transportUrl}|${c.type}|${c.id}|${genre || ''}`, title, base: baseOf(a.transportUrl), transportUrl: a.transportUrl, type: c.type, id: c.id, genre,
    });
    let marqueeGenres = false;
    addons.forEach((a: any) => {
        const isCinemeta = a.manifest.id === 'com.linvo.cinemeta';
        const isMarquee = a.manifest.id === 'community.marquee.collections';
        (a.manifest.catalogs || []).forEach((c: any) => {
            const extra = Array.isArray(c.extra) ? c.extra : [];
            const required = extra.some((e: any) => e.isRequired) || (Array.isArray(c.extraRequired) && c.extraRequired.length > 0);
            if (isCinemeta) {
                if (c.id === 'top') popular.push(row(a, c, `Popular ${typeLabel(c.type).toLowerCase()}`));
                if (c.id === 'year') popular.push(row(a, c, `New ${typeLabel(c.type).toLowerCase()}`, String(YEAR)));
                return;
            }
            if (required) return;
            if (isMarquee) {
                if (c.id.startsWith('trend-')) popular.unshift(row(a, c, c.name));
                else if (c.id.startsWith('svc-')) services.push(row(a, c, `${c.name} · ${typeLabel(c.type)}`));
                else if (c.id.startsWith('genre-')) { marqueeGenres = true; genres.push(row(a, c, c.name)); }
                else if (c.id.startsWith('top-')) critics.push(row(a, c, c.name));
                else awards.push(row(a, c, c.name));
                return;
            }
            if (c.type === 'movie' || c.type === 'series') others.push(row(a, c, `${c.name || c.id} · ${typeLabel(c.type)}`));
        });
    });
    if (!marqueeGenres) {
        const cine: any = addons.find((a: any) => a.manifest.id === 'com.linvo.cinemeta');
        const top = cine && (cine.manifest.catalogs || []).find((c: any) => c.id === 'top' && c.type === 'movie');
        if (top) CINEMETA_GENRES.forEach((g) => genres.push(row(cine, top, g, g)));
    }
    return [
        { name: 'Popular & new', rows: popular },
        { name: 'Streaming services', rows: services },
        { name: 'Awards', rows: awards },
        { name: 'Genres', rows: genres },
        { name: 'Critics\' picks', rows: critics },
        { name: 'From your add-ons', rows: others },
    ].filter((s) => s.rows.length > 0);
};

const DiscoverRow = ({ row }: { row: Row }) => {
    const ref = useRef<HTMLDivElement>(null);
    const [items, setItems] = useState<any[] | null>(null);
    const [visible, setVisible] = useState(false);
    useEffect(() => {
        if (!ref.current) return;
        const io = new IntersectionObserver((entries) => { if (entries.some((e) => e.isIntersecting)) { setVisible(true); io.disconnect(); } }, { rootMargin: '600px' });
        io.observe(ref.current);
        return () => io.disconnect();
    }, []);
    useEffect(() => {
        if (!visible) return;
        const path = `${row.base}/catalog/${row.type}/${encodeURIComponent(row.id)}${row.genre ? `/genre=${encodeURIComponent(row.genre)}` : ''}.json`;
        fetch(path).then((r) => r.json()).then((j) => setItems((j.metas || []).slice(0, 30))).catch(() => setItems([]));
    }, [visible, row]);
    const seeAll = `#/discover/${encodeURIComponent(row.transportUrl)}/${row.type}/${encodeURIComponent(row.id)}${row.genre ? `?genre=${encodeURIComponent(row.genre)}` : ''}`;
    if (items !== null && items.length === 0) return null;
    return (
        <div ref={ref} className={styles['row']}>
            <div className={styles['row-header']}>
                <div className={styles['row-title']}>{row.title}</div>
                <Button className={styles['see-all']} href={seeAll} title={'See all'}>
                    <span>See all</span>
                    <Icon className={styles['see-all-icon']} name={'chevron-forward'} />
                </Button>
            </div>
            <div className={styles['row-items']}>
                {
                    items === null ?
                        Array.from({ length: 8 }, (_, i) => <div key={i} className={styles['placeholder']} />)
                        :
                        items.map((m) => (
                            <MetaItem
                                key={m.id}
                                className={styles['item']}
                                type={m.type || row.type}
                                name={m.name}
                                poster={m.poster}
                                posterShape={'poster'}
                                href={`#/detail/${m.type || row.type}/${encodeURIComponent(m.id)}`}
                            />
                        ))
                }
            </div>
        </div>
    );
};

const DiscoverRows = () => {
    const profile: any = useProfile();
    const sections = useMemo(() => buildSections(profile.addons || []), [profile.addons]);
    const [closed, setClosed] = useState<string[]>(loadClosed());
    const toggle = (name: string) => {
        const next = closed.includes(name) ? closed.filter((n) => n !== name) : [...closed, name];
        setClosed(next);
        try { localStorage.setItem(OPEN_KEY, JSON.stringify(next)); } catch (e) { /* ignore */ }
    };
    return (
        <div className={styles['discover-rows']}>
            {
                sections.map((s) => {
                    const open = !closed.includes(s.name);
                    return (
                        <section key={s.name} className={styles['section']}>
                            <Button className={styles['section-header']} onClick={() => toggle(s.name)} aria-expanded={open} title={open ? 'Collapse' : 'Expand'}>
                                <Icon className={styles['section-icon']} name={open ? 'chevron-down' : 'chevron-forward'} />
                                <span>{s.name}</span>
                                <span className={styles['section-count']}>{s.rows.length}</span>
                            </Button>
                            {open ? s.rows.map((r) => <DiscoverRow key={r.key} row={r} />) : null}
                        </section>
                    );
                })
            }
        </div>
    );
};

export default DiscoverRows;
