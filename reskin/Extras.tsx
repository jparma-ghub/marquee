// Marquee Extras: cast, videos and production notes in one full-screen panel.
import React, { useEffect, useMemo, useState } from 'react';
import Icon from '@stremio/stremio-icons/react';
import classNames from 'classnames';
import { Button } from 'stremio/components';
import { Target, Person, Clip, FactSection, getCast, getClips, getFacts, getPerson, imdbFor } from 'stremio/common/marqueeExtras';
import styles from './Extras.less';

type Tab = 'cast' | 'videos' | 'facts';
type Props = { target: Target, title?: string, initialTab?: Tab, onClose: () => void };

const useLoad = <T,>(fn: () => Promise<T>, deps: any[]): { data: T | null, error: boolean } => {
    const [state, setState] = useState<{ data: T | null, error: boolean }>({ data: null, error: false });
    useEffect(() => {
        let live = true;
        setState({ data: null, error: false });
        fn().then((data) => live && setState({ data, error: false })).catch(() => live && setState({ data: null, error: true }));
        return () => { live = false; };
    }, deps);
    return state;
};

const Status = ({ error, empty }: { error?: boolean, empty?: string }) => (
    <div className={styles['status']}>{error ? 'Couldn’t load this right now. Try again in a bit.' : empty ?? 'Loading…'}</div>
);

const People = ({ list, onPick }: { list: Person[], onPick: (p: Person) => void }) => (
    <div className={styles['people']}>
        {list.map((p, i) => (
            <Button key={`${p.id}-${i}`} className={styles['person']} onClick={() => onPick(p)}>
                <div className={styles['photo']} style={p.photo ? { backgroundImage: `url(${p.photo})` } : undefined}>
                    {p.photo ? null : <span>{p.name.split(' ').map((w) => w[0]).slice(0, 2).join('')}</span>}
                </div>
                <div className={styles['name']}>{p.name}</div>
                <div className={styles['role']}>{p.role}{p.guest ? ' · Guest' : ''}</div>
            </Button>
        ))}
    </div>
);

const openTitle = async (kind: string, id: number, close: () => void) => {
    try {
        const imdb = await imdbFor(kind, id);
        if (imdb) { close(); window.location.hash = `#/detail/${kind === 'tv' ? 'series' : 'movie'}/${imdb}`; }
    } catch (e) { /* ignore */ }
};

const PersonView = ({ id, onBack, onClose }: { id: number, onBack: () => void, onClose: () => void }) => {
    const { data, error } = useLoad(() => getPerson(id), [id]);
    const [more, setMore] = useState(false);
    return (
        <div className={styles['person-view']}>
            <Button className={styles['back']} onClick={onBack}>
                <Icon className={styles['icon']} name={'chevron-back'} />
                <div>Back to cast</div>
            </Button>
            {!data ? <Status error={error} /> : (
                <>
                    <div className={styles['bio-row']}>
                        {data.photo ? <img className={styles['bio-photo']} src={data.photo} alt={''} /> : null}
                        <div className={styles['bio']}>
                            <h2>{data.name}</h2>
                            <div className={styles['meta']}>{[data.born ? `Born ${data.born}` : null, data.place].filter(Boolean).join(' · ')}</div>
                            {data.bio ? <p className={classNames({ [styles['clamp']]: !more })}>{data.bio}</p> : null}
                            {data.bio.length > 500 ? <Button className={styles['link']} onClick={() => setMore(!more)}>{more ? 'Show less' : 'Read more'}</Button> : null}
                        </div>
                    </div>
                    {data.known.length ? <h3>Known for</h3> : null}
                    <div className={styles['posters']}>
                        {data.known.map((k: any) => (
                            <Button key={`${k.kind}-${k.id}`} className={styles['poster']} title={`Open ${k.title}`} onClick={() => openTitle(k.kind, k.id, onClose)}>
                                <img src={k.poster} alt={''} loading={'lazy'} />
                                <div className={styles['name']}>{k.title}</div>
                                <div className={styles['role']}>{[k.role, k.year].filter(Boolean).join(' · ')}</div>
                            </Button>
                        ))}
                    </div>
                </>
            )}
        </div>
    );
};

const CastTab = ({ target, onClose }: { target: Target, onClose: () => void }) => {
    const { data, error } = useLoad(() => getCast(target), [target.imdb, target.season, target.episode]);
    const [person, setPerson] = useState<number | null>(null);
    if (person !== null) return <PersonView id={person} onBack={() => setPerson(null)} onClose={onClose} />;
    if (!data) return <Status error={error} />;
    if (!data.main.length && !data.episode.length) return <Status empty={'No cast details found for this title.'} />;
    const pick = (p: Person) => setPerson(p.id);
    return (
        <>
            {data.episode.length ? <><h3>In this episode</h3><People list={data.episode} onPick={pick} /></> : null}
            <h3>{target.type === 'series' ? 'Series cast' : 'Cast'}</h3>
            <People list={data.main} onPick={pick} />
            {data.crew.length ? <><h3>Behind the camera</h3><People list={data.crew} onPick={pick} /></> : null}
        </>
    );
};

