// Marquee: extra subtitle settings Stremio doesn't have (font and outline thickness).
// Saved on this device and applied by the player when it draws each subtitle line.

export const SUB_FONTS = [
    { value: 'default', label: 'Figtree (default)', css: '' },
    { value: 'arial', label: 'Arial', css: 'Arial, Helvetica, sans-serif' },
    { value: 'helvetica', label: 'Helvetica', css: '\'Helvetica Neue\', Helvetica, Arial, sans-serif' },
    { value: 'verdana', label: 'Verdana', css: 'Verdana, Geneva, sans-serif' },
    { value: 'roboto', label: 'Roboto', css: '\'Roboto\', Arial, sans-serif' },
    { value: 'opensans', label: 'Open Sans', css: '\'Open Sans\', Arial, sans-serif' },
    { value: 'inter', label: 'Inter', css: '\'Inter\', Arial, sans-serif' },
];

export const OUTLINE_WIDTHS = [
    { value: '0', label: 'No outline' },
    { value: '0.08', label: 'Thin' },
    { value: '0.15', label: 'Medium' },
    { value: '0.22', label: 'Thick' },
    { value: '0.3', label: 'Extra thick' },
];

export const BACKGROUND_PRESETS = [
    { value: '#00000000', label: 'None' },
    { value: '#00000059', label: 'Light shade' },
    { value: '#0000008C', label: 'Translucent' },
    { value: '#000000CC', label: 'Dark' },
    { value: '#000000FF', label: 'Solid black' },
];

type MarqueeSubs = { font: string, outline: string };
const KEY = 'marquee.subtitles';

export const getMarqueeSubs = (): MarqueeSubs => {
    try {
        return { font: 'default', outline: '0.15', ...JSON.parse(localStorage.getItem(KEY) || '{}') };
    } catch (e) {
        return { font: 'default', outline: '0.15' };
    }
};

export const fontCss = (value: string) => SUB_FONTS.find((f) => f.value === value)?.css || '';

export const applyMarqueeSubs = () => {
    const s = getMarqueeSubs();
    (window as any).marqueeSubs = { font: fontCss(s.font), outline: s.outline };
    window.dispatchEvent(new Event('marquee-subs'));
};

export const setMarqueeSubs = (patch: Partial<MarqueeSubs>) => {
    const s = { ...getMarqueeSubs(), ...patch };
    try { localStorage.setItem(KEY, JSON.stringify(s)); } catch (e) { /* private mode */ }
    applyMarqueeSubs();
};

applyMarqueeSubs();
