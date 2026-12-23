// What's On - local server. Serves the TV page and builds /api/home from TMDB.
// The TMDB token stays here (read from config.json); it is never sent to the browser.
const http = require('http');
const fs = require('fs');
const path = require('path');

const DIR = __dirname;
const PORT = Number(process.env.PORT || 8787);
// Settings come from config.json if present, and environment variables override it (used in the container).
let config = {};
try { config = JSON.parse(fs.readFileSync(path.join(DIR, 'config.json'), 'utf8')); } catch { /* optional */ }
if (process.env.TMDB_TOKEN) config.tmdb_read_access_token = process.env.TMDB_TOKEN;
if (process.env.SERVICES) config.services = process.env.SERVICES.split(',').map(s => s.trim());
if (!config.services) config.services = ['Netflix', 'Amazon Prime Video', 'Stan', 'Binge', 'Disney Plus', 'Paramount+', 'HBO Max', 'AMC+', 'BritBox'];
const TOKEN = config.tmdb_read_access_token;
if (!TOKEN || /PASTE_YOUR/.test(TOKEN)) { console.error('No TMDB token: set TMDB_TOKEN or config.json'); process.exit(1); }
const REGION = config.region || 'AU';
const LANG = config.language || 'en-AU';

const PROVIDERS = { 'Netflix': 8, 'Amazon Prime Video': 119, 'Stan': 21, 'Binge': 2804, 'Disney Plus': 337,
  // subscribed through Prime Video as channels (TMDB's "Amazon Channel" providers)
  'Paramount+': 582, 'HBO Max': 1825, 'AMC+': 528, 'BritBox': 197 };
const PRIME_CHANNELS = ['Binge', 'Paramount+', 'HBO Max', 'AMC+', 'BritBox'];
const MY = (config.services || []).filter(s => PROVIDERS[s]).map(s => ({ name: s, id: PROVIDERS[s] }));
const MY_NAME_BY_ID = Object.fromEntries(MY.map(s => [s.id, s.name]));
const SHORT = { 'Amazon Prime Video': 'Prime Video', 'Disney Plus': 'Disney+' };

// ---- TMDB with a small cache ----
const cache = new Map();
const TTL = 60 * 60 * 1000;
async function tmdb(p, params = {}) {
  const url = new URL('https://api.themoviedb.org/3' + p);
  for (const [k, v] of Object.entries(params)) url.searchParams.set(k, v);
  const key = url.toString();
  const hit = cache.get(key);
  if (hit && Date.now() - hit.t < TTL) return hit.v;
  const r = await fetch(key, { headers: { Authorization: 'Bearer ' + TOKEN, accept: 'application/json' } });
  if (!r.ok) throw new Error('TMDB ' + r.status + ' ' + p);
  const v = await r.json();
  cache.set(key, { t: Date.now(), v });
  return v;
}

const day = (offset) => new Date(Date.now() + offset * 86400000).toISOString().slice(0, 10);
const img = (p, size) => (p ? 'https://image.tmdb.org/t/p/' + size + p : null);

function shape(x, type, services) {
  const date = x.release_date || x.first_air_date || '';
  return {
    id: x.id, type,
    title: x.title || x.name,
    year: date.slice(0, 4),
    date,
    overview: x.overview || '',
    poster: img(x.poster_path, 'w342'),
    backdrop: img(x.backdrop_path, 'w780'),
    rating: x.vote_average ? Math.round(x.vote_average * 10) / 10 : null,
    services: services || [],
  };
}

// Which of MY services carry this title in the region (subscription only)?
async function servicesFor(type, id) {
  const list = await servicesForTmdb(type, id);
  if (plexHas(type, id)) list.push('Plex');   // titles in your own Plex library carry a Plex badge too
  return list;
}
async function servicesForTmdb(type, id) {
  try {
    const d = await tmdb(`/${type}/${id}/watch/providers`);
    const r = d.results && d.results[REGION];
    if (!r || !r.flatrate) return [];
    return r.flatrate.filter(p => MY_NAME_BY_ID[p.provider_id]).map(p => MY_NAME_BY_ID[p.provider_id]);
  } catch { return []; }
}

// Discover per service so every result is tagged with the service that returned it.
async function discoverByService(type, extra) {
  const merged = new Map();
  await Promise.all(MY.map(async s => {
    try {
      const d = await tmdb('/discover/' + type, {
        watch_region: REGION, with_watch_providers: s.id, with_watch_monetization_types: 'flatrate',
        language: LANG, sort_by: 'popularity.desc', ...extra,
      });
      for (const x of d.results || []) {
        const m = merged.get(x.id) || { x, services: [] };
        m.services.push(s.name);
        merged.set(x.id, m);
      }
    } catch (e) { console.error(e.message); }
  }));
  return [...merged.values()].sort((a, b) => b.x.popularity - a.x.popularity)
    .map(m => shape(m.x, type, m.services));
}