const VideosTab = ({ target }: { target: Target }) => {
    const { data, error } = useLoad(() => getClips(target), [target.imdb, target.season]);
    const [playing, setPlaying] = useState<Clip | null>(null);
    const groups = useMemo(() => {
        const g: Record<string, Clip[]> = {};
        (data || []).forEach((c) => { (g[c.type] = g[c.type] || []).push(c); });
        return Object.entries(g);
    }, [data]);
    if (!data) return <Status error={error} />;
    if (!data.length) return <Status empty={'No trailers or behind the scenes videos found.'} />;
    const label = (t: string) => t === 'Behind the Scenes' ? 'Behind the scenes' : t === 'Featurette' ? 'Featurettes' : t === 'Bloopers' ? 'Bloopers' : `${t}s`;
    return (
        <>
            {playing ? (
                <div className={styles['player']}>
                    <iframe
                        src={`https://www.youtube-nocookie.com/embed/${playing.key}?autoplay=1&rel=0`}
                        title={playing.name}
                        allow={'autoplay; encrypted-media; picture-in-picture; fullscreen'}
                        allowFullScreen={true}
                    />
                    <div className={styles['now']}>{playing.name}</div>
                </div>
            ) : null}
            {groups.map(([type, clips]) => (
                <div key={type}>
                    <h3>{label(type)}</h3>
                    <div className={styles['clips']}>
                        {clips.map((c) => (
                            <Button key={c.key} className={classNames(styles['clip'], { [styles['active']]: playing?.key === c.key })} onClick={() => { setPlaying(c); document.querySelector(`.${styles['body']}`)?.scrollTo({ top: 0, behavior: 'smooth' }); }}>
                                <div className={styles['thumb']} style={{ backgroundImage: `url(https://i.ytimg.com/vi/${c.key}/mqdefault.jpg)` }}>
                                    <Icon className={styles['play']} name={'play'} />
                                </div>
                                <div className={styles['name']}>{c.name}</div>
                            </Button>
                        ))}
                    </div>
                </div>
            ))}
        </>
    );
};

const FUN = /(originally|initially|first choice|turned down|auditioned|improvis|reportedly|budget|shot in|filmed (in|at|on)|was cast|inspired by|based on|real-life|took \d|days|weeks|months|practical|without|refused|accident|cameo|uncredited|rewrote|record)/i;
const quickFacts = (sections: FactSection[]) => {
    const out: string[] = [];
    sections.filter((s) => !/^(reception|accolades|box office|legacy)/i.test(s.title)).forEach((s) => s.paragraphs.forEach((p) => {
        p.split(/(?<=[.!?])\s+(?=[A-Z"“])/).forEach((sentence) => {
            const t = sentence.trim();
            if (out.length < 10 && t.length > 50 && t.length < 260 && FUN.test(t) && !out.includes(t)) out.push(t);
        });
    }));
    return out;
};

const FactsTab = ({ target }: { target: Target }) => {
    const { data, error } = useLoad(() => getFacts(target), [target.imdb]);
    const [open, setOpen] = useState<Record<number, boolean>>({});
    const quick = useMemo(() => data ? quickFacts(data.sections) : [], [data]);
    if (!data) return <Status error={error} />;
    if (!data.sections.length) return <Status empty={'No production notes found for this title.'} />;
    return (
        <div className={styles['facts']}>
            {quick.length ? (
                <div className={styles['quick']}>
                    <h3>Fun facts</h3>
                    <ul>{quick.map((q, i) => <li key={i}>{q}</li>)}</ul>
                </div>
            ) : null}
            {data.sections.map((s, i) => (
                <div key={i} className={styles['section']}>
                    <h3>{s.title}</h3>
                    {(open[i] ? s.paragraphs : s.paragraphs.slice(0, 1)).map((p, j) => <p key={j}>{p}</p>)}
                    {s.paragraphs.length > 1 ? (
                        <Button className={styles['link']} onClick={() => setOpen({ ...open, [i]: !open[i] })}>{open[i] ? 'Show less' : `Read more (${s.paragraphs.length - 1})`}</Button>
                    ) : null}
                </div>
            ))}
            {data.url ? <a className={styles['source']} href={data.url} target={'_blank'} rel={'noreferrer'}>From Wikipedia. Read the full article</a> : null}
        </div>
    );
};

const Extras = ({ target, title, initialTab = 'cast', onClose }: Props) => {
    const [tab, setTab] = useState<Tab>(initialTab);
    useEffect(() => {
        const onKey = (e: KeyboardEvent) => {
            if (e.key === 'Escape') { e.stopPropagation(); onClose(); return; }
            if (e.key === 'Enter' || e.key === 'Tab') return;
            e.stopPropagation();
        };
        window.addEventListener('keydown', onKey, true);
        return () => window.removeEventListener('keydown', onKey, true);
    }, [onClose]);
    const tabs: [Tab, string][] = [['cast', 'Cast & crew'], ['videos', 'Trailers & videos'], ['facts', 'Behind the scenes']];
    return (
        <div className={styles['overlay']} onMouseDown={(e) => { if (e.target === e.currentTarget) onClose(); }}>
            <div className={styles['panel']}>
                <div className={styles['header']}>
                    <div className={styles['title']}>
                        {title}
                        {target.season && target.episode ? <span className={styles['ep']}>S{target.season} E{target.episode}</span> : null}
                    </div>
                    <div className={styles['tabs']}>
                        {tabs.map(([id, label]) => (
                            <Button key={id} className={classNames(styles['tab'], { [styles['selected']]: tab === id })} onClick={() => setTab(id)}>{label}</Button>
                        ))}
                    </div>
                    <Button className={styles['close']} title={'Close'} onClick={onClose}>
                        <Icon className={styles['icon']} name={'close'} />
                    </Button>
                </div>
                <div className={styles['body']}>
                    {tab === 'cast' ? <CastTab target={target} onClose={onClose} /> : tab === 'videos' ? <VideosTab target={target} /> : <FactsTab target={target} />}
                </div>
            </div>
        </div>
    );
};

export default Extras;
