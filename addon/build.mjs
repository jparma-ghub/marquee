// Builds the "Marquee Collections" Stremio add-on as static files in docs/addon/.
// Award lists come from Wikidata (no key needed). If a TMDB_KEY secret is set, it also builds
// streaming-service, genre and critics' rows. Runs daily on GitHub Actions.
import { mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';

const OUT = path.resolve('docs/addon');
const UA = 'MarqueeCollections/1.0 (https://github.com/jparma-ghub/marquee)';
const TMDB_KEY = process.env.TMDB_KEY || '';
const poster = id => `https://images.metahub.space/poster/medium/${id}/img`;
const sleep = ms => new Promise(r => setTimeout(r, ms));

async function getJSON(url, headers = {}) {
  for (let i = 0; i < 4; i++) {
    const r = await fetch(url, { headers: { 'User-Agent': UA, ...headers } });
    if (r.ok) return r.json();
    if (r.status === 429 || r.status >= 500) { await sleep(3000 * (i + 1)); continue; }
    throw new Error(`${r.status} ${url.slice(0, 120)}`);
  }
  throw new Error('gave up: ' + url.slice(0, 120));
}

async function award(q, nominees) {
  const won = `{ ?film p:P166 ?st. ?st ps:P166 wd:${q}. OPTIONAL { ?st pq:P585 ?d } BIND(true AS ?won) }`;
  const nom = `{ ?film p:P1411 ?st. ?st ps:P1411 wd:${q}. OPTIONAL { ?st pq:P585 ?d } BIND(false AS ?won) }`;
  const sparql = `SELECT ?imdb ?filmLabel ?year ?won WHERE { ${nominees ? won + ' UNION ' + nom : won} ?film wdt:P345 ?imdb. BIND(YEAR(?d) AS ?year) OPTIONAL { ?film rdfs:label ?filmLabel FILTER(LANG(?filmLabel) = "en") } }`;
  const r = await getJSON('https://query.wikidata.org/sparql?format=json&query=' + encodeURIComponent(sparql), { Accept: 'application/sparql-results+json' });
  const byId = new Map();
  for (const b of r.results.bindings) {
    const id = b.imdb.value; if (!/^tt\d+$/.test(id)) continue;
    const w = b.won?.value === 'true'; const y = b.year ? +b.year.value : 0; const prev = byId.get(id);
    byId.set(id, { id, name: b.filmLabel?.value || prev?.name || id, year: y || prev?.year || 0, won: w || prev?.won || false });
  }
  return [...byId.values()].sort((a, b) => b.year - a.year || (b.won - a.won));
}

const meta = (f, note) => ({ id: f.id, type: 'movie', name: f.name, poster: poster(f.id), posterShape: 'poster', releaseInfo: f.year ? String(f.year) : undefined, description: note });

const catalogs = [];   // manifest entries
const files = {};      // path -> metas

async function awardCatalog(id, name, q, nominees) {
  try {
    const all = await award(q, nominees);
    if (!all.length) return;
    if (nominees) {
      const years = [...new Set(all.map(f => f.year).filter(Boolean))].sort((a, b) => b - a).slice(0, 60).map(String);
      catalogs.push({ type: 'movie', id, name, extra: [{ name: 'genre', options: years, isRequired: false }], genres: years });
      for (const y of years) files[`catalog/movie/${id}/genre=${y}.json`] = all.filter(f => String(f.year) === y).map(f => meta(f, f.won ? `Winner, ${y}` : `Nominee, ${y}`));
      // Default view: the newest ceremony that Wikidata has fully filled in (the latest year can lag behind).
      const full = years.find(y => all.filter(f => String(f.year) === y).length >= 5) || years[0];
      files[`catalog/movie/${id}.json`] = all.filter(f => String(f.year) === full).map(f => meta(f, f.won ? `Winner, ${full}` : `Nominee, ${full}`));
    } else {
      catalogs.push({ type: 'movie', id, name });
      files[`catalog/movie/${id}.json`] = all.filter(f => f.won).slice(0, 100).map(f => meta(f, f.year ? `Winner, ${f.year}` : 'Winner'));
    }
    console.log('built', id, all.length);
  } catch (e) { console.warn('skipped', id, e.message); }
  await sleep(1500);
}

async function tmdbPages(p, n) {
  const out = [];
  for (let i = 1; i <= n; i++) { const r = await getJSON(`https://api.themoviedb.org/3/${p}${p.includes('?') ? '&' : '?'}page=${i}&api_key=${TMDB_KEY}`); out.push(...(r.results || [])); }
  return out;
}
async function toImdb(items, mt) {
  const out = [];
  for (const x of items) {
    try { const e = await getJSON(`https://api.themoviedb.org/3/${mt}/${x.id}/external_ids?api_key=${TMDB_KEY}`);
      if (e.imdb_id) out.push({ id: e.imdb_id, type: mt === 'tv' ? 'series' : 'movie', name: x.title || x.name, poster: x.poster_path ? `https://image.tmdb.org/t/p/w342${x.poster_path}` : poster(e.imdb_id), background: x.backdrop_path ? `https://image.tmdb.org/t/p/w1280${x.backdrop_path}` : undefined, releaseInfo: (x.release_date || x.first_air_date || '').slice(0, 4), description: x.overview }); } catch (e) {}
  }
  return out;
}
async function tmdbCatalog(id, name, type, p, pages, filter) {
  try {
    const mt = type === 'series' ? 'tv' : 'movie';
    let items = await tmdbPages(p, pages); if (filter) items = items.filter(filter);
    files[`catalog/${type}/${id}.json`] = await toImdb(items.slice(0, 60), mt);
    catalogs.push({ type, id, name });
    console.log('built', id, files[`catalog/${type}/${id}.json`].length);
  } catch (e) { console.warn('skipped', id, e.message); }
}

const today = new Date(); const ago = m => { const d = new Date(today); d.setMonth(d.getMonth() - m); return d.toISOString().slice(0, 10); };
const SERVICES = [[8, 'Netflix'], [337, 'Disney+'], [350, 'Apple TV+'], [119, 'Prime Video'], [531, 'Paramount+'], [230, 'Crave'], [1899, 'Max']];
const GENRES = [[28, 'Action'], [35, 'Comedy'], [18, 'Drama'], [80, 'Crime'], [53, 'Thriller'], [27, 'Horror'], [878, 'Sci-fi'], [10749, 'Romance'], [16, 'Animation'], [99, 'Documentary']];

if (TMDB_KEY) {
  await tmdbCatalog('trend-movies', 'Trending movies', 'movie', `discover/movie?watch_region=CA&with_watch_monetization_types=flatrate|rent|buy&sort_by=popularity.desc&vote_count.gte=50&primary_release_date.gte=${ago(18)}`, 3);
  await tmdbCatalog('trend-shows', 'Trending shows', 'series', 'trending/tv/week', 3);
  for (const [pid, n] of SERVICES) {
    await tmdbCatalog(`svc-${pid}-movies`, `Popular on ${n}`, 'movie', `discover/movie?with_watch_providers=${pid}&watch_region=CA&sort_by=popularity.desc`, 2);
    await tmdbCatalog(`svc-${pid}-shows`, `Popular on ${n}`, 'series', `discover/tv?with_watch_providers=${pid}&watch_region=CA&sort_by=popularity.desc`, 2);
  }
  for (const [gid, n] of GENRES) await tmdbCatalog(`genre-${gid}`, `${n}`, 'movie', `discover/movie?with_genres=${gid}&sort_by=popularity.desc&vote_count.gte=300`, 2);
  await tmdbCatalog('top-intl', 'Top rated international films', 'movie', 'discover/movie?sort_by=vote_average.desc&vote_count.gte=800', 6, x => x.original_language !== 'en');
  await tmdbCatalog('top-movies', 'Top rated movies', 'movie', 'movie/top_rated', 3);
  await tmdbCatalog('top-shows', 'Top rated shows', 'series', 'tv/top_rated', 3);
}
await awardCatalog('oscars-best-picture', 'Oscars: Best Picture', 'Q102427', true);
await awardCatalog('oscars-international', 'Oscars: International Feature', 'Q105304', true);
await awardCatalog('oscars-documentary', 'Oscars: Documentary', 'Q111332', true);
await awardCatalog('cannes-palme', "Cannes: Palme d'Or", 'Q179808', false);
await awardCatalog('venice-lion', 'Venice: Golden Lion', 'Q209459', false);
await awardCatalog('berlin-bear', 'Berlin: Golden Bear', 'Q154590', false);
await awardCatalog('bafta-film', 'BAFTA: Best Film', 'Q139184', false);

const manifest = {
  id: 'community.marquee.collections', version: '1.0.' + Math.floor(Date.now() / 86400000),
  name: 'Marquee Collections', description: 'Oscar, Cannes, Venice, Berlin and BAFTA winners and nominees, plus trending, streaming-service, genre and critics\' picks. Updated daily.',
  logo: 'https://jparma-ghub.github.io/marquee/app/images/icon_196x196.png',
  resources: ['catalog'], types: ['movie', 'series'], idPrefixes: ['tt'], catalogs,
  behaviorHints: { configurable: false }
};
await mkdir(OUT, { recursive: true });
await writeFile(path.join(OUT, 'manifest.json'), JSON.stringify(manifest, null, 1));
for (const [p, metas] of Object.entries(files)) {
  await mkdir(path.dirname(path.join(OUT, p)), { recursive: true });
  await writeFile(path.join(OUT, p), JSON.stringify({ metas }));
}
console.log(`done: ${catalogs.length} catalogs, ${Object.keys(files).length} files`);
