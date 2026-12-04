// Builds the "Marquee Collections" Stremio add-on as static files in docs/addon/.
// Award lists come from Wikidata (no key needed). If a TMDB_KEY secret is set, it also builds
// streaming-service, genre and critics' rows. Runs daily on GitHub Actions.
import { mkdir, writeFile, readFile } from 'node:fs/promises';
import path from 'node:path';

const OUT = path.resolve('docs/addon');
const UA = 'MarqueeCollections/1.0 (https://github.com/jparma-ghub/marquee)';
const TMDB_KEY = process.env.TMDB_KEY || '';
const poster = id => `https://images.metahub.space/poster/medium/${id}/img`;
const sleep = ms => new Promise(r => setTimeout(r, ms));

async function getJSON(url, headers = {}) {
  for (let i = 0; i < 4; i++) {
    let r;
    try { r = await fetch(url, { headers: { 'User-Agent': UA, ...headers }, signal: AbortSignal.timeout(90000) }); }
    catch (e) { await sleep(3000 * (i + 1)); continue; }
    if (r.ok) return r.json();
    if (r.status === 429 || r.status >= 500) { await sleep(3000 * (i + 1)); continue; }
    throw new Error(`${r.status} ${url.slice(0, 120)}`);
  }
  throw new Error('gave up: ' + url.slice(0, 120));
}

// One award (wd:Q...) or every category of a ceremony (part of wd:Q...). Person nominations count
// for the film named in "for work". Year: statement date, else the ceremony's date, else release year + 1.
// Two light queries instead of one heavy one: (1) the award statements, (2) IMDb ids and titles in batches.
const WD = 'https://query.wikidata.org/sparql?format=json&query=';
const wdq = q => getJSON(WD + encodeURIComponent(q), { Accept: 'application/sparql-results+json' });
const qid = uri => uri.replace('http://www.wikidata.org/entity/', '');
// Wikidata "instance of" values, used to tell films from TV shows in mixed lists like the Emmys.
const FILM_TYPES = new Set(['Q11424', 'Q506240', 'Q24862', 'Q93204', 'Q202866', 'Q226730', 'Q17517379']);
const SHOW_TYPES = new Set(['Q5398426', 'Q1259759', 'Q526877', 'Q7725310', 'Q21191270', 'Q15416', 'Q1366112', 'Q117467246', 'Q63952888']);
async function award(q, nominees, allCategories = false) {
  // q can be a Q-id, "P31:Q.." (every award that is an instance of Q..), a list of English labels
  // (["Primetime Emmy Award for Outstanding Drama Series", ...]) or {parent: "label"} for every category under it.
  const lit = x => `"${x.replace(/"/g, '\\"')}"@en`;
  let target = allCategories ? '?award' : `wd:${q}`;
  let cats = allCategories && typeof q === 'string' ? `?award wdt:${q.startsWith('P31:') ? 'P31' : 'P361'} wd:${q.replace(/^P31:/, '')}.` : '';
  if (Array.isArray(q)) { target = '?award'; cats = `VALUES ?lbl { ${q.map(lit).join(' ')} } ?award rdfs:label ?lbl.`; }
  else if (q && typeof q === 'object') { target = '?award'; cats = `?parent rdfs:label ${lit(q.parent)}. ?award wdt:P31|wdt:P279|wdt:P361 ?parent.`; }
  const rows = [];
  for (const [prop, won] of nominees ? [['P166', true], ['P1411', false]] : [['P166', true]]) {
    const r = await wdq(`SELECT ?x ?work ?d ?cd WHERE { ${cats} ?x p:${prop} ?st. ?st ps:${prop} ${target}.
      OPTIONAL { ?st pq:P1686 ?work } OPTIONAL { ?st pq:P585 ?d } OPTIONAL { ?st pq:P805 ?cer. ?cer wdt:P585 ?cd } }`);
    for (const b of r.results.bindings) {
      rows.push({ film: qid((b.work || b.x).value), won, year: b.d ? +b.d.value.slice(0, 4) : b.cd ? +b.cd.value.slice(0, 4) : 0 });
    }
    await sleep(1000);
  }
  const ids = [...new Set(rows.map(r => r.film))];
  const info = new Map();
  for (let i = 0; i < ids.length; i += 300) {
    const r = await wdq(`SELECT ?film ?imdb ?label ?pub ?inst WHERE { VALUES ?film { ${ids.slice(i, i + 300).map(x => 'wd:' + x).join(' ')} }
      ?film wdt:P345 ?imdb. FILTER(STRSTARTS(?imdb, "tt"))
      OPTIONAL { ?film rdfs:label ?label FILTER(LANG(?label) = "en") } OPTIONAL { ?film wdt:P577 ?pub } OPTIONAL { ?film wdt:P31 ?inst } }`);
    for (const b of r.results.bindings) {
      const k = qid(b.film.value); const prev = info.get(k); const pub = b.pub ? +b.pub.value.slice(0, 4) : 0;
      const inst = b.inst ? qid(b.inst.value) : null;
      info.set(k, { imdb: b.imdb.value, name: b.label?.value || prev?.name, pub: prev?.pub && pub ? Math.min(prev.pub, pub) : (pub || prev?.pub || 0),
        film: prev?.film || FILM_TYPES.has(inst), show: prev?.show || SHOW_TYPES.has(inst) });
    }
    await sleep(1000);
  }
  const byId = new Map();
  for (const row of rows) {
    const f = info.get(row.film); if (!f || !/^tt\d+$/.test(f.imdb)) continue;
    const y = row.year || (f.pub ? f.pub + 1 : 0); const prev = byId.get(f.imdb);
    // A film keeps its earliest ceremony year (release year + 1 guesses can run late).
    const year = prev?.year && y ? Math.min(prev.year, y) : (y || prev?.year || 0);
    byId.set(f.imdb, { id: f.imdb, name: f.name || prev?.name || f.imdb, year, won: row.won || prev?.won || false, kind: f.show ? 'series' : f.film ? 'movie' : null });
  }
  return [...byId.values()].sort((a, b) => b.year - a.year || (b.won - a.won));
}

