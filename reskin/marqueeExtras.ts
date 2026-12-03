// Marquee Extras: cast, trailers / behind the scenes (TMDB) and production notes (Wikipedia).
// The TMDB key below is public in the site's code. It is a free, read-only key.
export const TMDB_KEY = '1b0e727be41dd769afad317a58bab43d';
const TMDB = 'https://api.themoviedb.org/3';
const IMG = 'https://image.tmdb.org/t/p/';

const memo = new Map<string, Promise<any>>();
const getJson = (url: string): Promise<any> => {
    if (!memo.has(url)) {
        memo.set(url, fetch(url).then((r) => {
            if (!r.ok) throw new Error(String(r.status));
            return r.json();
        }).catch((e) => { memo.delete(url); throw e; }));
    }
    return memo.get(url)!;
};
const tmdb = (path: string, params: Record<string, string> = {}) =>
    getJson(`${TMDB}${path}?${new URLSearchParams({ api_key: TMDB_KEY, ...params })}`);

export const img = (path: string | null | undefined, size = 'w185') => path ? `${IMG}${size}${path}` : null;

export type Target = { imdb: string, type: 'movie' | 'series', season?: number, episode?: number, name?: string };
export type Person = { id: number, name: string, role: string, photo: string | null, guest?: boolean };
export type Clip = { key: string, name: string, type: string, official: boolean, published: string };
export type FactSection = { title: string, paragraphs: string[] };

export const parseVideoId = (id: string | null | undefined, type: string): Target | null => {
    if (typeof id !== 'string') return null;
    const [imdb, s, e] = id.split(':');
    if (!/^tt\d+$/.test(imdb)) return null;
    const t: Target = { imdb, type: type === 'series' ? 'series' : 'movie' };
    if (s && e) { t.season = Number(s); t.episode = Number(e); }
    return t;
};

export const findTmdb = async (t: Target): Promise<{ id: number, kind: 'movie' | 'tv' } | null> => {
    const r = await tmdb(`/find/${t.imdb}`, { external_source: 'imdb_id' });
    if (t.type === 'series' && r.tv_results?.[0]) return { id: r.tv_results[0].id, kind: 'tv' };
    if (r.movie_results?.[0]) return { id: r.movie_results[0].id, kind: 'movie' };
    if (r.tv_results?.[0]) return { id: r.tv_results[0].id, kind: 'tv' };
    return null;
};

export const getCast = async (t: Target): Promise<{ episode: Person[], main: Person[], crew: Person[] }> => {
    const f = await findTmdb(t);
    if (!f) return { episode: [], main: [], crew: [] };
    let episode: Person[] = [];
    if (f.kind === 'tv' && t.season && t.episode) {
        try {
            const ep = await tmdb(`/tv/${f.id}/season/${t.season}/episode/${t.episode}/credits`);
            episode = [
                ...(ep.cast || []).map((c: any) => ({ id: c.id, name: c.name, role: c.character || '', photo: img(c.profile_path) })),
                ...(ep.guest_stars || []).map((c: any) => ({ id: c.id, name: c.name, role: c.character || '', photo: img(c.profile_path), guest: true })),
            ];
        } catch (e) { /* no episode credits */ }
    }
    const credits = f.kind === 'tv' ? await tmdb(`/tv/${f.id}/aggregate_credits`) : await tmdb(`/movie/${f.id}/credits`);
    const main: Person[] = (credits.cast || []).slice(0, 40).map((c: any) => ({
        id: c.id,
        name: c.name,
        role: c.character || (c.roles || []).map((r: any) => r.character).filter(Boolean).join(' / '),
        photo: img(c.profile_path),
    }));
    const wanted = ['Director', 'Screenplay', 'Writer', 'Creator', 'Executive Producer', 'Director of Photography', 'Original Music Composer', 'Producer'];
    const seen = new Set<string>();
    const crew: Person[] = [];
    (credits.crew || []).forEach((c: any) => {
        const job = c.job || (c.jobs || [])[0]?.job;
        if (!wanted.includes(job)) return;
        const k = `${c.id}:${job}`;
        if (seen.has(k) || crew.length >= 16) return;
        seen.add(k);
        crew.push({ id: c.id, name: c.name, role: job, photo: img(c.profile_path) });
    });
    if (f.kind === 'tv') {
        try {
            const show = await tmdb(`/tv/${f.id}`);
            (show.created_by || []).forEach((c: any) => crew.unshift({ id: c.id, name: c.name, role: 'Creator', photo: img(c.profile_path) }));
        } catch (e) { /* ignore */ }
    }
    crew.sort((a, b) => wanted.indexOf(a.role) - wanted.indexOf(b.role));
    const merged: Person[] = [];
    crew.forEach((c) => {
        const same = merged.find((m) => m.id === c.id);
        if (!same) merged.push({ ...c });
        else if (!same.role.split(', ').includes(c.role)) same.role = `${same.role}, ${c.role}`;
    });
    return { episode, main, crew: merged };
};

