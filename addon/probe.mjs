const UA = 'MarqueeCollections/1.0 (https://github.com/jparma-ghub/marquee)';
async function q(label, sparql) {
  const r = await fetch('https://query.wikidata.org/sparql?format=json&query=' + encodeURIComponent(sparql), { headers: { 'User-Agent': UA, Accept: 'application/sparql-results+json' } });
  const j = r.ok ? await r.json() : null;
  console.log('PROBE', label, r.status, j ? j.results.bindings.length : '-', j ? JSON.stringify(j.results.bindings.slice(0, 3)) : (await r.text()).slice(0, 200));
}
// What are Best Picture (Q102427) and Palme d'Or (Q179808) instances/subclasses/parts of?
await q('bp-classes', 'SELECT ?p ?o ?oLabel WHERE { VALUES ?p { wdt:P31 wdt:P279 wdt:P361 wdt:P1027 } wd:Q102427 ?p ?o. SERVICE wikibase:label { bd:serviceParam wikibase:language "en". } }');
await q('bafta-classes', 'SELECT ?p ?o ?oLabel WHERE { VALUES ?p { wdt:P31 wdt:P279 wdt:P361 wdt:P1027 } wd:Q139184 ?p ?o. SERVICE wikibase:label { bd:serviceParam wikibase:language "en". } }');
await q('bp-2026-noms', 'SELECT ?film ?filmLabel ?d WHERE { ?film p:P1411 ?st. ?st ps:P1411 wd:Q102427. OPTIONAL { ?st pq:P585 ?d } FILTER(!BOUND(?d) || YEAR(?d) >= 2025) SERVICE wikibase:label { bd:serviceParam wikibase:language "en". } }');
await q('palme-noms', 'SELECT (COUNT(*) AS ?n) WHERE { ?film p:P1411 ?st. ?st ps:P1411 wd:Q179808. }');
await q('bafta-noms', 'SELECT (COUNT(*) AS ?n) WHERE { ?film p:P1411 ?st. ?st ps:P1411 wd:Q139184. }');