// Wikidata is slow to fill in new films: some have no English title yet, and a few point at an older film
// with the same name. For recent ceremonies (and any untitled film) check the IMDb id against TMDB.
async function fixRecent(all) {
  if (!TMDB_KEY) return;
  const cutoff = new Date().getFullYear() - 3;
  const bad = new Set();
  for (const f of all) {
    if (!(f.year >= cutoff || /^tt\d+$/.test(f.name))) continue;
    try {
      const r = await getJSON(`https://api.themoviedb.org/3/find/${f.id}?external_source=imdb_id&api_key=${TMDB_KEY}`);
      const m = r.movie_results?.[0] || r.tv_results?.[0];
      if (!m) continue;
      const rel = +(m.release_date || m.first_air_date || '').slice(0, 4);
      // Only films: a TV show can be nominated many years after it started.
      if (r.movie_results?.[0] && !r.tv_results?.[0] && f.kind !== 'series' && f.year && rel && f.year - rel > 3) { bad.add(f.id); continue; }
      if (/^tt\d+$/.test(f.name) || !f.name) f.name = m.title || m.name || f.name;
      if (m.poster_path) f.poster = `https://image.tmdb.org/t/p/w342${m.poster_path}`;
    } catch (e) {}
  }
  for (let i = all.length - 1; i >= 0; i--) if (bad.has(all[i].id)) all.splice(i, 1);
}

// Every title says whether it won or was nominated.
// Plain title; the award status goes at the top of the description (the synopsis and IMDb rating are added at the end).
const meta = (f, note, type = 'movie') => ({ id: f.id, type: f.kind || type, name: f.name, poster: f.poster || poster(f.id), posterShape: 'poster', releaseInfo: f.year ? String(f.year) : undefined, description: note, _award: true });