export const getPerson = async (id: number) => {
    const p = await tmdb(`/person/${id}`, { append_to_response: 'combined_credits,external_ids' });
    const known = (p.combined_credits?.cast || [])
        .filter((c: any) => c.poster_path && (c.vote_count || 0) > 30)
        .sort((a: any, b: any) => (b.vote_count || 0) - (a.vote_count || 0))
        .slice(0, 20)
        .map((c: any) => ({ id: c.id, kind: c.media_type, title: c.title || c.name, role: c.character || '', year: (c.release_date || c.first_air_date || '').slice(0, 4), poster: img(c.poster_path, 'w185') }));
    return { name: p.name, bio: p.biography || '', photo: img(p.profile_path, 'w342'), born: p.birthday, place: p.place_of_birth, known, imdb: p.external_ids?.imdb_id || p.imdb_id || null };
};

// Opens a title from a person's filmography in Marquee by looking up its IMDb id.
export const imdbFor = async (kind: string, id: number): Promise<string | null> => {
    const r = await tmdb(`/${kind === 'tv' ? 'tv' : 'movie'}/${id}/external_ids`);
    return r.imdb_id || null;
};

const ORDER = ['Trailer', 'Teaser', 'Behind the Scenes', 'Featurette', 'Bloopers', 'Clip', 'Opening Credits'];
export const getClips = async (t: Target): Promise<Clip[]> => {
    const f = await findTmdb(t);
    if (!f) return [];
    const lists: any[] = [];
    if (f.kind === 'tv' && t.season) {
        try { lists.push(...((await tmdb(`/tv/${f.id}/season/${t.season}/videos`, { include_video_language: 'en,null' })).results || [])); } catch (e) { /* ignore */ }
    }
    lists.push(...((await tmdb(`/${f.kind}/${f.id}/videos`, { include_video_language: 'en,null' })).results || []));
    const seen = new Set<string>();
    return lists
        .filter((v) => v.site === 'YouTube' && !seen.has(v.key) && seen.add(v.key))
        .map((v) => ({ key: v.key, name: v.name, type: v.type, official: !!v.official, published: v.published_at || '' }))
        .sort((a, b) => (ORDER.indexOf(a.type) + 1 || 99) - (ORDER.indexOf(b.type) + 1 || 99) || (b.published > a.published ? 1 : -1));
};

const FACT_SECTIONS = /^(production|development|pre-production|writing|casting|filming|principal photography|post-production|visual effects|music|soundtrack|design|costume|cinematography|conception|background|themes|inspiration|reception|accolades|legacy|box office)/i;
const SKIP = /^(cast|plot|synopsis|episodes|references|external links|see also|notes|further reading|home media|release)$/i;

export const getFacts = async (t: Target): Promise<{ sections: FactSection[], url: string | null }> => {
    const q = `SELECT ?a WHERE { ?i wdt:P345 "${t.imdb}" . ?a schema:about ?i ; schema:isPartOf <https://en.wikipedia.org/> } LIMIT 1`;
    const wd = await getJson(`https://query.wikidata.org/sparql?format=json&query=${encodeURIComponent(q)}`);
    const url: string | undefined = wd?.results?.bindings?.[0]?.a?.value;
    if (!url) return { sections: [], url: null };
    const title = decodeURIComponent(url.split('/wiki/')[1]);
    const r = await getJson(`https://en.wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&exsectionformat=wiki&redirects=1&format=json&origin=*&titles=${encodeURIComponent(title)}`);
    const page: any = Object.values(r?.query?.pages || {})[0];
    const text: string = page?.extract || '';
    const parts = text.split(/\n(={2,4}) ([^=\n]+?) \1\n/);
    const sections: FactSection[] = [];
    let parent = '';
    for (let i = 1; i < parts.length; i += 3) {
        const level = parts[i].length;
        const name = parts[i + 1].trim();
        const body = (parts[i + 2] || '').trim();
        if (level === 2) parent = name;
        if (SKIP.test(name)) continue;
        if (!FACT_SECTIONS.test(name) && !FACT_SECTIONS.test(parent)) continue;
        if (/^(reception|accolades|box office|legacy)/i.test(parent) && level > 2) continue;
        const paragraphs = body.split(/\n+/).map((p) => p.trim()).filter((p) => p.length > 60);
        if (!paragraphs.length) continue;
        sections.push({ title: level === 2 || name === parent ? name : `${parent} · ${name}`, paragraphs });
    }
    return { sections, url };
};
