// Marquee: read each stream's quality from its name/description so it can be labelled and sorted.
// Cinema recordings (CAM, TS, telesync, screener) are kept but flagged and moved to the bottom.

const CAM_RE = /(^|[\s.\-_[(])(cam|camrip|hdcam|ts|hdts|telesync|tc|hdtc|telecine|scr|dvdscr|screener|pdvd|predvd)(?=$|[\s.\-_\])])/i;

export type StreamQuality = { tier: number, label: string, cam: boolean };

const textOf = (stream: any) => [stream?.name, stream?.title, stream?.description, stream?.behaviorHints?.filename]
    .filter((x) => typeof x === 'string').join(' ');

export const streamQuality = (stream: any): StreamQuality => {
    const t = textOf(stream);
    const cam = CAM_RE.test(t);
    const tier = /2160p|\b4k\b|uhd/i.test(t) ? 4 : /1440p|\b2k\b/i.test(t) ? 3 : /1080p|\bfhd\b/i.test(t) ? 2 : /720p/i.test(t) ? 1 : /480p|\bsd\b/i.test(t) ? 0.5 : 0;
    const label = cam ? 'CAM · low quality' : tier === 4 ? '4K' : tier === 3 ? '2K' : tier === 2 ? '1080p' : tier === 1 ? '720p' : tier === 0.5 ? 'SD · low quality' : '';
    return { tier, label, cam };
};

// Best picture first; cam copies last. Keeps each add-on's own order within the same quality.
export const sortByQuality = <T>(streams: T[]): T[] => streams
    .map((s, i) => ({ s, i, q: streamQuality(s) }))
    .sort((a, b) => (Number(a.q.cam) - Number(b.q.cam)) || (b.q.tier - a.q.tier) || (a.i - b.i))
    .map((x) => x.s);