// ---------- Emmys: Wikipedia's category pages have every winner and nominee by year ----------
const emmyCache = new Map(); // "type:title" -> {id, name, poster} | null
async function tmdbMatch(title, year, type) {
  const key = `${type}:${title}`;
  if (emmyCache.has(key)) return emmyCache.get(key);
  let hit = null;
  try {
    const mt = type === 'movie' ? 'movie' : 'tv';
    const r = await getJSON(`https://api.themoviedb.org/3/search/${mt}?query=${encodeURIComponent(title)}&api_key=${TMDB_KEY}`);
    const yr = x => +((x.first_air_date || x.release_date || '').slice(0, 4)) || 0;
    const norm = t => (t || '').toLowerCase().replace(/[^a-z0-9]/g, '');
    const list = (r.results || []).filter(x => (!year || !yr(x) || yr(x) <= year + 1) && !/podcast/i.test(x.name || x.title || ''));
    const exact = list.filter(x => norm(x.name || x.title) === norm(title) || norm(x.original_name || x.original_title) === norm(title));
    // Several shows can share a title: take the one that started closest before the ceremony.
    const close = x => year && yr(x) ? year - yr(x) : 99;
    const m = exact.sort((a, b) => close(a) - close(b))[0] || list.find(x => close(x) >= -1 && close(x) <= 4);
    if (m) {
      const e = await getJSON(`https://api.themoviedb.org/3/${mt}/${m.id}/external_ids?api_key=${TMDB_KEY}`);
      if (e.imdb_id) hit = { id: e.imdb_id, name: m.name || m.title, poster: m.poster_path ? `https://image.tmdb.org/t/p/w342${m.poster_path}` : null, kind: type === 'movie' ? 'movie' : 'series' };
    }
  } catch (e) {}
  emmyCache.set(key, hit);
  return hit;
}
async function wikiAward(pages, type = 'series') {
  if (!TMDB_KEY) return [];
  const { load } = await import('cheerio');
  const rows = [];
  for (const page of pages) {
    let html = '';
    try {
      const r = await getJSON(`https://en.wikipedia.org/w/api.php?action=parse&page=${encodeURIComponent(page)}&prop=text&redirects=1&format=json&formatversion=2`);
      html = r.parse?.text || '';
    } catch (e) { console.warn('wiki page failed', page, e.message); continue; }
    const $ = load(html);
    let found = 0;
    $('table.wikitable').each((_, table) => {
      const head = $(table).find('tr').first().text();
      if (!/year/i.test(head)) return;
      let year = 0;
      $(table).find('tr').slice(1).each((__, tr) => {
        const cells = $(tr).children('th,td');
        const first = cells.first().text().trim();
        const m = /^((?:19|20)\d{2})/.exec(first);
        if (m) year = +m[1];
        if (!year) return;
        const it = $(tr).find('i').filter((___, el) => $(el).text().trim().length > 1).first();
        const title = it.text().trim().replace(/\s*\[.*?\]\s*/g, '');
        if (!title) return;
        const style = ($(tr).attr('style') || '') + cells.map((___, c) => $(c).attr('style') || '').get().join(' ');
        const won = /faeb86|gold|#fe9|#ff9/i.test(style) || it.closest('b').length > 0 || it.find('b').length > 0;
        rows.push({ title, year, won }); found++;
      });
    });
    console.log('wiki', page, found, 'rows');
    await sleep(500);
  }
  const byId = new Map();
  for (const r of rows) {
    const hit = await tmdbMatch(r.title, r.year, type);
    if (!hit) continue;
    const prev = byId.get(hit.id);
    const years = new Map(prev?.years || []);
    years.set(r.year, (years.get(r.year) || false) || r.won);
    byId.set(hit.id, { ...hit, year: prev ? Math.max(prev.year, r.year) : r.year, won: r.won || prev?.won || false, years });
  }
  return [...byId.values()].sort((a, b) => b.year - a.year || (b.won - a.won));
}

const catalogs = [];   // manifest entries
// If a source fails today, keep yesterday's list instead of dropping it.
let previous = [];
try { previous = JSON.parse(await readFile(path.join(OUT, 'manifest.json'), 'utf8')).catalogs || []; } catch (e) {}
const keepOld = (type, id) => { const old = previous.find(c => c.id === id && c.type === type); if (old) { catalogs.push(old); console.warn('kept previous', id); } };
const files = {};      // path -> metas

