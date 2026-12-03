// Marquee: Skip intro / Skip recap / Skip credits, automatic by default with Undo.
import React, { useEffect, useRef, useState } from 'react';
import Icon from '@stremio/stremio-icons/react';
import classNames from 'classnames';
import { Button } from 'stremio/components';
import { Segment, SkipKind, useSkipPrefs } from 'stremio/common/marqueeSkips';
import styles from './MarqueeSkip.less';

const LABEL: Record<SkipKind, string> = { intro: 'intro', recap: 'recap', credits: 'credits' };

type Props = {
    className?: string,
    segments: Segment[],
    time: number | null,
    duration: number | null,
    stremioIntroShown: boolean,
    hidden?: boolean,
    onSeek: (time: number) => void,
};

const MarqueeSkip = ({ className, segments, time, duration, stremioIntroShown, hidden, onSeek }: Props) => {
    const [prefs, setPrefs] = useSkipPrefs();
    const handled = useRef(new Set<string>());
    const [toast, setToast] = useState<{ seg: Segment, back: number } | null>(null);

    useEffect(() => { handled.current = new Set(); setToast(null); }, [segments]);
    useEffect(() => {
        if (!toast) return;
        const t = setTimeout(() => setToast(null), 6000);
        return () => clearTimeout(t);
    }, [toast]);

    const end = (s: Segment) => s.to ?? duration ?? null;
    const id = (s: Segment) => `${s.kind}:${s.from}`;
    const active = time === null ? null : segments.find((s) => {
        const e = end(s);
        return prefs[s.kind] && e !== null && time >= s.from && time < e - 1000 && !handled.current.has(id(s));
    }) ?? null;

    useEffect(() => {
        if (!active || !prefs.auto || time === null) return;
        // Credits with no end time = skip to the end, which Stremio already handles with Next episode.
        if (active.kind === 'credits' && active.to === null) return;
        handled.current.add(id(active));
        setToast({ seg: active, back: time });
        onSeek(end(active)!);
    }, [active, prefs.auto]);

    const skip = () => {
        if (!active) return;
        handled.current.add(id(active));
        onSeek(end(active)!);
    };
    const dismiss = () => { if (active) handled.current.add(id(active)); setToast(null); };
    const undo = () => { if (toast) { onSeek(toast.back); } setToast(null); };

    if (hidden) return null;
    if (toast) {
        return (
            <div className={classNames(className, styles['marquee-skip'])}>
                <div className={styles['note']}>Skipped {LABEL[toast.seg.kind]}</div>
                <Button className={styles['button']} onClick={undo}>
                    <div className={styles['label']}>Undo</div>
                </Button>
                <Button className={styles['button']} onClick={() => { setPrefs({ auto: false }); setToast(null); }}>
                    <div className={styles['label']}>Stop auto-skip</div>
                </Button>
            </div>
        );
    }
    if (!active || prefs.auto && !(active.kind === 'credits' && active.to === null)) return null;
    if (active.kind === 'intro' && stremioIntroShown) return null;
    return (
        <div className={classNames(className, styles['marquee-skip'])}>
            <Button className={styles['button']} onClick={dismiss}>
                <div className={styles['label']}>Watch</div>
            </Button>
            <Button className={styles['button']} onClick={skip}>
                <Icon className={styles['icon']} name={'skip-forward'} />
                <div className={styles['label']}>Skip {LABEL[active.kind]}</div>
            </Button>
        </div>
    );
};

export default MarqueeSkip;