// ---- Australian classification (TMDB) and combined scores (MDBList, optional) ----
// cert: AU classification such as G, PG, M, MA15+, R18+. scores: { imdb, rt, mc } when an MDBList key is available.
// MDBList supplies IMDb / Rotten Tomatoes / Metacritic by TMDB id. The key comes from, in order:
// MDBLIST_KEY, config.json (mdblistKey), or Kometa's own config.yml (mounted read-only at /kometa/config.yml).
// The key is never logged or sent anywhere except api.mdblist.com.
function findMdblistKey() {
  if (process.env.MDBLIST_KEY) return process.env.MDBLIST_KEY;
  if (config.mdblistKey) return config.mdblistKey;
  try {
    const lines = fs.readFileSync(process.env.KOMETA_CONFIG || '/kometa/config.yml', 'utf8').split(/\r?\n/);
    let inSection = false;
    for (const l of lines) {
      if (/^mdblist:\s*(#.*)?$/.test(l)) { inSection = true; continue; }
      if (inSection && /^\S/.test(l) && !/^\s*#/.test(l)) break;   // next top-level section
      const m = inSection && /^\s+apikey:\s*["']?([^"'\s#]+)/.exec(l);
      if (m) return m[1];
    }
  } catch { /* no Kometa config mounted */ }
  return '';
}
const MDBLIST_KEY = findMdblistKey();
console.log('Scores via MDBList: ' + (MDBLIST_KEY ? 'enabled' : 'disabled (no key found)'));
let mdbOffUntil = 0;
const scoreCache = new Map();
let loggedShape = false;

// Look up scores for many titles at once (batches of up to 200 per media type). items: [{ type, id }]
async function mdblistScores(items) {
  if (!MDBLIST_KEY || Date.now() < mdbOffUntil) return;
  const todo = items.filter(it => { const h = scoreCache.get(it.type + it.id); return !(h && Date.now() - h.t < DETAIL_TTL); });
  for (const type of ['movie', 'tv']) {
    const ids = [...new Set(todo.filter(it => it.type === type).map(it => it.id))];
    for (let i = 0; i < ids.length; i += 200) {
      const chunk = ids.slice(i, i + 200);
      try {
        const r = await fetch('https://api.mdblist.com/tmdb/' + (type === 'tv' ? 'show' : 'movie') + '?apikey=' + encodeURIComponent(MDBLIST_KEY), {
          method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ ids: chunk }),
        });
        if (r.status === 429 || r.status === 401 || r.status === 403) { mdbOffUntil = Date.now() + 3600000; console.error('MDBList ' + r.status + ' (paused for an hour)'); return; }
        if (!r.ok) { console.error('MDBList ' + r.status); continue; }
        const arr = await r.json();
        if (!loggedShape && Array.isArray(arr) && arr[0]) { loggedShape = true; console.log('MDBList item fields: ' + Object.keys(arr[0]).join(',')); }
        arr.forEach((m, idx) => {
          const tid = (m.ids && m.ids.tmdb) || m.tmdbid || m.tmdb_id || chunk[idx];
          const out = {};
          for (const x of m.ratings || []) {
            const v = x.value != null ? x.value : x.score;
            if (v == null || v === '') continue;
            if (x.source === 'imdb') out.imdb = String(v);
            else if (x.source === 'tomatoes') out.rt = Math.round(v) + '%';
            else if (x.source === 'metacritic') out.mc = String(Math.round(v));
          }
          scoreCache.set(type + tid, { t: Date.now(), v: Object.keys(out).length ? out : null });
        });
      } catch (e) { console.error('MDBList: ' + e.message); }
    }
  }
}

const detailCache = new Map();
const DETAIL_TTL = 24 * 60 * 60 * 1000;

async function detailsFor(type, id) {
  const key = type + id;
  const hit = detailCache.get(key);
  if (hit && Date.now() - hit.t < DETAIL_TTL) return hit.v;
  let v = { cert: '', scores: null };
  try {
    const d = await tmdb(`/${type}/${id}`, { append_to_response: type === 'movie' ? 'release_dates,external_ids' : 'content_ratings,external_ids', language: LANG });
    v.genres = (d.genres || []).map(g => g.name);
    v.runtime = type === 'movie' ? (d.runtime || 0) : ((d.episode_run_time || [])[0] || (d.last_episode_to_air || {}).runtime || 0);
    if (type === 'movie') {
      const au = ((d.release_dates && d.release_dates.results) || []).find(x => x.iso_3166_1 === REGION);
      const c = au && au.release_dates.map(x => x.certification).find(Boolean);
      v.cert = c || '';
    } else {
      const au = ((d.content_ratings && d.content_ratings.results) || []).find(x => x.iso_3166_1 === REGION);
      v.cert = (au && au.rating) || '';
    }
  } catch (e) { console.error('details ' + key + ': ' + e.message); }
  detailCache.set(key, { t: Date.now(), v });
  return v;
}

// Fill cert/scores on every item in the rows (12 lookups at a time; results are cached for a day).
async function decorateRows(rows) {
  const items = new Map();
  for (const r of rows) for (const it of r.items || []) if (it && it.id && (it.type === 'tv' || it.type === 'movie')) items.set(it.type + it.id, it);
  const list = [...items.values()];
  let i = 0;
  await Promise.all(Array.from({ length: 12 }, async () => {
    while (i < list.length) {
      const it = list[i++];
      const d = await detailsFor(it.type, it.id);
      if (d.cert) it.cert = d.cert;
      if (d.genres) { it.genres = d.genres; it.runtime = d.runtime; }
    }
  }));
  await mdblistScores(list);
  for (const it of list) { const s = scoreCache.get(it.type + it.id); if (s && s.v) it.scores = s.v; }
  // the same title can appear as separate objects in several rows
  for (const r of rows) for (const it of r.items || []) { const m = it && items.get(it.type + it.id); if (m) { if (m.genres) { it.genres = m.genres; it.runtime = m.runtime; } if (m.cert) it.cert = m.cert; if (m.scores) it.scores = m.scores; } }
  // a title in your own Plex library gets a Plex badge, whichever row it is in
  for (const r of rows) for (const it of r.items || []) if (it && plexHas(it.type, it.id)) { const sv = Array.isArray(it.services) ? it.services : []; if (!sv.includes('Plex')) it.services = [...sv, 'Plex']; const po = plexOpenFor(it.type, it.id); if (po) it.plex = po; }
  return rows;
}

// Popular right now on one service (movies and series together).
async function trendingFor(s) {
  const common = { watch_region: REGION, with_watch_providers: s.id, with_watch_monetization_types: 'flatrate', language: LANG, sort_by: 'popularity.desc', 'vote_count.gte': 50 };
  const [m, t] = await Promise.all([
    tmdb('/discover/movie', { ...common, 'primary_release_date.gte': day(-540) }).catch(() => ({ results: [] })),
    tmdb('/discover/tv', { ...common, 'first_air_date.gte': day(-1100), without_genres: '10767,10763,10762,10766' }).catch(() => ({ results: [] })),
  ]);
  return [...(m.results || []).map(x => ({ x, type: 'movie' })), ...(t.results || []).map(x => ({ x, type: 'tv' }))]
    .sort((a, b) => b.x.popularity - a.x.popularity).slice(0, 20).map(e => shape(e.x, e.type, [s.name]));
}

// Most anticipated: upcoming films and series over the next year, by popularity.
async function anticipated() {
  const [m, t] = await Promise.all([
    tmdb('/discover/movie', { language: LANG, region: REGION, sort_by: 'popularity.desc', 'primary_release_date.gte': day(1), 'primary_release_date.lte': day(365) }).catch(() => ({ results: [] })),
    tmdb('/discover/tv', { language: LANG, sort_by: 'popularity.desc', 'first_air_date.gte': day(1), 'first_air_date.lte': day(365), without_genres: '10767,10763,10762,10766' }).catch(() => ({ results: [] })),
  ]);
  const pool = [...(m.results || []).map(x => ({ x, type: 'movie' })), ...(t.results || []).map(x => ({ x, type: 'tv' }))]
    .sort((a, b) => b.x.popularity - a.x.popularity).slice(0, 20);
  return Promise.all(pool.map(async e => shape(e.x, e.type, await servicesFor(e.type, e.x.id))));
}

// ---- watch history: the TV app keeps it and sends it with each request (this server stores nothing) ----
// entry: { id, type: 'tv'|'movie', title, season, episode, ts }   (season/episode = last one watched)
const cleanHistory = (h) => (Array.isArray(h) ? h : [])
  .filter(e => e && Number.isInteger(e.id) && (e.type === 'tv' || e.type === 'movie'))
  .map(e => ({ id: e.id, type: e.type, season: Number(e.season) || 0, episode: Number(e.episode) || 0, ts: Number(e.ts) || 0 }))
  .sort((a, b) => b.ts - a.ts).slice(0, 60);

async function resolveHistory(history) {
  const out = await Promise.all(history.map(async h => {
    try {
      const x = await tmdb(`/${h.type}/${h.id}`, { language: LANG });
      const s = shape(x, h.type, await servicesFor(h.type, h.id));
      s.watched = h.ts ? new Date(h.ts).toISOString().slice(0, 10) : '';
      if (h.type === 'tv' && h.season && h.episode) s.progress = 'S' + h.season + ' E' + h.episode;
      s._h = h;
      return s;
    } catch (e) { console.error(e.message); return null; }
  }));
  return out.filter(Boolean);
}

// Next episode after the last one watched (rolls over to the next season; null if caught up).
async function nextEpisode(w) {
  const h = w._h;
  if (w.type !== 'tv' || !h.season) return null;
  const find = async (season, ep) => {
    try {
      const d = await tmdb(`/tv/${w.id}/season/${season}`, { language: LANG });
      return (d.episodes || []).find(e => e.episode_number === ep) || null;
    } catch { return null; }
  };
  let e = await find(h.season, h.episode + 1), season = h.season;
  if (!e) { e = await find(h.season + 1, 1); season = h.season + 1; }
  if (!e) return null;
  return { season, episode: e.episode_number, name: e.name || '', air_date: e.air_date || '' };
}

async function upNextRow(watched) {
  const items = [];
  for (const w of watched.filter(x => x.type === 'tv').slice(0, 12)) {
    const n = await nextEpisode(w);
    if (!n) continue;
    const { _h, ...rest } = w;
    items.push({ ...rest, next: n, progress: 'Up next: S' + n.season + ' E' + n.episode + (n.air_date && n.air_date > day(0) ? ' · airs ' + n.air_date : '') });
  }
  return items;
}

async function recommend(watched) {
  const seen = new Set(watched.map(w => w.type + w.id));
  const pool = new Map();
  const seeds = watched.slice(0, 6);
  await Promise.all(seeds.map(async w => {
    try {
      const d = await tmdb(`/${w.type}/${w.id}/recommendations`, { language: LANG });
      for (const x of (d.results || []).slice(0, 15)) {
        const k = w.type + x.id;
        if (seen.has(k)) continue;
        const e = pool.get(k) || { x, type: w.type, hits: 0 };
        e.hits++; pool.set(k, e);
      }
    } catch (e) { console.error(e.message); }
  }));
  const cands = [...pool.values()].sort((a, b) => b.hits - a.hits || b.x.popularity - a.x.popularity).slice(0, 40);
  const tagged = await Promise.all(cands.map(async c => shape(c.x, c.type, await servicesFor(c.type, c.x.id))));
  return tagged.filter(t => t.services.length).slice(0, 20);
}

// "Because you watched X": a short row per recent title, each saying why it is there.
async function becauseRows(watched, hidden) {
  const seen = new Set(watched.map(w => w.type + w.id)), used = new Set(), rows = [];
  for (const w of watched.slice(0, 8)) {
    if (rows.length >= 3) break;
    try {
      const d = await tmdb(`/${w.type}/${w.id}/recommendations`, { language: LANG });
      const cands = (d.results || []).filter(x => { const k = w.type + x.id; return !seen.has(k) && !hidden.has(k) && !used.has(k) && x.vote_count >= 30; }).slice(0, 18);
      const items = (await Promise.all(cands.map(async x => shape(x, w.type, await servicesFor(w.type, x.id))))).filter(t => t.services.length).slice(0, 10);
      if (items.length < 5) continue;
      for (const t of items) used.add(w.type + t.id);
      rows.push({ id: 'recommended', title: 'Because you watched ' + w.title, note: 'Similar titles on your services', items });
    } catch (e) { console.error(e.message); }
  }
  return rows;
}

async function build() {
  const [newMovies, newSeries, newEpisodes, topRated] = await Promise.all([
    discoverByService('movie', { 'primary_release_date.gte': day(-120), 'primary_release_date.lte': day(0) }),
    discoverByService('tv', { 'first_air_date.gte': day(-120), 'first_air_date.lte': day(0), 'vote_count.gte': 20, without_genres: '10767,10763,10762,10766' }),
    discoverByService('tv', { 'air_date.gte': day(-10), 'air_date.lte': day(0), 'vote_count.gte': 300, without_genres: '10767,10763,10762,10766' }),
    discoverByService('movie', { 'vote_average.gte': 7, 'vote_count.gte': 500, 'primary_release_date.gte': day(-730) }),
  ]);

  // Coming soon: upcoming cinema releases + new series; tag those that already list one of my services.
  const [up, upTv] = await Promise.all([
    tmdb('/movie/upcoming', { region: REGION, language: LANG }).catch(() => ({ results: [] })),
    tmdb('/discover/tv', { language: LANG, 'first_air_date.gte': day(1), 'first_air_date.lte': day(90), sort_by: 'popularity.desc' }).catch(() => ({ results: [] })),
  ]);
  const upItems = [
    ...(up.results || []).filter(x => x.release_date > day(0)).slice(0, 14).map(x => ['movie', x]),
    ...(upTv.results || []).slice(0, 10).map(x => ['tv', x]),
  ];
  const comingSoon = (await Promise.all(upItems.map(async ([t, x]) => shape(x, t, await servicesFor(t, x.id)))))
    .sort((a, b) => a.date.localeCompare(b.date));

  const [trending, anticipatedItems] = await Promise.all([
    Promise.all(MY.map(async s => ({ s, items: await trendingFor(s) }))),
    anticipated().catch(e => { console.error(e.message); return []; }),
  ]);

  const rows = [];
  rows.push({ id: 'episodes', title: 'New episodes this week', items: newEpisodes.slice(0, 20) });
  rows.push({ id: 'movies', title: 'New movies on your services', items: newMovies.slice(0, 20) });
  rows.push({ id: 'series', title: 'New series on your services', items: newSeries.slice(0, 20) });
  rows.push({ id: 'top', title: 'Highly rated on your services', items: topRated.slice(0, 20) });
  for (const t of trending) if (t.items.length) rows.push({ id: 'trending-' + t.s.id, title: 'Trending on ' + (SHORT[t.s.name] || t.s.name), items: t.items });
  if (anticipatedItems.length) rows.push({ id: 'anticipated', title: 'Most anticipated', note: 'Upcoming films and series over the next year, by popularity', items: anticipatedItems });
  rows.push({ id: 'soon', title: 'Coming soon', note: 'A service is shown only once it is listed for Australia', items: comingSoon });
  return { generated: new Date().toISOString(), services: MY.map(s => SHORT[s.name] || s.name), rows };
}

let building = null;
async function base() {
  if (!building) building = build().finally(() => setTimeout(() => { building = null; }, TTL));
  return building;
}

// Rows read off Google TV's home by the on-TV reader: the watchlist and the "If you like X" picks.
// picks: { watchlist: [{ t, svc }], recs: [{ from, items: [{ t, svc }] }] }
const FULL_SVC = { 'Prime Video': 'Amazon Prime Video', 'Netflix': 'Netflix', 'Stan': 'Stan', 'Binge': 'Binge' };
async function pickItem(e) {
  try {
    const q = String(e && e.t || '').slice(0, 120);
    if (!q) return null;
    const r = (await tmdb('/search/multi', { query: q, language: LANG })).results || [];
    const hit = r.find(x => x.media_type === 'tv' || x.media_type === 'movie');
    if (!hit) return null;
    let services = await servicesFor(hit.media_type, hit.id);
    if (!services.length && FULL_SVC[e.svc]) services = [FULL_SVC[e.svc]];
    return shape(hit, hit.media_type, services);
  } catch (err) { console.error(err.message); return null; }
}
async function picksRows(picks, seenIds) {
  if (!picks || typeof picks !== 'object') return [];
  const rows = [];
  const wl = (Array.isArray(picks.watchlist) ? picks.watchlist : []).slice(0, 24);
  const wlItems = (await Promise.all(wl.map(pickItem))).filter(Boolean);
  if (wlItems.length) rows.push({ id: 'watchlist', title: 'Your watchlist', note: 'Saved in Google TV, on your services', items: wlItems });
  const recs = (Array.isArray(picks.recs) ? picks.recs : []).slice(0, 4);
  const seen = new Set(wlItems.map(i => i.type + i.id));
  for (const r of recs) {
    const from = String(r && r.from || '').slice(0, 80);
    const its = (await Promise.all((Array.isArray(r && r.items) ? r.items : []).slice(0, 16).map(pickItem))).filter(Boolean)
      .filter(i => { const k = i.type + i.id; if (seen.has(k) || (seenIds && seenIds.has(k))) return false; seen.add(k); return true; });
    if (its.length) rows.push({ id: 'because-' + from.toLowerCase().replace(/[^a-z0-9]+/g, '-'), title: 'Because you watched ' + from, items: its });
  }
  return rows;
}

// Shows you watch (from the history) that had a new episode in the last 7 days, one you have not marked as watched.
async function newForYou(watched) {
  const since = day(-7), today = day(0);
  const found = await Promise.all(watched.filter(w => w.type === 'tv' && w.services.length).map(async w => {
    try {
      const e = (await tmdb('/tv/' + w.id, { language: LANG })).last_episode_to_air;
      if (!e || !e.air_date || e.air_date < since || e.air_date > today) return null;
      const h = w._h;
      if (h.season && h.season < e.season_number - 1) return null;   // seasons behind: not following the new ones
      if (h.season > e.season_number || (h.season === e.season_number && h.episode >= e.episode_number)) return null;
      const { _h, watched: seen, ...rest } = w;
      return { ...rest, next: { season: e.season_number, episode: e.episode_number, name: e.name || '', air_date: e.air_date },
        progress: 'New: S' + e.season_number + ' E' + e.episode_number };
    } catch (err) { console.error(err.message); return null; }
  }));
  return found.filter(Boolean).sort((a, b) => b.next.air_date.localeCompare(a.next.air_date)).slice(0, 20);
}

// Shows you finished a season of that now have (or are about to get) the next one.
async function newSeasons(watched) {
  const from = day(-180), to = day(90), today = day(0);
  const found = await Promise.all(watched.filter(w => w.type === 'tv' && w.services.length && w._h.season).map(async w => {
    try {
      const d = await tmdb('/tv/' + w.id, { language: LANG }), h = w._h;
      const done = (d.seasons || []).find(x => x.season_number === h.season);
      if (!done || !done.episode_count || h.episode < done.episode_count) return null;   // not finished yet
      const nx = (d.seasons || []).find(x => x.season_number === h.season + 1);
      if (!nx || !nx.air_date || nx.air_date < from || nx.air_date > to) return null;
      const out = nx.air_date <= today;
      const { _h, watched: seen, progress, ...rest } = w;
      const when = new Date(nx.air_date + 'T00:00:00Z').toLocaleDateString('en-AU', { day: 'numeric', month: 'short', timeZone: 'UTC' });
      return { ...rest, flag: 'NEW SEASON', airs: nx.air_date, progress: 'Season ' + nx.season_number + (out ? ' is out' : ' starts ' + when),
        ...(out ? { next: { season: nx.season_number, episode: 1, name: '', air_date: nx.air_date } } : {}) };
    } catch (e) { console.error(e.message); return null; }
  }));
  return found.filter(Boolean).sort((a, b) => b.airs.localeCompare(a.airs));
}

// A trailer on YouTube: the official one if there is one, else any trailer or teaser.
async function trailerFor(type, id) {
  const d = await tmdb(`/${type}/${id}/videos`, { language: 'en-US' });
  const v = (d.results || []).filter(x => x.site === 'YouTube' && (x.type === 'Trailer' || x.type === 'Teaser'))
    .sort((a, b) => (b.type === 'Trailer') - (a.type === 'Trailer') || b.official - a.official || String(b.published_at).localeCompare(String(a.published_at)));
  return { key: v.length ? v[0].key : null };
}

// One row per kind instead of one per service: take each service's trending titles in turn.
function trendingMix(rows, type) {
  const by = new Map(), lists = rows.map(r => r.items.filter(i => i.type === type));
  for (let n = 0; n < 20 && by.size < 20; n++) {
    for (const l of lists) {
      const it = l[n]; if (!it || by.size >= 20 && !by.has(it.id)) continue;
      const have = by.get(it.id);
      if (!have) by.set(it.id, { ...it, services: [...it.services] });
      else for (const s of it.services) if (!have.services.includes(s)) have.services.push(s);
    }
  }
  return [...by.values()];
}

// The home screen's order. Rows not named here keep their place after the suggestions.
const HOME_ORDER = ['upnext', 'newseason', 'episodes', 'mylist', 'madefor', 'recommended', 'forgotten', 'plex-pick', 'watched', '*', 'movies', 'series', 'trend-movies', 'trend-series', 'anticipated', 'soon'];
function arrange(rows) {
  const rank = (r) => { const i = HOME_ORDER.indexOf(r.id); return i >= 0 ? i : HOME_ORDER.indexOf('*'); };
  return [...rows].sort((a, b) => rank(a) - rank(b));
}

// Every saved list in one row: newly saved titles first, then each list's own order, taking the services in turn.
function myListRow(listRowsNow, skip = new Set()) {
  const by = new Map(), names = [];
  for (const row of listRowsNow) {
    const svc = row.id.slice(5), stored = listStore[svc] || [];
    names.push(svc === 'plex' ? 'Plex' : SHORT[LIST_OWN[svc]] || LIST_OWN[svc]);
    for (const it of row.items) {
      if (skip.has(it.type + it.id)) continue;   // already shown in Up next
      const at = stored.findIndex(s => s.id === it.id && s.type === it.type);
      const rank = at < 0 ? 999 : at, added = (stored[at] || {}).addedAt || 0;
      const have = by.get(it.type + it.id);
      if (!have) by.set(it.type + it.id, { it: { ...it, services: [...it.services] }, rank, added });
      else { have.rank = Math.min(have.rank, rank); have.added = Math.max(have.added, added); for (const s of it.services) if (!have.it.services.includes(s)) have.it.services.push(s); }
    }
  }
  if (!by.size) return null;
  const items = [...by.values()].sort((a, b) => b.added - a.added || a.rank - b.rank).slice(0, 40).map(e => e.it);
  return { id: 'mylist', title: 'My list', note: 'Saved on ' + names.join(', '), items };
}

// Shared rows (cached) plus rows personal to the history sent with the request.
async function home(rawHistory, picks) {
  const b = await base();
  const history = cleanHistory(rawHistory);
  const trending = b.rows.filter(r => /^trending-/.test(r.id));
  const shared = b.rows.filter(r => r.id !== 'top' && !/^trending-/.test(r.id));
  const mixed = [['trend-movies', 'Trending movies', 'movie'], ['trend-series', 'Trending series', 'tv']]
    .map(([id, title, type]) => ({ id, title, note: 'Across your services', items: trendingMix(trending, type) })).filter(r => r.items.length);
  if (!history.length) {
    const rows = [...shared, ...mixed];
    await decorateRows([...rows, ...trending]);
    return { ...b, rows, trending };
  }
  const watched = await resolveHistory(history);
  const hidden = hiddenKeys();
  const [upNext, because, pickRows] = await Promise.all([upNextRow(watched), becauseRows(watched, hidden), picksRows(picks, new Set(watched.map(w => w.type + w.id)))]);
  // each show appears once: caught up -> "New episodes"; still behind -> stays in "Up next", marked
  let fresh = await newForYou(watched);
  const newById = new Map(fresh.map(f => [f.id, f]));
  const next = upNext.filter(u => {
    const f = newById.get(u.id);
    if (!f) return true;
    if (u.next.season === f.next.season && u.next.episode === f.next.episode) return false;
    u.progress += ' · new ep out'; fresh = fresh.filter(x => x.id !== u.id);
    return true;
  });
  const seasons = await newSeasons(watched);
  const back = new Set(seasons.map(i => i.id));
  const mine = [];
  if (seasons.length) mine.push({ id: 'newseason', title: 'New seasons', note: 'Shows you finished that are back', items: seasons });
  fresh = fresh.filter(f => !back.has(f.id));
  for (let i = next.length - 1; i >= 0; i--) if (next[i].type === 'tv' && back.has(next[i].id)) next.splice(i, 1);
  if (fresh.length) mine.push({ id: 'episodes', title: 'New episodes of your shows', note: 'Aired in the last 7 days', items: fresh });
  if (next.length) mine.push({ id: 'upnext', title: 'Up next', note: 'The next episode of shows you are watching', items: next });
  // Disney+ has no watch dates, so its titles carry stand-in times: show at most 5 that are only on Disney+
  let disneyShown = 0;
  const above = new Set([...seasons, ...next, ...fresh].map(i => i.type + i.id));   // no repeats of the rows higher up
  const recent = watched.map(({ _h, ...r }) => r).filter(r => !above.has(r.type + r.id)).filter(r => {
    const onlyDisney = Array.isArray(r.services) && r.services.length === 1 && r.services[0] === 'Disney Plus';
    return !onlyDisney || ++disneyShown <= 5;
  });
  if (recent.length) mine.push({ id: 'watched', title: 'Recently watched', items: recent });
  if (because.length) mine.push(...because);
  else {   // too little to go on for separate rows: one mixed row
    const recommended = await recommend(watched.slice(0, 8));
    if (recommended.length) mine.push({ id: 'recommended', title: 'Recommended for you', note: 'Based on what you have watched, on your services', items: recommended });
  }
  mine.push(...pickRows);
  const all = [...mine, ...shared.filter(r => r.id !== 'episodes'), ...mixed];
  await decorateRows([...all, ...trending]);
  return { ...b, rows: all, trending };
}

// Match titles captured on the TV to TMDB ids. body: { items: [{ title, tv: bool }] } -> { results: [{ id, type, title } | null] }
async function resolveTitles(items) {
  const clean = (Array.isArray(items) ? items : []).slice(0, 30);
  const results = await Promise.all(clean.map(async it => {
    try {
      const q = String(it.title || '').slice(0, 120);
      if (!q) return null;
      const type = it.tv ? 'tv' : 'movie';
      const yr = Number(it.year) || 0;   // a year (Plex gives one) pins down remakes and same-named titles
      let r = yr ? ((await tmdb('/search/' + type, { query: q, language: LANG, ...(it.tv ? { first_air_date_year: yr } : { year: yr }) })).results || []) : [];
      if (!r.length) r = (await tmdb('/search/' + type, { query: q, language: LANG })).results || [];
      if (!r.length) {   // fall back to the other kind (a movie shown without an episode number, or vice versa)
        const other = type === 'tv' ? 'movie' : 'tv';
        r = (await tmdb('/search/' + other, { query: q, language: LANG })).results || [];
        if (r.length) return { id: r[0].id, type: other, title: r[0].title || r[0].name };
        return null;
      }
      // prefer a result titled exactly what the service shows ("Tempest" is not "The Tempest"); else TMDB's best guess
      const same = (x) => String(x.title || x.name || '').trim().toLowerCase() === q.trim().toLowerCase();
      const best = r.find(same) || r[0];
      return { id: best.id, type, title: best.title || best.name };
    } catch (e) { console.error(e.message); return null; }
  }));
  return { results };
}

// ---- stored copy of the history (so a reset or replaced TV can restore it) ----
// Lives in DATA_DIR; mount a persistent folder there or it is lost when the container is recreated.
const DATA = process.env.DATA_DIR || path.join(DIR, 'data');
const STORE = path.join(DATA, 'history.json');
try { fs.mkdirSync(DATA, { recursive: true }); } catch (e) { console.error('Cannot create ' + DATA + ': ' + e.message); }

function loadStored() {
  try { const a = JSON.parse(fs.readFileSync(STORE, 'utf8')); return Array.isArray(a) ? a : []; } catch { return []; }
}
const sanitize = (h) => (Array.isArray(h) ? h : [])
  .filter(e => e && Number.isInteger(e.id) && (e.type === 'tv' || e.type === 'movie'))
  .map(e => ({ id: e.id, type: e.type, title: String(e.title || '').slice(0, 160), season: Number(e.season) || 0, episode: Number(e.episode) || 0, ts: Number(e.ts) || 0 }))
  .slice(0, 500);
function storeHistory(raw) {
  try {
    const next = sanitize(raw);
    if (!next.length) return;   // never overwrite the copy with an empty history
    const old = loadStored();
    if (JSON.stringify(old) === JSON.stringify(next)) return;
    // if the new history is much smaller (e.g. a wiped TV), keep the old copy aside first
    if (old.length >= 4 && next.length < old.length * 0.5) fs.writeFileSync(path.join(DATA, 'history.' + Date.now() + '.json'), JSON.stringify(old));
    fs.writeFileSync(STORE + '.tmp', JSON.stringify(next));
    fs.renameSync(STORE + '.tmp', STORE);
  } catch (e) { console.error('storeHistory: ' + e.message); }
}

// ---- "Not interested": titles the TV asked not to be suggested again ----
const HIDDEN = path.join(DATA, 'hidden.json');
function loadHidden() { try { const a = JSON.parse(fs.readFileSync(HIDDEN, 'utf8')); return Array.isArray(a) ? a : []; } catch { return []; } }
const hiddenKeys = () => new Set(loadHidden().map(h => h.type + h.id));
function setHidden(b) {
  if (!Number.isInteger(b.id) || (b.type !== 'tv' && b.type !== 'movie')) throw new Error('bad title');
  const list = loadHidden().filter(h => !(h.id === b.id && h.type === b.type));
  if (!b.undo) list.unshift({ id: b.id, type: b.type, title: String(b.title || '').slice(0, 160), ts: Date.now() });
  fs.writeFileSync(HIDDEN + '.tmp', JSON.stringify(list.slice(0, 2000)));
  fs.renameSync(HIDDEN + '.tmp', HIDDEN);
  return { hidden: list.length };
}
// Suggestion rows drop hidden titles. History and saved lists are the user's own, so they stay.
const OWN_ROWS = new Set(['newseason', 'upnext', 'episodes', 'watched', 'mylist']);
const unhidden = (rows, hidden) => rows.map(r => OWN_ROWS.has(r.id) ? r : { ...r, items: r.items.filter(i => !hidden.has(i.type + i.id)) }).filter(r => r.items.length);

// ---- viewing feed: history sent in by an outside source (for example import-netflix.ps1) ----
// Entries: { id, type, title, season, episode (last COMPLETED), ts }. The TV merges these into its own history
// (a feed entry wins only when it is newer than the TV's entry), so marks made on the TV are not overwritten.
const FEED = path.join(DATA, 'pc-feed.json');
function loadFeed() { try { const a = JSON.parse(fs.readFileSync(FEED, 'utf8')); return Array.isArray(a) ? a : []; } catch { return []; } }
// ---- TheTVDB (optional): a second place to look up an episode number by name when TMDB's names differ. Netflix often
// uses TheTVDB's "Netflix order" (e.g. a 6-part series that TMDB lists as 3 generic "Episode N" entries).
const TVDB_KEY = process.env.TVDB_KEY || '';
let tvdbToken = null, tvdbTokenAt = 0;
async function tvdbFetch(p, retry = true) {
  if (!tvdbToken || Date.now() - tvdbTokenAt > 20 * 24 * 3600 * 1000) {
    const r = await fetch('https://api4.thetvdb.com/v4/login', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ apikey: TVDB_KEY }) });
    if (!r.ok) throw new Error('TheTVDB login ' + r.status);
    tvdbToken = (await r.json()).data.token; tvdbTokenAt = Date.now();
  }
  const r = await fetch('https://api4.thetvdb.com/v4' + p, { headers: { Authorization: 'Bearer ' + tvdbToken, accept: 'application/json' } });
  if (r.status === 401 && retry) { tvdbToken = null; return tvdbFetch(p, false); }
  if (!r.ok) throw new Error('TheTVDB ' + r.status + ' ' + p);
  return r.json();
}
const tvdbEps = new Map();   // tmdb id -> Promise of [{ season, n, name }] across the orders TheTVDB offers
function tvdbEpisodes(tmdbId) {
  if (!tvdbEps.has(tmdbId)) {
    tvdbEps.set(tmdbId, (async () => {
      const ext = await tmdb('/tv/' + tmdbId + '/external_ids');
      if (!ext.tvdb_id) return [];
      const all = [];
      for (const order of ['dvd', 'official']) {
        for (let page = 0; page < 8; page++) {
          let d; try { d = await tvdbFetch('/series/' + ext.tvdb_id + '/episodes/' + order + '?page=' + page); } catch { break; }
          const eps = (d.data && d.data.episodes) || [];
          for (const e of eps) all.push({ season: e.seasonNumber, n: e.number, name: e.name });
          if (!d.links || !d.links.next || !eps.length) break;
        }
      }
      return all;
    })().catch(e => { console.error('tvdb: ' + e.message); tvdbEps.delete(tmdbId); return []; }));
  }
  return tvdbEps.get(tmdbId);
}