async function awardCatalog(id, name, q, nominees, allCategories = false, type = 'movie') {
  try {
    const all = typeof q === 'function' ? await q() : await award(q, nominees, allCategories);
    if (!all.length) { keepOld(type, id); return; }
    await fixRecent(all);
    const PAGE = 100;
    const span = ys => { const a = [...ys].sort((x, y) => x - y); return a.length > 2 ? `${a[0]} to ${a[a.length - 1]}` : a.join(' and '); };
    const label = name.replace(/ nominated$/, '');
    const one = (won, y) => `${won ? '🏆 Winner' : 'Nominee'} · ${label}${y ? ` (${y})` : ''}`;
    const tag = f => {
      if (f.years && f.years.size > 1) {
        const wins = [...f.years].filter(([, w]) => w).map(([y]) => y);
        return `${wins.length ? '🏆 ' : ''}${label}: ` + (wins.length ? `won ${span(wins)}, ` : '') + `nominated ${span(f.years.keys())}`;
      }
      return one(f.won, f.year);
    };
    // Default view: the whole history, newest ceremony first, 100 per page (Stremio asks for skip=100, 200...).
    for (let i = 0; i < all.length; i += PAGE) {
      files[i === 0 ? `catalog/${type}/${id}.json` : `catalog/${type}/${id}/skip=${i}.json`] = all.slice(i, i + PAGE).map(f => meta(f, tag(f), type));
    }
    const yearsOf = f => f.years ? [...f.years.keys()] : [f.year];
    const years = [...new Set(all.flatMap(yearsOf).filter(Boolean))].sort((a, b) => b - a).map(String);
    catalogs.push({ type, id, name, extra: [{ name: 'genre', options: years, isRequired: false }, { name: 'skip', isRequired: false }], genres: years });
    // Picking a year shows that ceremony only, with that year's Winner or Nominee status.
    for (const y of years) files[`catalog/${type}/${id}/genre=${y}.json`] = all.filter(f => yearsOf(f).map(String).includes(y))
      .map(f => f.years ? { ...f, won: !!f.years.get(+y), year: +y, years: null } : f)
      .sort((a, b) => b.won - a.won)
      .map(f => meta(f, f.years === null ? one(f.won, y) : tag(f), type));
    console.log('built', id, all.length);
  } catch (e) { console.warn('skipped', id, e.message); keepOld(type, id); }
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
async function tmdbCatalog(id, name, type, p, pages, filter, max = 60) {
  try {
    const mt = type === 'series' ? 'tv' : 'movie';
    let items = await tmdbPages(p, pages); if (filter) items = items.filter(filter);
    const seen = new Set(); items = items.filter(x => !seen.has(x.id) && seen.add(x.id));
    const metas = await toImdb(items.slice(0, max), mt);
    // Long lists come in pages of 100 (Stremio loads the next page as you scroll).
    for (let i = 0; i < metas.length; i += 100) files[i === 0 ? `catalog/${type}/${id}.json` : `catalog/${type}/${id}/skip=${i}.json`] = metas.slice(i, i + 100);
    catalogs.push(metas.length > 100 ? { type, id, name, extra: [{ name: 'skip', isRequired: false }] } : { type, id, name });
    console.log('built', id, metas.length);
  } catch (e) { console.warn('skipped', id, e.message); keepOld(type, id); }
}

const today = new Date(); const ago = m => { const d = new Date(today); d.setMonth(d.getMonth() - m); return d.toISOString().slice(0, 10); };
// Streaming services (Canada). Names avoid '+' so they work as Stremio filter values. Max isn't sold in Canada (HBO is on Crave).
const SERVICES = [[8, 'Netflix'], [119, 'Prime Video'], [337, 'Disney Plus'], [350, 'Apple TV Plus'], [230, 'Crave'], [531, 'Paramount Plus']];
const GENRES = [[28, 'Action'], [35, 'Comedy'], [18, 'Drama'], [80, 'Crime'], [53, 'Thriller'], [27, 'Horror'], [878, 'Sci-fi'], [10749, 'Romance'], [16, 'Animation'], [99, 'Documentary']];

if (TMDB_KEY) {
  await tmdbCatalog('trend-movies', 'Trending movies', 'movie', `discover/movie?watch_region=CA&with_watch_monetization_types=flatrate|rent|buy&sort_by=popularity.desc&vote_count.gte=50&primary_release_date.gte=${ago(18)}`, 3);
  await tmdbCatalog('trend-shows', 'Trending shows', 'series', 'trending/tv/week', 3);
  // Home page "New movies" / "New series": recent releases people are watching, newest popular first.
  await tmdbCatalog('new-movies', 'New movies', 'movie', `discover/movie?watch_region=CA&with_watch_monetization_types=flatrate|rent|buy&with_release_type=4|5&release_date.gte=${ago(6)}&release_date.lte=${new Date().toISOString().slice(0, 10)}&sort_by=popularity.desc&vote_count.gte=15`, 3);
  await tmdbCatalog('new-shows', 'New series', 'series', `discover/tv?watch_region=CA&with_watch_monetization_types=flatrate&first_air_date.gte=${ago(12)}&sort_by=popularity.desc&vote_count.gte=10`, 3);
  // British TV: the well-rated ones (7+ on TMDB with enough votes), most popular first, up to 250 each.
  const ukGood = 'with_origin_country=GB&vote_average.gte=7&vote_count.gte=40&sort_by=popularity.desc';
  await tmdbCatalog('uk-comedy', 'British comedy', 'series', `discover/tv?${ukGood}&with_genres=35&without_genres=10762,10764,16`, 13, null, 250);
  await tmdbCatalog('uk-drama', 'British drama', 'series', `discover/tv?${ukGood}&with_genres=18&without_genres=10766,10764,10762`, 13, null, 250);
  await tmdbCatalog('uk-miniseries', 'British miniseries', 'series', `discover/tv?${ukGood.replace('vote_count.gte=40', 'vote_count.gte=20')}&with_type=2`, 13, null, 250);
  await tmdbCatalog('uk-talk', 'British talk shows', 'series', 'discover/tv?with_origin_country=GB&with_genres=10767&vote_count.gte=5&sort_by=popularity.desc', 8, null, 150);

  // One "On streaming" list per type, with the service as a filter (instead of 12 separate lists).
  // The filter is required, so these stay off the Home page and live in Discover.
  for (const [type, mt, id] of [['movie', 'movie', 'streaming-movies'], ['series', 'tv', 'streaming-shows']]) {
    try {
      const names = [];
      for (const [pid, n] of SERVICES) {
        const items = await tmdbPages(`discover/${mt}?with_watch_providers=${pid}&watch_region=CA&sort_by=popularity.desc`, 2);
        const metas = await toImdb(items.slice(0, 40), mt);
        if (!metas.length) continue;
        names.push(n);
        files[`catalog/${type}/${id}/genre=${n}.json`] = metas;
        if (names.length === 1) files[`catalog/${type}/${id}.json`] = metas;
      }
      if (names.length) {
        catalogs.push({ type, id, name: 'On streaming', extra: [{ name: 'genre', options: names, isRequired: true }], genres: names });
        console.log('built', id, names.join(', '));
      } else keepOld(type, id);
    } catch (e) { console.warn('skipped', id, e.message); keepOld(type, id); }
  }
  for (const [gid, n] of GENRES) await tmdbCatalog(`genre-${gid}`, `${n}`, 'movie', `discover/movie?with_genres=${gid}&sort_by=popularity.desc&vote_count.gte=300`, 2);
  await tmdbCatalog('top-intl', 'Top rated international films', 'movie', 'discover/movie?sort_by=vote_average.desc&vote_count.gte=800', 6, x => x.original_language !== 'en');
  await tmdbCatalog('top-movies', 'Top rated movies', 'movie', 'movie/top_rated', 3);
  await tmdbCatalog('top-shows', 'Top rated shows', 'series', 'tv/top_rated', 3);
}
await awardCatalog('oscars-all', 'Oscars nominated', 'Q19020', true, true);
await awardCatalog('oscars-best-picture', 'Oscars: Best Picture', 'Q102427', true);
await awardCatalog('oscars-international', 'Oscars: International Feature', 'Q105304', true);
await awardCatalog('oscars-documentary', 'Oscars: Documentary', 'Q111332', true);
await awardCatalog('bafta-all', 'BAFTA nominated', 'P31:Q732997', true, true);
await awardCatalog('bafta-film', 'BAFTA: Best Film', 'Q139184', true);
await awardCatalog('cannes-palme', "Cannes: Palme d'Or", 'Q179808', true);
await awardCatalog('venice-lion', 'Venice: Golden Lion', 'Q209459', true);
await awardCatalog('berlin-bear', 'Berlin: Golden Bear', 'Q154590', true);
const EMMY = x => `Primetime Emmy Award for Outstanding ${x}`;
const EMMY_LISTS = [
  ['emmys-drama', 'Emmys: Drama Series', [EMMY('Drama Series')], 'series'],
  ['emmys-comedy', 'Emmys: Comedy Series', [EMMY('Comedy Series')], 'series'],
  ['emmys-limited', 'Emmys: Limited Series', [EMMY('Limited or Anthology Series')], 'series'],
  ['emmys-acting', 'Emmys: Acting nominees', ['Lead Actor in a Drama Series', 'Lead Actress in a Drama Series', 'Lead Actor in a Comedy Series', 'Lead Actress in a Comedy Series', 'Supporting Actor in a Drama Series', 'Supporting Actress in a Drama Series', 'Supporting Actor in a Comedy Series', 'Supporting Actress in a Comedy Series', 'Lead Actor in a Limited or Anthology Series or Movie', 'Lead Actress in a Limited or Anthology Series or Movie'].map(EMMY), 'series'],
  ['emmys-docs', 'Emmys: Documentary and Nonfiction', [EMMY('Documentary or Nonfiction Series'), EMMY('Documentary or Nonfiction Special')], 'series'],
  ['emmys-reality', 'Emmys: Reality Competition', [EMMY('Reality Competition Program')], 'series'],
  ['emmys-variety', 'Emmys: Talk and Variety', [EMMY('Talk Series'), EMMY('Variety Talk Series'), EMMY('Variety Sketch Series')], 'series'],
  ['emmys-tv-movie', 'Emmys: Television Movie', [EMMY('Television Movie')], 'movie'],
];
const emmyAll = new Map();
for (const [id, name, pages, type] of EMMY_LISTS) {
  await awardCatalog(id, name, async () => {
    const list = await wikiAward(pages, type);
    if (type === 'series') for (const f of list) { const p = emmyAll.get(f.id); const years = new Map(p?.years || []); for (const [y, w] of f.years || []) years.set(y, (years.get(y) || false) || w); emmyAll.set(f.id, p ? { ...p, won: p.won || f.won, year: Math.max(p.year, f.year), years } : { ...f, years }); }
    return list;
  }, true, false, type);
}
await awardCatalog('emmys-all', 'Emmys nominated', async () => [...emmyAll.values()].sort((a, b) => b.year - a.year || (b.won - a.won)), true, false, 'series');

// ---------- release calendar: popular titles arriving on streaming, rent or buy, and new episodes ----------
if (TMDB_KEY) {
  try {
    const day = d => d.toISOString().slice(0, 10);
    const from = new Date(today); from.setDate(from.getDate() - 35);
    const to = new Date(today); to.setDate(to.getDate() + 70);
    const out = [];
    const movies = await tmdbPages(`discover/movie?region=US&with_release_type=4|5&release_date.gte=${day(from)}&release_date.lte=${day(to)}&sort_by=popularity.desc&with_original_language=en`, 3);
    for (const m of movies.slice(0, 60)) {
      try {
        const [rd, ext] = await Promise.all([getJSON(`https://api.themoviedb.org/3/movie/${m.id}/release_dates?api_key=${TMDB_KEY}`), getJSON(`https://api.themoviedb.org/3/movie/${m.id}/external_ids?api_key=${TMDB_KEY}`)]);
        if (!ext.imdb_id) continue;
        const regions = (rd.results || []).filter(r => r.iso_3166_1 === 'CA' || r.iso_3166_1 === 'US');
        const digital = regions.flatMap(r => r.release_dates).filter(x => x.type === 4).map(x => x.release_date.slice(0, 10)).sort()[0];
        if (!digital) continue;
        out.push({ date: digital, type: 'movie', id: ext.imdb_id, name: m.title, poster: m.poster_path ? `https://image.tmdb.org/t/p/w342${m.poster_path}` : poster(ext.imdb_id), label: 'On streaming, rent or buy' });
      } catch (e) {}
    }
    const shows = await tmdbPages(`discover/tv?air_date.gte=${day(from)}&air_date.lte=${day(to)}&sort_by=popularity.desc&watch_region=CA&with_watch_monetization_types=flatrate`, 3);
    for (const sh of shows.slice(0, 50)) {
      try {
        const info = await getJSON(`https://api.themoviedb.org/3/tv/${sh.id}?api_key=${TMDB_KEY}&append_to_response=external_ids`);
        const imdb = info.external_ids?.imdb_id; if (!imdb) continue;
        const seasons = [...new Set([info.last_episode_to_air?.season_number, info.next_episode_to_air?.season_number].filter(n => n > 0))];
        for (const sn of seasons) {
          const s = await getJSON(`https://api.themoviedb.org/3/tv/${sh.id}/season/${sn}?api_key=${TMDB_KEY}`);
          for (const ep of s.episodes || []) {
            if (!ep.air_date || ep.air_date < day(from) || ep.air_date > day(to)) continue;
            out.push({ date: ep.air_date, type: 'series', id: imdb, name: info.name, poster: info.poster_path ? `https://image.tmdb.org/t/p/w342${info.poster_path}` : poster(imdb), season: sn, episode: ep.episode_number, label: `S${sn} E${ep.episode_number}${ep.name ? ' · ' + ep.name : ''}` });
          }
        }
      } catch (e) {}
    }
    files['calendar.json'] = out.sort((a, b) => a.date.localeCompare(b.date));
    console.log('built calendar', out.length);
  } catch (e) { console.warn('skipped calendar', e.message); }
}

const ORDER = [/^(new|trend)-/, /^oscars-all$/, /^oscars-/, /^bafta-all$/, /^bafta-/, /^(cannes|venice|berlin)-/, /^emmys-all$/, /^emmys-/, /^uk-/, /^streaming-/, /^genre-/, /^top-/];
const rank = c => { const i = ORDER.findIndex(r => r.test(c.id)); return i < 0 ? ORDER.length : i; };
catalogs.sort((a, b) => rank(a) - rank(b));
const manifest = {
  id: 'community.marquee.collections', version: '1.0.' + Math.floor(Date.now() / 86400000),
  name: 'Marquee Collections', description: 'Oscar, Emmy, Cannes, Venice, Berlin and BAFTA winners and nominees, plus trending, streaming-service, genre and critics\' picks. Updated daily.',
  logo: 'https://jparma-ghub.github.io/marquee/app/images/icon_196x196.png',
  resources: ['catalog'], types: ['movie', 'series'], idPrefixes: ['tt'], catalogs,
  behaviorHints: { configurable: false }
};
if (!catalogs.length) { console.error('nothing built, leaving the add-on as it was'); process.exit(1); }
// ---------- Synopsis, IMDb rating, genres and backdrop for every title (from Cinemeta, cached between runs) ----------
{
  const cachePath = path.join(OUT, 'meta-cache.json');
  let cache = {};
  try { cache = JSON.parse(await readFile(cachePath, 'utf8')); } catch (e) {}
  const wanted = new Map();
  for (const [p, metas] of Object.entries(files)) {
    if (p === 'calendar.json') continue;
    for (const m of metas) if (/^tt\d+$/.test(m.id) && !cache[m.id]) wanted.set(m.id, m.type);
  }
  const ids = [...wanted.entries()];
  let next = 0, got = 0;
  const worker = async () => {
    while (next < ids.length) {
      const [id, type] = ids[next++];
      for (const t of [type, type === 'movie' ? 'series' : 'movie']) {
        try {
          const r = await getJSON(`https://v3-cinemeta.strem.io/meta/${t}/${id}.json`);
          const m = r?.meta;
          if (m && (m.description || m.imdbRating)) {
            cache[id] = { d: (m.description || '').slice(0, 600), r: m.imdbRating || '', b: m.background || '', g: (m.genres || m.genre || []).slice(0, 4), rt: m.runtime || '' };
            got++; break;
          }
        } catch (e) {}
      }
      if (!cache[id]) cache[id] = { d: '', r: '', b: '', g: [], rt: '', miss: Date.now() };
    }
  };
  await Promise.all(Array.from({ length: 12 }, worker));
  console.log('details', ids.length, 'looked up,', got, 'found');
  for (const [p, metas] of Object.entries(files)) {
    if (p === 'calendar.json') continue;
    for (const m of metas) {
      const c = cache[m.id];
      if (c) {
        if (m._award) m.description = [m.description, c.d].filter(Boolean).join('\n\n');
        else if (!m.description && c.d) m.description = c.d;
        if (c.r) m.imdbRating = c.r;
        if (c.g?.length && !m.genres) m.genres = c.g;
        if (c.rt && !m.runtime) m.runtime = c.rt;
        if (c.b && !m.background) m.background = c.b;
      }
      delete m._award;
    }
  }
  // Titles Cinemeta didn't know are retried after a week.
  for (const [k, v] of Object.entries(cache)) if (v.miss && Date.now() - v.miss > 7 * 86400000) delete cache[k];
  await mkdir(OUT, { recursive: true });
  await writeFile(cachePath, JSON.stringify(cache));
}

await mkdir(OUT, { recursive: true });
await writeFile(path.join(OUT, 'manifest.json'), JSON.stringify(manifest, null, 1));
for (const [p, metas] of Object.entries(files)) {
  await mkdir(path.dirname(path.join(OUT, p)), { recursive: true });
  await writeFile(path.join(OUT, p), JSON.stringify(p === 'calendar.json' ? metas : { metas }));
}
console.log(`done: ${catalogs.length} catalogs, ${Object.keys(files).length} files`);
