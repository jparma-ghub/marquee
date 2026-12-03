// Marquee: restyle subtitles while watching (font, outline, background), next to Stremio's size and position.
import React, { useState } from 'react';
import classNames from 'classnames';
import Icon from '@stremio/stremio-icons/react';
import { Button } from 'stremio/components';
import { useCore } from 'stremio/core';
import { useProfile } from 'stremio/common';
import { SUB_FONTS, OUTLINE_WIDTHS, BACKGROUND_PRESETS, getMarqueeSubs, setMarqueeSubs } from 'stremio/common/marqueeSubs';
import styles from './Stepper/Stepper.less';

type Option = { value: string, label: string };
type CyclerProps = { className: string, label: string, options: Option[], index: number, disabled?: boolean, onChange: (i: number) => void };

const Cycler = ({ className, label, options, index, disabled, onChange }: CyclerProps) => {
    const canBack = !disabled && index > 0;
    const canNext = !disabled && index < options.length - 1;
    return (
        <div className={classNames(styles['stepper'], className)}>
            <div className={styles['header']}>{label}</div>
            <div className={styles['content']}>
                <Button className={classNames(styles['button'], { 'disabled': !canBack })} title={'Previous'} onClick={() => canBack && onChange(index - 1)}>
                    <Icon className={styles['icon']} name={'chevron-back'} />
                </Button>
                <div className={styles['value']}>{disabled ? '--' : (options[index]?.label ?? 'Custom')}</div>
                <Button className={classNames(styles['button'], { 'disabled': !canNext })} title={'Next'} onClick={() => canNext && onChange(index + 1)}>
                    <Icon className={styles['icon']} name={'chevron-forward'} />
                </Button>
            </div>
        </div>
    );
};

type Props = { className: string, disabled?: boolean };

const MarqueeStyle = ({ className, disabled }: Props) => {
    const core = useCore();
    const profile = useProfile();
    const [mq, setMq] = useState(getMarqueeSubs());
    const update = (patch: { font?: string, outline?: string }) => { setMarqueeSubs(patch); setMq(getMarqueeSubs()); };
    const bgNow = (profile.settings.subtitlesBackgroundColor || '').toUpperCase();
    const bgIndex = BACKGROUND_PRESETS.findIndex((b) => b.value.toUpperCase() === bgNow);
    const setBackground = (i: number) => core.transport.dispatch({
        action: 'Ctx',
        args: { action: 'UpdateSettings', args: { ...profile.settings, subtitlesBackgroundColor: BACKGROUND_PRESETS[i].value } }
    });
    return (
        <React.Fragment>
            <Cycler className={className} label={'Font'} disabled={disabled} options={SUB_FONTS.map((f) => ({ value: f.value, label: f.label.replace(' (default)', '') }))}
                index={Math.max(0, SUB_FONTS.findIndex((f) => f.value === mq.font))} onChange={(i) => update({ font: SUB_FONTS[i].value })} />
            <Cycler className={className} label={'Outline'} disabled={disabled} options={OUTLINE_WIDTHS}
                index={Math.max(0, OUTLINE_WIDTHS.findIndex((o) => o.value === mq.outline))} onChange={(i) => update({ outline: OUTLINE_WIDTHS[i].value })} />
            <Cycler className={className} label={'Background'} disabled={disabled} options={BACKGROUND_PRESETS}
                index={bgIndex < 0 ? 0 : bgIndex} onChange={setBackground} />
        </React.Fragment>
    );
};

export default MarqueeStyle;
