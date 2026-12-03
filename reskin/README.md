# Marquee web app (Stremio reskin)

`docs/app/` is Stremio's open-source web app (github.com/Stremio/stremio-web, GPL-2.0, commit 4c4eae7)
built with `marquee-skin.patch` applied and the Marquee icons in this folder replacing
`assets/images/stremio_symbol.png`, `logo.png` and the app icons. The full source is upstream plus this patch.

New files: `marqueeSubs.ts` and `streamQuality.ts` go in `src/common/`, `MarqueeStyle.tsx` in `src/routes/Player/SubtitlesMenu/`.
Extra subtitle settings (font, outline thickness, background presets) and stream quality badges are in the patch;
and `stremio-video-subtitles.patch` applies to `node_modules/@stremio/stremio-video` (0.3.0).