async function ingest(source, items) {
  const clean = (Array.isArray(items) ? items : []).filter(x => x && x.title).slice(0, 400);
  const feed = loadFeed();
  const byId = new Map(feed.map(e => [e.type + e.id, e]));
  let added = 0, updated = 0, unmatched = [];
  const seasons = new Map();   // "id:season" -> [{ n, name }]
  const epNumber = async (id, season, name) => {
    const key = id + ':' + season;
    if (!seasons.has(key)) {
      let eps = [];
      try { eps = ((await tmdb('/tv/' + id + '/season/' + season, { language: LANG })).episodes || []).map(e => ({ n: e.episode_number, name: e.name })); } catch { /* unknown season */ }
      seasons.set(key, eps);
    }
    const norm = (s) => String(s || '').toLowerCase().replace(/[^a-z0-9]+/g, '');
    const hit = seasons.get(key).find(e => norm(e.name) === norm(name));
    if (hit) return hit.n;
    if (TVDB_KEY && name) {   // TMDB has no episode by that name: try TheTVDB
      const alt = (await tvdbEpisodes(id)).find(e => e.season === season && norm(e.name) === norm(name));
      if (alt) return alt.n;
    }
    return 0;
  };
  for (let i = 0; i < clean.length; i += 25) {
    const chunk = clean.slice(i, i + 25);
    const { results } = await resolveTitles(chunk.map(x => ({ title: x.title, tv: !!x.tv, year: x.year })));
    for (let k = 0; k < chunk.length; k++) {
      const x = chunk[k], r = results[k];
      if (!r) { unmatched.push(x.title); continue; }
      let ep = Number(x.episode) || 0;
      if (r.type === 'tv' && !ep && Number(x.season) > 0) {
        // the highest episode watched in that season counts as the last completed one
        for (const t of [x.epTitle, ...(Array.isArray(x.epTitles) ? x.epTitles : [])].filter(Boolean)) ep = Math.max(ep, await epNumber(r.id, Number(x.season), t));
      }
      const e = { id: r.id, type: r.type, title: r.title, season: r.type === 'tv' ? Number(x.season) || 0 : 0, episode: r.type === 'tv' ? ep : 0, ts: Number(x.ts) || 0, src: source };
      if (x.sig) e.sig = String(x.sig).slice(0, 160);
      const old = byId.get(e.type + e.id);
      if (!e.ts) {
        // a source with no dates (Binge's row): keep the old time while nothing has moved, so the TV's own marks are not
        // overridden every run; otherwise "now", staggered so the row's listed order is kept
        // a source that also sends a signature (Disney+: time remaining / next episode) is re-stamped when it changes,
        // since that means it was watched since the last read; a stored entry with no signature yet just learns it
        const same = old && old.season === e.season && old.episode === e.episode && (!x.sig || !old.sig || old.sig === e.sig);
        e.ts = same ? old.ts : Date.now() - (i + k) * 60000;
      }
      if (!old) { byId.set(e.type + e.id, e); added++; }
      else if (e.ts >= old.ts) { byId.set(e.type + e.id, e); updated++; }
    }
  }
  const out = [...byId.values()].sort((a, b) => b.ts - a.ts).slice(0, 500);
  fs.writeFileSync(FEED + '.tmp', JSON.stringify(out));
  fs.renameSync(FEED + '.tmp', FEED);
  return { added, updated, unmatched, total: out.length };
}

// ---- Plex: read straight from the Plex Media Server on the LAN (it answers history requests without a token from the
// local network). PLEX_URL / PLEX_ACCOUNT (the account id of your own Plex user: 1 is the server owner) can be set in env.
const PLEX_URL = (process.env.PLEX_URL || '').replace(/\/+$/, '');
const PLEX_ACCOUNT = process.env.PLEX_ACCOUNT || '1';
// Plex is off until you set PLEX_URL, or PLEX_URLS (comma-separated) if you run more than one server.
const PLEX_SERVERS = (process.env.PLEX_URLS || PLEX_URL).split(',').map(x => x.trim().replace(/\/+$/, '')).filter(Boolean);
const xmlAttrs = (tag) => { const o = {}; for (const m of tag.matchAll(/(\w+)="([^"]*)"/g)) o[m[1]] = m[2].replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&#(\d+);/g, (_, n) => String.fromCharCode(+n)).replace(/&amp;/g, '&'); return o; };
let plexLast = { at: 0, read: 0, error: '' };
// What is in the Plex library (TMDB ids from Plex's own metadata), so titles you own get a Plex badge
let plexLib = { movie: new Set(), tv: new Set() };
const plexMetaBy = {};   // per server: 'tv123' -> { added, views, started, dated }
const plexLibBy = {};   // last good library per server, so one server being off does not drop the other's titles
const plexHas = (type, id) => !!(plexLib[type] && plexLib[type].has(Number(id)));
// where each title sits on a Plex server (server id + item key), so the TV can open the title page itself
const plexKeyBy = {};   // per server: 'movie:123' -> '<ratingKey>'
const plexMachine = {}; // per server: machineIdentifier
const plexOpenFor = (type, id) => {
  for (const base of PLEX_SERVERS) { const k = plexKeyBy[base] && plexKeyBy[base][type + ':' + Number(id)]; if (k && plexMachine[base]) return { m: plexMachine[base], k }; }
  return null;
};
async function plexLibraryLoad() {
  for (const base of PLEX_SERVERS) {
    try {
      const secs = await (await fetch(base + '/library/sections', { signal: AbortSignal.timeout(15000) })).text();
      const lib = { movie: new Set(), tv: new Set() };
      const keys = {}, meta = {};
      if (!plexMachine[base]) { const mi = (await (await fetch(base + '/identity', { signal: AbortSignal.timeout(10000) })).text()).match(/machineIdentifier="([^"]+)"/); if (mi) plexMachine[base] = mi[1]; }
      for (const m of secs.matchAll(/<Directory\b[^>]*>/g)) {
        const a = xmlAttrs(m[0]);
        const kind = a.type === 'movie' ? 'movie' : a.type === 'show' ? 'tv' : null;
        if (!kind || !a.key) continue;
        const xml = await (await fetch(base + '/library/sections/' + a.key + '/all?includeGuids=1', { signal: AbortSignal.timeout(60000) })).text();
        for (const g of xml.matchAll(/<Guid id="tmdb:\/\/(\d+)"/g)) lib[kind].add(Number(g[1]));
        for (const b of xml.matchAll(/<(Video|Directory)\b[^>]*?\bratingKey="(\d+)"[^>]*>([\s\S]*?)<\/\1>/g)) {
          const g = b[3].match(/<Guid id="tmdb:\/\/(\d+)"/); if (g) keys[kind + ':' + Number(g[1])] = b[2];
          if (g) { const h = xmlAttrs(/^<[^>]*>/.exec(b[0])[0]);
            meta[kind + Number(g[1])] = { added: (Number(h.addedAt) || 0) * 1000, views: Number(h.viewCount) || Number(h.viewedLeafCount) || 0, started: !!h.viewOffset }; }
        }
      }
      // a server that was rebuilt shows everything as added at once: its dates say nothing about when you got a title
      const when = Object.values(meta).map(v => v.added).filter(Boolean).sort((a, b) => a - b);
      const dated = when.length > 0 && when[Math.floor(when.length * 0.9)] - when[Math.floor(when.length * 0.1)] > 180 * 86400000;
      for (const v of Object.values(meta)) v.dated = dated && v.added > 0;
      if (lib.movie.size + lib.tv.size) { plexLibBy[base] = lib; plexKeyBy[base] = keys; plexMetaBy[base] = meta; }
      console.log('plex library ' + base + ': ' + lib.movie.size + ' movies, ' + lib.tv.size + ' shows');
    } catch (e) { console.error('plex library ' + base + ': ' + e.message); }
  }
  const all = { movie: new Set(), tv: new Set() };
  for (const l of Object.values(plexLibBy)) { for (const x of l.movie) all.movie.add(x); for (const x of l.tv) all.tv.add(x); }
  if (all.movie.size + all.tv.size) plexLib = all;
}
setTimeout(plexLibraryLoad, 3000);
setInterval(plexLibraryLoad, 30 * 60 * 1000);
async function plexScan() {
  if (!PLEX_SERVERS.length) return;
  try {
    const xmls = [], errs = [];
    for (const base of PLEX_SERVERS) {
      try {
        const r = await fetch(base + '/status/sessions/history/all?accountID=' + encodeURIComponent(PLEX_ACCOUNT) + '&sort=viewedAt:desc&X-Plex-Container-Start=0&X-Plex-Container-Size=150', { signal: AbortSignal.timeout(15000) });
        if (!r.ok) throw new Error('Plex said ' + r.status);
        xmls.push(await r.text());
      } catch (e) { errs.push(base + ': ' + (e.message || e)); }
    }
    if (!xmls.length) throw new Error(errs.join('; '));
    const seen = new Set(), items = [];
    const vids = xmls.flatMap(x => [...x.matchAll(/<Video\b[^>]*>/g)].map(m => m[0])).sort((p, q) => (Number(xmlAttrs(q).viewedAt) || 0) - (Number(xmlAttrs(p).viewedAt) || 0));
    for (const tag of vids) {
      const a = xmlAttrs(tag);
      const ts = (Number(a.viewedAt) || 0) * 1000;
      let it;
      if (a.type === 'episode' && a.grandparentTitle) it = { title: a.grandparentTitle, tv: true, season: Number(a.parentIndex) || 0, episode: Number(a.index) || 0, ts };
      else if (a.type === 'movie' && a.title) it = { title: a.title, tv: false, ts, year: (a.originallyAvailableAt || '').slice(0, 4) };
      else continue;
      if (seen.has(it.title.toLowerCase())) continue;   // newest first: keep the latest viewing of each title
      seen.add(it.title.toLowerCase()); items.push(it);
    }
    plexLast = { at: Date.now(), read: items.length, error: '' };
    if (items.length) { const out = await ingest('plex', items); console.log('plex: ' + items.length + ' read -> ' + JSON.stringify(out).slice(0, 200)); }
  } catch (e) { plexLast = { at: Date.now(), read: 0, error: String(e.message || e) }; console.error('plex: ' + plexLast.error); }
}
setTimeout(plexScan, 5000);
setInterval(plexScan, 30 * 60 * 1000);

// ---- "Made for you" and "Forgotten in your library": picks scored against the viewer's own taste.
// Taste is learned from watch history (how far, how recently), Plex plays and what is kept in Plex, minus "Not interested".
// Everything is worked out here; TMDB is only asked for each title's genres, themes and people (kept on disk).
const FEATURES = path.join(DATA, 'features.json');
let features = {};
try { features = JSON.parse(fs.readFileSync(FEATURES, 'utf8')); } catch { features = {}; }
let taste = { at: 0, made: [], forgotten: [] };

// TMDB's terms allow its data to be cached for six months at most: anything older (or undated) is dropped and,
// if still wanted, asked for again.
const FEATURE_MAX_AGE = 150 * 86400000;
function purgeFeatures() {
  let n = 0;
  for (const k of Object.keys(features)) if (!(Date.now() - features[k].t < FEATURE_MAX_AGE)) { delete features[k]; n++; }
  return n;
}
const saveFeatures = () => { try { fs.writeFileSync(FEATURES + '.tmp', JSON.stringify(features)); fs.renameSync(FEATURES + '.tmp', FEATURES); } catch (e) { console.error('features: ' + e.message); } };
if (purgeFeatures()) saveFeatures();

async function loadFeatures(keys) {
  const purged = purgeFeatures();
  const todo = [...new Set(keys)].filter(k => !features[k]);
  let i = 0, done = 0;
  await Promise.all(Array.from({ length: 8 }, async () => {
    while (i < todo.length) {
      const k = todo[i++], type = k.startsWith('tv') ? 'tv' : 'movie';
      try {
        const d = await tmdb('/' + type + '/' + k.slice(type.length), { language: LANG, append_to_response: 'keywords,credits' });
        const kw = (d.keywords && (d.keywords.keywords || d.keywords.results)) || [];
        const crew = (d.credits && d.credits.crew) || [], cast = (d.credits && d.credits.cast) || [];
        const makers = type === 'tv' ? (d.created_by || []) : crew.filter(c => c.job === 'Director');
        features[k] = {
          t: Date.now(),
          x: { id: d.id, title: d.title || d.name, release_date: d.release_date || d.first_air_date || '', overview: d.overview || '', poster_path: d.poster_path, backdrop_path: d.backdrop_path, vote_average: d.vote_average },
          votes: d.vote_count || 0, pop: d.popularity || 0,
          g: (d.genres || []).map(g => g.name), k: kw.slice(0, 20).map(x => x.name),
          m: makers.slice(0, 2).map(p => p.name), a: cast.slice(0, 4).map(p => p.name),
        };
        if (++done % 200 === 0) saveFeatures();
      } catch (e) { /* a title TMDB no longer has: leave it out */ }
    }
  }));
  if (done || purged) saveFeatures();
}

// keywords that describe how a title was made rather than what it is like
const DULL = new Set(['based on novel or book', 'based on comic', 'sequel', 'duringcreditsstinger', 'aftercreditsstinger', 'woman director', 'remake', 'miniseries', 'based on true story', 'anime', 'live action remake']);
const featureList = (f) => [
  ...f.g.map(n => ['g', n]), ...f.k.filter(n => !DULL.has(n)).map(n => ['k', n]),
  ...f.m.map(n => ['m', n]), ...f.a.map(n => ['a', n]),
].map(([t, n]) => t + ':' + n);
const KIND_WEIGHT = { g: 1, k: 2.2, m: 1.8, a: 1.2 };

// How much one history entry says about taste: depth of watching, faded by age.
function historyWeight(h) {
  let w = 1;
  if (h.type === 'tv') {
    const eps = h.season ? (h.season - 1) * 10 + h.episode : 1;
    w = eps >= 20 ? 3 : eps >= 8 ? 2.2 : eps >= 4 ? 1.4 : eps >= 2 ? 0.6 : 0.3;
    if (eps <= 1 && h.ts && Date.now() - h.ts > 90 * 86400000) w = -0.3;   // tried one episode long ago and never went back
  }
  const age = h.ts ? (Date.now() - h.ts) / 86400000 : 365;
  return w * (0.4 + 0.6 * Math.pow(0.5, age / 365));
}

function plexEverything() {
  const all = new Map();
  for (const m of Object.values(plexMetaBy)) for (const [k, v] of Object.entries(m)) {
    const have = all.get(k);
    if (!have) all.set(k, { ...v });
    else { have.views += v.views; have.started = have.started || v.started; have.added = Math.min(have.added || v.added, v.added || have.added); have.dated = have.dated || v.dated; }
  }
  return all;
}

async function buildTaste() {
  try {
    const history = sanitize(loadStored()), lib = plexEverything(), hidden = loadHidden();
    if (history.length + lib.size < 10) return;
    const key = (h) => h.type + h.id;
    await loadFeatures([...history.map(key), ...lib.keys(), ...hidden.map(key)]);

    const weight = new Map(), add = (k, w) => weight.set(k, (weight.get(k) || 0) + w);
    for (const h of history) add(key(h), historyWeight(h));
    for (const [k, v] of lib) {
      add(k, 0.1);                                          // you chose to keep it
      if (v.views) add(k, Math.min(v.views, 4) * 0.6);      // played, and played again
    }
    for (const h of hidden) add(key(h), -1.5);

    const watched = new Set([...history.map(key), ...[...lib].filter(([, v]) => v.views || v.started).map(([k]) => k)]);

    // streaming candidates: titles like the favourites, plus what is popular in the favourite genres on your services
    const favourites = [...weight].filter(([k, w]) => w > 0.8 && features[k]).sort((a, b) => b[1] - a[1]).slice(0, 30).map(([k]) => k);
    const candidates = new Set();
    await Promise.all(favourites.map(async k => {
      const type = k.startsWith('tv') ? 'tv' : 'movie';
      try { for (const x of (await tmdb('/' + type + '/' + k.slice(type.length) + '/recommendations', { language: LANG })).results || []) if (x.vote_count >= 50) candidates.add(type + x.id); } catch { /* skip */ }
    }));
    await loadFeatures([...candidates]);

    // rarity: a theme shared with few titles says more than "Drama"
    const df = new Map();
    const pool = Object.values(features);
    for (const f of pool) for (const x of new Set(featureList(f))) df.set(x, (df.get(x) || 0) + 1);
    const idf = (x) => Math.log((pool.length + 1) / ((df.get(x) || 0) + 1));

    const profile = new Map(), sources = new Map();
    for (const [k, w] of weight) {
      const f = features[k]; if (!f) continue;
      const list = featureList(f);
      for (const x of list) {
        profile.set(x, (profile.get(x) || 0) + w);
        if (w > 0.5) { const s = sources.get(x) || []; s.push([w, f.x.title, k]); sources.set(x, s); }
      }
    }
    const top = {};
    for (const [x, v] of profile) top[x[0]] = Math.max(top[x[0]] || 1, v);

    const score = (k) => {
      const f = features[k], parts = featureList(f).map(x => ({ x, v: KIND_WEIGHT[x[0]] * ((profile.get(x) || 0) / top[x[0]]) * idf(x) }));
      // the strongest matches count most, so a title with many themes is not favoured just for having them
      const best = [...parts].sort((a, b) => b.v - a.v).slice(0, 8);
      let s = best.reduce((n, p) => n + p.v, 0) + parts.filter(p => p.v < 0).reduce((n, p) => n + p.v, 0);
      if (f.votes >= 50) s *= 1 + Math.max(-0.4, Math.min(0.3, (f.x.vote_average - 6.8) * 0.15)); else s *= 0.6;
      return { k, f, s, best };
    };

    // "Legal drama, like Matlock and Boston Legal"
    const because = (e) => {
      const cap = (t) => t.includes(',') ? t.replace(/(^|[\s,(-])([a-z])/g, (m, a, b) => a + b.toUpperCase()) : t.charAt(0).toUpperCase() + t.slice(1);   // a place gets capitals
      for (const p of e.best) {
        const names = [...new Set((sources.get(p.x) || []).filter(s => s[2] !== e.k).sort((a, b) => b[0] - a[0]).map(s => s[1]))].slice(0, 2);
        if (!names.length || p.v <= 0) continue;
        const kind = p.x[0], name = p.x.slice(2), like = names.join(' and ');
        if (kind === 'm') return { why: 'From ' + name + ', who made ' + names[0], tag: p.x };
        if (kind === 'a') return { why: 'With ' + name + ', from ' + names[0], tag: p.x };
        if (kind === 'k') return { why: cap(name) + ', like ' + like, tag: p.x };
        return { why: name + ', like ' + like, tag: p.x };
      }
      return { why: 'Close to what you usually watch', tag: 'x' };
    };

    // take the best, but no more than three picks for the same reason
    const pick = (list, n) => {
      const used = new Map(), out = [];
      for (const e of list) {
        const r = because(e);
        if ((used.get(r.tag) || 0) >= 3) continue;
        used.set(r.tag, (used.get(r.tag) || 0) + 1);
        out.push({ ...e, why: r.why });
        if (out.length >= n) break;
      }
      return out;
    };
    const item = async (e, why) => ({ ...shape(e.f.x, e.k.startsWith('tv') ? 'tv' : 'movie', await servicesFor(e.k.startsWith('tv') ? 'tv' : 'movie', e.f.x.id)), why });

    const no = new Set(hidden.map(key));
    const unseen = [...new Set([...candidates, ...lib.keys()])].filter(k => features[k] && !watched.has(k) && !no.has(k) && (lib.has(k) || !weight.has(k)));
    const ranked = unseen.map(score).map(e => (lib.has(e.k) ? { ...e, s: e.s * 1.05 } : e)).sort((a, b) => b.s - a.s);

    const made = [];
    for (const e of pick(ranked, 90)) {
      const it = await item(e, e.why);
      if (it.services.length) made.push(it);
      if (made.length >= 40) break;
    }

    // Forgotten: in the library a long while (where the date can be trusted), never played; a new handful every three days
    const inMade = new Set(made.slice(0, 20).map(i => i.type + i.id));
    const old = Date.now() - 2 * 365 * 86400000;
    const stale = ranked.filter(e => lib.has(e.k) && !inMade.has(e.k) && (!lib.get(e.k).dated || lib.get(e.k).added < old));
    const strong = pick(stale, 120);
    const turn = Math.floor(Date.now() / (3 * 86400000));
    const order = (k) => { let h = turn; for (const c of k) h = (h * 31 + c.charCodeAt(0)) >>> 0; return h; };
    const forgotten = [];
    for (const e of [...strong].sort((a, b) => order(a.k) - order(b.k)).slice(0, 30)) {
      const m = lib.get(e.k);
      forgotten.push(await item(e, (m.dated ? 'Added ' + new Date(m.added).getFullYear() : 'In your library') + ' · ' + e.why));
    }

    const rows = [{ items: made }, { items: forgotten }];
    await decorateRows(rows);
    taste = { at: Date.now(), made, forgotten };
    console.log('taste: ' + history.length + ' history, ' + lib.size + ' in Plex -> ' + made.length + ' made for you, ' + forgotten.length + ' forgotten');
  } catch (e) { console.error('taste: ' + e.message); }
}
setTimeout(buildTaste, 45000);
setInterval(buildTaste, 3600 * 1000);

// Watched since the last build drops out straight away.
function tasteRows(history) {
  const seen = new Set(cleanAll(history).map(h => h.type + h.id));
  const fresh = (list) => list.filter(i => !seen.has(i.type + i.id)).slice(0, 20);
  return [
    { id: 'madefor', title: 'Made for you', note: 'Weighed from everything you watch and keep in Plex', items: fresh(taste.made) },
    { id: 'forgotten', title: 'Forgotten in your library', note: 'Unwatched in Plex, and your kind of thing', items: fresh(taste.forgotten) },
  ].filter(r => r.items.length);
}
const cleanAll = (h) => (Array.isArray(h) ? h : []).filter(e => e && Number.isInteger(e.id) && e.type);

// ---- Plex collections (made by Kometa): each becomes a row in the TV's Plex view, unwatched titles first, and one of
// them is picked each day for a row on Home. Built in the background (hundreds of TMDB lookups), then served from memory.
let plexRowsCache = { at: 0, rows: [] };
async function plexCollectionsBuild() {
  try {
    const getXml = async (base, p, ms = 30000) => (await fetch(base + p, { signal: AbortSignal.timeout(ms) })).text();
    const cols = [];
    for (let si = 0; si < PLEX_SERVERS.length; si++) {
      const base = PLEX_SERVERS[si];
      try {
        const mine = [];
        for (const m of (await getXml(base, '/library/sections')).matchAll(/<Directory\b[^>]*>/g)) {
          const a = xmlAttrs(m[0]);
          if ((a.type !== 'movie' && a.type !== 'show') || !a.key) continue;
          for (const c of (await getXml(base, '/library/sections/' + a.key + '/collections?X-Plex-Container-Size=500')).matchAll(/<Directory\b[^>]*>/g)) {
            const x = xmlAttrs(c[0]);
            if (x.type === 'collection' && x.ratingKey && Number(x.childCount) >= 8) mine.push({ base, si, key: x.ratingKey, title: x.title, count: Number(x.childCount) });
          }
        }
        cols.push(...mine.slice(0, 30));
      } catch (e) { console.error('plex collections ' + base + ': ' + e.message); }
    }
    const rows = [];
    for (const col of cols) {
      const xml = await getXml(col.base, '/library/collections/' + col.key + '/children?includeGuids=1');
      const found = [];
      for (const b of xml.matchAll(/<(Video|Directory)\b[^>]*?(?:\/>|>[\s\S]*?<\/\1>)/g)) {
        const head = xmlAttrs(/^<[^>]*>/.exec(b[0])[0]);
        const g = /<Guid id="tmdb:\/\/(\d+)"/.exec(b[0]);
        if (!g) continue;
        found.push({ id: Number(g[1]), type: head.type === 'show' ? 'tv' : 'movie', seen: Number(head.viewCount) > 0 });
      }
      const keep = /^rewatch/i.test(col.title);   // a rewatch list keeps Kometa's order (most replayed first)
      const ordered = (keep ? found : [...found.filter(f => !f.seen), ...found.filter(f => f.seen)]).slice(0, 20);   // unwatched first, collection order kept
      const items = [];
      let i = 0;
      await Promise.all(Array.from({ length: 8 }, async () => {
        while (i < ordered.length) {
          const f = ordered[i++];
          try { items[ordered.indexOf(f)] = shape(await tmdb('/' + f.type + '/' + f.id, { language: LANG }), f.type, await servicesFor(f.type, f.id)); } catch { /* skip */ }
        }
      }));
      const list = items.filter(Boolean);
      if (list.length >= 5) rows.push({ id: 'plexcol-' + col.si + '-' + col.key, title: col.title, note: col.count + ' in your Plex library' + (!keep && found.some(f => f.seen) ? ' · unwatched first' : ''), items: list });
    }
    await decorateRows(rows);
    plexRowsCache = { at: Date.now(), rows };
    console.log('plex collections: ' + rows.length + ' rows');
  } catch (e) { console.error('plex collections: ' + e.message); }
}
setTimeout(plexCollectionsBuild, 25000);
setInterval(plexCollectionsBuild, 6 * 3600 * 1000);
function plexPickRow() {
  const r = plexRowsCache.rows;
  if (!r.length) return null;
  const c = r[Math.floor(Date.now() / 86400000) % r.length];
  return { id: 'plex-pick', title: 'From your Plex library: ' + c.title, note: 'A different collection each day', items: c.items };
}

// ---- Deep links: the id of a title on a streaming service, so "Open Netflix" lands on the title itself.
// Title ids a service uses in its own links, kept in links.json. This project does not include a way of collecting them.
const LINK_SERVICES = { netflix: 'Netflix', prime: 'Amazon Prime Video', disney: 'Disney Plus', stan: 'Stan' };
const LINK_ID = { netflix: /^\d{3,12}$/, disney: /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/, stan: /^\d{4,10}$/, prime: /^amzn1\.dv\.gti\.[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/ };
let linkStore = {};
try { linkStore = JSON.parse(fs.readFileSync(LINKS, 'utf8')); } catch { linkStore = {}; }
const saveLinks = () => { try { fs.writeFileSync(LINKS + '.tmp', JSON.stringify(linkStore)); fs.renameSync(LINKS + '.tmp', LINKS); } catch (e) { console.error('links: ' + e.message); } };
const wanted = new Map();   // type+id -> { type, id, title, year, services }: the titles currently shown as thumbnails
function walkItems(o, fn, depth = 0) {
  if (!o || typeof o !== 'object' || depth > 6) return;
  if (Array.isArray(o)) { for (const x of o) walkItems(x, fn, depth + 1); return; }
  if (o.id && (o.type === 'tv' || o.type === 'movie') && Array.isArray(o.services) && o.title) fn(o);
  for (const k of Object.keys(o)) if (k !== 'youtube' && o[k] && typeof o[k] === 'object') walkItems(o[k], fn, depth + 1);
}
function attachLinks(data) {
  walkItems(data, (it) => {
    const k = it.type + it.id, links = {};
    for (const [svc, name] of Object.entries(LINK_SERVICES)) {
      const names = svc === 'prime' ? [name, ...PRIME_CHANNELS] : [name];   // channels on Prime open in the Prime app
      const have = names.filter(n => it.services.includes(n));
      if (!have.length) continue;
      const e = (linkStore[svc] || {})[k];
      if (e && e.id) for (const n of have) links[n] = e.id;
      else if (!wanted.has(k + svc)) wanted.set(k + svc, { key: k, svc, type: it.type, title: it.title, year: it.year || '' });
    }
    if (Object.keys(links).length) it.links = links;
  });
  return data;
}
function linkTodo(svc, n) {
  const out = [], store = linkStore[svc] || {};
  for (const w of wanted.values()) {
    if (w.svc !== svc) continue;
    const e = store[w.key];
    if (e && (e.id || Date.now() - e.at < 14 * 86400000)) continue;
    out.push({ key: w.key, type: w.type, title: w.title, year: w.year });
    if (out.length >= n) break;
  }
  return out;
}

// ---- Search: is it included in a service you already pay for (or Plex), free, or only for rent/buy? ----
// Each result goes into exactly one group, best first: included in your services, then free (with ads), and only when
// neither applies, the places that rent or sell it. Availability is TMDB's (JustWatch) data for the region.
async function searchTitles(qRaw) {
  const q = String(qRaw || '').trim().slice(0, 100);
  if (q.length < 2) return { q, rows: [] };
  const found = ((await tmdb('/search/multi', { query: q, language: LANG, include_adult: 'false' })).results || [])
    .filter(x => x.media_type === 'movie' || x.media_type === 'tv').slice(0, 14);
  const short = (n) => (typeof SHORT === 'object' && SHORT[n]) || n;
  const items = await Promise.all(found.map(async x => {
    const type = x.media_type;
    let mine = [], free = [], buy = [];
    try {
      const reg = ((await tmdb('/' + type + '/' + x.id + '/watch/providers')).results || {})[REGION];
      if (reg) {
        mine = (reg.flatrate || []).filter(p => MY_NAME_BY_ID[p.provider_id]).map(p => MY_NAME_BY_ID[p.provider_id]);
        free = [...(reg.free || []), ...(reg.ads || [])].map(p => p.provider_name);
        buy = [...(reg.rent || []), ...(reg.buy || [])].map(p => p.provider_name);
      }
    } catch { /* no availability data */ }
    if (plexHas(type, x.id)) mine.push('Plex');
    free = [...new Set(free)]; buy = [...new Set(buy)];
    const it = shape(x, type, mine);
    it.free = free; it.buy = buy.slice(0, 8);
    if (mine.length) { it.tier = 0; it.avail = 'Included: ' + mine.map(short).join(', '); }
    else if (free.length) { it.tier = 1; it.avail = 'Free to watch: ' + free.slice(0, 3).join(', '); }
    else if (buy.length) { it.tier = 2; it.avail = 'Not included. Rent or buy: ' + buy.slice(0, 4).join(', '); }
    else { it.tier = 2; it.avail = 'Not available to stream or buy here'; }
    return it;
  }));
  const groups = [
    { id: 'search-included', title: 'Included in your services', note: 'Nothing extra to pay', tier: 0 },
    { id: 'search-free', title: 'Free to watch', note: 'Free with ads, no subscription needed', tier: 1 },
    { id: 'search-buy', title: 'Not on your services', note: 'Rent or buy options (prices are not shown)', tier: 2 },
  ];
  const rows = groups.map(g => ({ id: g.id, title: g.title, note: g.note, items: items.filter(i => i.tier === g.tier) })).filter(r => r.items.length);
  await decorateRows(rows);
  return { q, rows };
}

// ---- YouTube: kept apart from the streaming services (its own file, its own view on the TV).
const YT = path.join(DATA, 'youtube.json');
const loadYt = () => { try { const o = JSON.parse(fs.readFileSync(YT, 'utf8')); return { history: o.history || [], recs: o.recs || [], later: o.later || [] }; } catch { return { history: [], recs: [], later: [] }; } };
function storeYt(body) {
  const clean = (a, n) => (Array.isArray(a) ? a : []).filter(x => x && /^[\w-]{11}$/.test(String(x.id || '')) && String(x.title || '').trim() && !/^(watch|shorts?|play all|shuffle( play)?|watch later)$/i.test(String(x.title).trim())).slice(0, n)
    .map(x => ({ id: x.id, title: String(x.title || '').slice(0, 160), channel: String(x.channel || '').slice(0, 80), dur: String(x.dur || '').slice(0, 12) }));
  const out = loadYt();
  if (Array.isArray(body.history) && body.history.length) out.history = clean(body.history, 60);
  if (Array.isArray(body.recs) && body.recs.length) out.recs = clean(body.recs, 40);
  if (Array.isArray(body.later) && body.later.length) out.later = clean(body.later, 40);
  fs.writeFileSync(YT + '.tmp', JSON.stringify(out)); fs.renameSync(YT + '.tmp', YT);
  return { history: out.history.length, recs: out.recs.length, later: out.later.length };
}
function youtubeRows() {
  const { history, recs, later } = loadYt();
  const seen = new Set([...history, ...later].map(v => v.id));
  const item = (v) => ({ id: v.id, title: v.title, channel: v.channel, dur: v.dur || '', thumb: 'https://i.ytimg.com/vi/' + v.id + '/mqdefault.jpg' });
  const rows = [];
  if (later.length) rows.push({ id: 'yt-later', title: 'Your YouTube Watch later', note: 'Saved on YouTube', items: later.map(item) });
  if (history.length) rows.push({ id: 'yt-history', title: 'Recently watched on YouTube', items: history.map(item) });
  // home-page ad slots come through as a bare "Watch" tile with no channel and no length, so they never reach the TV
  const adLike = (v) => /^(watch|shorts?|play all|sponsored|ad)$/i.test(String(v.title || '').trim()) || (!v.channel && !v.dur);
  const sug = recs.filter(v => !seen.has(v.id) && !adLike(v));
  if (sug.length) rows.push({ id: 'yt-recs', title: 'Suggested on YouTube', note: 'From your YouTube home page', items: sug.map(item) });
  return rows;
}

// ---- Saved lists, as sent to /api/lists.
// Each becomes a row on Home. Titles are matched to TMDB once and remembered.
const LISTS = path.join(DATA, 'lists.json');
const LIST_NAMES = { netflix: 'Your Netflix list', prime: 'Your Prime Video watchlist', stan: 'Your Stan list', disney: 'Your Disney+ watchlist', plex: 'Your Plex watchlist' };
const LIST_OWN = { netflix: 'Netflix', prime: 'Amazon Prime Video', stan: 'Stan', disney: 'Disney Plus', binge: 'Binge', plex: null };   // the service each list belongs to (Plex's watchlist is not the Plex library, so no forced badge)
let listStore = {};
try { listStore = JSON.parse(fs.readFileSync(LISTS, 'utf8')) || {}; } catch { listStore = {}; }
let listRowsCache = { sig: '', at: 0, rows: [] };
async function resolveListItem(it) {
  try {
    const q = it.title.trim();
    const c = ((await tmdb('/search/multi', { query: q, language: LANG })).results || []).filter(x => x.media_type === 'tv' || x.media_type === 'movie');
    if (!c.length) return null;
    const same = (x) => String(x.title || x.name || '').trim().toLowerCase() === q.toLowerCase();
    let pool = c.filter(same).length ? c.filter(same) : c;
    const yr = (x) => String(x.release_date || x.first_air_date || '').slice(0, 4);
    const byYear = it.year ? pool.filter(x => yr(x) === String(it.year)) : [];   // a year (Plex gives one) pins down remakes
    if (byYear.length) pool = byYear;
    const hit = (it.tv && pool.find(x => x.media_type === 'tv')) || (it.movie && pool.find(x => x.media_type === 'movie')) || pool[0];
    return { id: hit.id, type: hit.media_type };
  } catch (e) { console.error('list match: ' + e.message); return null; }
}
async function storeList(svc, raw) {
  if (!LIST_NAMES[svc]) throw new Error('unknown list');
  const items = (Array.isArray(raw) ? raw : []).filter(x => x && String(x.title || '').trim()).slice(0, 60)
    .map(x => ({ title: String(x.title).trim().slice(0, 160), tv: x.tv === true, movie: x.movie === true, year: String(x.year || '').slice(0, 4), ref: String(x.ref || '').slice(0, 40) }));
  if (!items.length) return { saved: 0 };   // never replace a list with an empty read
  const known = new Map((listStore[svc] || []).filter(p => p.id).map(p => [p.title.toLowerCase() + '|' + (p.tv ? 1 : 0), p]));
  const out = [];
  const before = new Map((listStore[svc] || []).map(p => [p.title.toLowerCase() + '|' + (p.tv ? 1 : 0), p.addedAt || 0]));
  for (const it of items) {
    const k0 = it.title.toLowerCase() + '|' + (it.tv ? 1 : 0);
    const addedAt = before.has(k0) ? before.get(k0) : before.size ? Date.now() : 0;   // 0 = was there at the first read
    const old = known.get(it.title.toLowerCase() + '|' + (it.tv ? 1 : 0));
    const m = old ? { id: old.id, type: old.type } : await resolveListItem(it);
    out.push({ ...it, id: m ? m.id : null, type: m ? m.type : null, addedAt });
  }
  listStore[svc] = out;
  fs.writeFileSync(LISTS + '.tmp', JSON.stringify(listStore)); fs.renameSync(LISTS + '.tmp', LISTS);
  // the service's own title ids (Netflix, Stan, Disney+) make the Open button go straight to the title
  let linked = 0;
  if (LINK_ID[svc] && svc !== 'prime') {
    linkStore[svc] = linkStore[svc] || {};
    for (const it of out) {
      if (!it.id || !LINK_ID[svc].test(it.ref)) continue;
      const k = it.type + it.id;
      if (Object.keys(linkStore[svc]).some(k2 => k2 !== k && linkStore[svc][k2] && linkStore[svc][k2].id === it.ref)) continue;
      if (!linkStore[svc][k] || !linkStore[svc][k].id) { linkStore[svc][k] = { id: it.ref, at: Date.now() }; linked++; }
    }
    if (linked) saveLinks();
  }
  listRowsCache.sig = '';
  return { saved: out.length, matched: out.filter(x => x.id).length, linked };
}
async function listRows() {
  const sig = JSON.stringify(listStore);
  if (listRowsCache.sig === sig && Date.now() - listRowsCache.at < 6 * 3600 * 1000) return listRowsCache.rows;
  const rows = [];
  for (const svc of Object.keys(LIST_NAMES)) {
    const seen = new Set(), its = (listStore[svc] || []).filter(i => i.id && !seen.has(i.type + i.id) && seen.add(i.type + i.id)).slice(0, 40);
    const items = (await Promise.all(its.map(async i => {
      try {
        const x = await tmdb('/' + i.type + '/' + i.id, { language: LANG });
        let sv = await servicesFor(i.type, i.id);
        const own = LIST_OWN[svc];
        if (own && !sv.includes(own)) sv = [own, ...sv];
        return shape(x, i.type, sv);
      } catch (e) { console.error('list item: ' + e.message); return null; }
    }))).filter(Boolean);
    if (items.length) rows.push({ id: 'list-' + svc, title: LIST_NAMES[svc], note: 'Saved on ' + (SHORT[LIST_OWN[svc]] || LIST_OWN[svc] || 'Plex'), items });
  }
  await decorateRows(rows);
  listRowsCache = { sig, at: Date.now(), rows };
  return rows;
}

// ---- jobs: the TV reports leaving a streaming app, so an outside history source can ask what has changed ----
// POST /api/exited {service}   queue two scans for that service: ~1 min later (history has synced) and ~6 min later
//                              (slow sites such as Prime). Repeat exits of the same service just move the times.
// GET  /api/work?wait=25       long poll: returns {services:[...]} for scans that are due now, holding
//                              the request open up to `wait` seconds until one is. Every call is also a heartbeat.
// GET  /api/status             what is queued, and when work was last asked for.
const JOBS = path.join(DATA, 'jobs.json');
const SERVICES = ['netflix', 'prime', 'stan', 'binge', 'disney', 'plex', 'youtube'];   // only plex is read by this server
const FIRST_SCAN_MS = 60 * 1000, SECOND_SCAN_MS = 6 * 60 * 1000, JOB_TTL_MS = 24 * 3600 * 1000;
let jobs = {};   // service -> [due times, epoch ms]
try { jobs = JSON.parse(fs.readFileSync(JOBS, 'utf8')) || {}; } catch { jobs = {}; }
let workerSeen = 0;
const waiters = new Set();
const saveJobs = () => { try { fs.writeFileSync(JOBS + '.tmp', JSON.stringify(jobs)); fs.renameSync(JOBS + '.tmp', JOBS); } catch (e) { console.error('saveJobs: ' + e.message); } };

const lastExit = {};   // service -> { at, from }: every exit report received, for diagnosing a missed one (in memory)
function queueExit(service, from) {
  if (!SERVICES.includes(service)) return false;
  const now = Date.now();
  lastExit[service] = { at: now, from: from || '' };
  jobs[service] = [now + FIRST_SCAN_MS, now + SECOND_SCAN_MS];
  saveJobs();
  console.log('exit reported: ' + service + ' (scans in 1 and 6 min)');
  return true;
}

// take the services whose next scan is due (dropping expired ones); each claim consumes one scan time
function claimDue() {
  const now = Date.now(), out = [];
  for (const s of Object.keys(jobs)) {
    jobs[s] = (jobs[s] || []).filter(t => now - t < JOB_TTL_MS);
    if (jobs[s].length && jobs[s][0] <= now) { out.push(s); jobs[s].shift(); }
    if (!jobs[s].length) delete jobs[s];
  }
  if (out.length) saveJobs();
  return out;
}
const nextDueIn = () => { const ts = Object.values(jobs).map(a => a[0]).filter(Boolean); return ts.length ? Math.max(0, Math.min(...ts) - Date.now()) : Infinity; };

async function longPoll(waitSec) {
  workerSeen = Date.now();
  const deadline = Date.now() + Math.min(Math.max(waitSec, 0), 55) * 1000;
  for (;;) {
    const due = claimDue();
    if (due.length) return due;
    const left = deadline - Date.now();
    if (left <= 0) return [];
    await new Promise(r => setTimeout(r, Math.min(left, Math.max(500, Math.min(nextDueIn() + 50, 5000)))));
  }
}

const readBody = (req) => new Promise((resolve, reject) => {
  let s = '';
  req.on('data', c => { s += c; if (s.length > 300000) { reject(new Error('Body too large')); req.destroy(); } });
  req.on('end', () => resolve(s));
  req.on('error', reject);
});

const TYPES = { '.html': 'text/html; charset=utf-8', '.css': 'text/css', '.js': 'text/javascript', '.json': 'application/json' };
http.createServer(async (req, res) => {
  try {
    const u = new URL(req.url, 'http://x');
    if (u.pathname === '/api/resolve' && req.method === 'POST') {
      let items = [];
      try { items = JSON.parse(await readBody(req)).items; } catch { items = []; }
      const data = await resolveTitles(items);
      res.writeHead(200, { 'content-type': 'application/json', 'cache-control': 'no-store' });
      return res.end(JSON.stringify(data));
    }
    if (u.pathname === '/api/home') {
      let hist = [], picks = null;
      if (req.method === 'POST') { try { const b = JSON.parse(await readBody(req)); hist = b.history; picks = b.picks || null; } catch { hist = []; } }
      storeHistory(hist);
      const { trending, ...data } = await home(hist, picks);   // a copy: the shared rows are cached and must not change
      data.feed = loadFeed();
      data.youtube = { rows: youtubeRows() };   // never mixed into the streaming rows
      data.plex = { rows: plexRowsCache.rows };
      let saved = [];
      try { saved = await listRows(); } catch (e) { console.error('lists: ' + e.message); }
      const hidden = hiddenKeys();
      const mineNow = new Set(data.rows.filter(r => r.id === 'upnext' || r.id === 'episodes' || r.id === 'newseason').flatMap(r => r.items.map(i => i.type + i.id)));
      const extra = [plexPickRow(), myListRow(saved, mineNow), ...tasteRows(hist)].filter(Boolean);
      data.rows = arrange(unhidden([...data.rows, ...extra], hidden));
      data.hidden = [...hidden];
      data.browse = { rows: [...saved, ...unhidden(trending, hidden)] };
      await decorateRows([...data.rows, ...data.browse.rows]);   // genres and lengths for the Find page (cached)   // the side menu's Services page: each list and each service on its own
      attachLinks(data);
      res.writeHead(200, { 'content-type': 'application/json', 'cache-control': 'no-store' });
      return res.end(JSON.stringify(data));
    }
    if (u.pathname === '/api/trailer') {
      const type = u.searchParams.get('type'), id = Number(u.searchParams.get('id'));
      if ((type !== 'tv' && type !== 'movie') || !Number.isInteger(id) || id <= 0) { res.writeHead(400); return res.end('bad title'); }
      const out = await trailerFor(type, id);
      res.writeHead(200, { 'content-type': 'application/json' });
      return res.end(JSON.stringify(out));
    }
    if (u.pathname === '/api/hide' && req.method === 'POST') {
      let out; try { out = setHidden(JSON.parse(await readBody(req))); } catch (e) { res.writeHead(400); return res.end(e.message); }
      res.writeHead(200, { 'content-type': 'application/json' });
      return res.end(JSON.stringify(out));
    }
    if (u.pathname === '/api/lists' && req.method === 'POST') {
      let b = {}; try { b = JSON.parse(await readBody(req)); } catch { b = {}; }
      let out; try { out = await storeList(String(b.service || ''), b.items); } catch (e) { res.writeHead(400); return res.end(e.message); }
      res.writeHead(200, { 'content-type': 'application/json' });
      return res.end(JSON.stringify(out));
    }
    if (u.pathname === '/api/links/todo' && req.method === 'GET') {
      const svc = String(u.searchParams.get('service') || '');
      res.writeHead(200, { 'content-type': 'application/json', 'cache-control': 'no-store' });
      return res.end(JSON.stringify({ items: LINK_SERVICES[svc] ? linkTodo(svc, Math.min(10, Number(u.searchParams.get('n')) || 4)) : [] }));
    }
    if (u.pathname === '/api/links' && req.method === 'POST') {
      let b = {}; try { b = JSON.parse(await readBody(req)); } catch { b = {}; }
      const svc = String(b.service || '');
      if (!LINK_SERVICES[svc]) { res.writeHead(400); return res.end('unknown service'); }
      linkStore[svc] = linkStore[svc] || {};
      let n = 0;
      for (const r of Array.isArray(b.results) ? b.results : []) {
        if (!r || typeof r.key !== 'string' || !/^(tv|movie)\d+$/.test(r.key)) continue;
        let id = r.id && LINK_ID[svc].test(String(r.id)) ? String(r.id) : null;
        // one service page is one title: if another title already holds this id (a remake, a sequel whose name reduces to
        // the same words), the later match is a lookalike, so it stays unlinked rather than opening the wrong title
        if (id && Object.keys(linkStore[svc]).some(k2 => k2 !== r.key && linkStore[svc][k2] && linkStore[svc][k2].id === id)) id = null;
        linkStore[svc][r.key] = { id, at: Date.now() }; n++;
      }
      if (n) saveLinks();
      if (b.debug) console.log('links debug: ' + JSON.stringify(b.debug).slice(0, 600));
      res.writeHead(200, { 'content-type': 'application/json' });
      return res.end(JSON.stringify({ saved: n, linked: Object.values(linkStore[svc]).filter(e => e.id).length, tried: Object.keys(linkStore[svc]).length }));
    }
    if (u.pathname === '/api/exited' && req.method === 'POST') {
      let b = {};
      try { b = JSON.parse(await readBody(req)); } catch { b = {}; }
      const ok = queueExit(String(b.service || '').toLowerCase(), String(b.from || '').slice(0, 20));
      res.writeHead(ok ? 200 : 400, { 'content-type': 'application/json' });
      return res.end(JSON.stringify({ queued: ok }));
    }
    if (u.pathname === '/api/work' && req.method === 'GET') {
      let services = await longPoll(Number(u.searchParams.get('wait')) || 0);
      if (services.includes('plex')) { plexScan(); services = services.map(s => s === 'plex' ? 'plexlist' : s); }
      res.writeHead(200, { 'content-type': 'application/json', 'cache-control': 'no-store' });
      return res.end(JSON.stringify({ services }));
    }
    if (u.pathname === '/api/status' && req.method === 'GET') {
      res.writeHead(200, { 'content-type': 'application/json', 'cache-control': 'no-store' });
      return res.end(JSON.stringify({ workerLastSeenSecondsAgo: workerSeen ? Math.round((Date.now() - workerSeen) / 1000) : null, queued: jobs, plex: { collections: plexRowsCache.rows.length, library: plexLib.movie.size + plexLib.tv.size, secondsAgo: plexLast.at ? Math.round((Date.now() - plexLast.at) / 1000) : null, read: plexLast.read, error: plexLast.error }, lastExit: Object.fromEntries(Object.entries(lastExit).map(([k, v]) => [k, { secondsAgo: Math.round((Date.now() - v.at) / 1000), from: v.from }])) }));
    }
    if (u.pathname === '/api/search' && req.method === 'GET') {
      const out = attachLinks(await searchTitles(u.searchParams.get('q')));
      res.writeHead(200, { 'content-type': 'application/json', 'cache-control': 'no-store' });
      return res.end(JSON.stringify(out));
    }
    if (u.pathname === '/api/youtube') {
      if (req.method === 'POST') {
        let b = {}; try { b = JSON.parse(await readBody(req)); } catch { b = {}; }
        res.writeHead(200, { 'content-type': 'application/json' });
        return res.end(JSON.stringify(storeYt(b)));
      }
      res.writeHead(200, { 'content-type': 'application/json', 'cache-control': 'no-store' });
      return res.end(JSON.stringify(loadYt()));
    }
    if (u.pathname === '/api/ingest' && req.method === 'POST') {
      let b = {};
      try { b = JSON.parse(await readBody(req)); } catch { b = {}; }
      const out = await ingest(String(b.source || 'pc').slice(0, 20), b.items);
      // clean-up: `drop` lists TMDB ids to remove from this source's entries (for a wrong match that was stored earlier)
      if (Array.isArray(b.drop) && b.drop.length) {
        const ids = new Set(b.drop.map(Number)), src = String(b.source || 'pc').slice(0, 20);
        const kept = loadFeed().filter(e => !(e.src === src && ids.has(e.id)));
        fs.writeFileSync(FEED + '.tmp', JSON.stringify(kept)); fs.renameSync(FEED + '.tmp', FEED);
        out.total = kept.length;
      }
      res.writeHead(200, { 'content-type': 'application/json', 'cache-control': 'no-store' });
      return res.end(JSON.stringify(out));
    }
    if (u.pathname === '/api/history' && req.method === 'GET') {
      res.writeHead(200, { 'content-type': 'application/json', 'cache-control': 'no-store' });
      return res.end(JSON.stringify({ history: loadStored() }));
    }
    const file = u.pathname === '/' ? 'index.html' : u.pathname.replace(/^\/+/, '');
    const full = path.join(DIR, 'public', file);
    if (!full.startsWith(path.join(DIR, 'public')) || !fs.existsSync(full) || fs.statSync(full).isDirectory()) {
      res.writeHead(404); return res.end('Not found');
    }
    res.writeHead(200, { 'content-type': TYPES[path.extname(full)] || 'application/octet-stream' });
    fs.createReadStream(full).pipe(res);
  } catch (e) {
    console.error(e);
    res.writeHead(500, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ error: String(e.message || e) }));
  }
}).listen(PORT, '0.0.0.0', () => console.log("What's On running on http://0.0.0.0:" + PORT));
