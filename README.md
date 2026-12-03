# Marquee

Your own TV streaming app, with a website to manage it from your phone or laptop.

- **TV app (Android TV, native):** fast poster rows, Apple TV-style home screen, your library and progress,
  built-in player (DTS and TrueHD audio converted, styled subtitles), automatic intro, recap and credits
  skipping from TheIntroDB, a codec check that sends files your TV can't decode to Just Player or VLC.
- **Website (docs/index.html):** home screen rows, Letterboxd, IMDb and TMDB lists, streaming-service rows,
  add-ons, subtitles, skipping, profiles, Stremio import. Changes reach the TV within seconds.
- **Server:** your free Supabase project stores everything, so nothing lives only on the TV.

## 1. Supabase (once)

1. supabase.com > New project (Canada Central, Free plan).
2. Authentication > Sign In / Providers > Email: turn off "Confirm email".
3. SQL Editor > New query: paste all of `supabase/setup.sql`, click Run.
4. Project Settings > API: copy the Project URL and the anon public key.

## 2. Put your two values in

Replace `PASTE_PROJECT_URL` and `PASTE_ANON_KEY` in both:
- `docs/index.html` (near the bottom, "Put your Supabase details here")
- `app/src/main/java/com/janparma/marquee/Config.kt`

## 3. GitHub: website and APK

1. github.com > New repository `marquee`. It must be **Public** for free GitHub Pages
   (your data stays private in Supabase; only the app code is visible).
2. Upload everything in this folder, including the hidden `.github` folder.
3. Settings > Pages: Source "Deploy from a branch", branch `main`, folder `/docs`. Save.
   Your website appears at `https://YOUR-NAME.github.io/marquee/` in a minute or two.
4. Actions tab: "Build Marquee APK" runs by itself (5 to 8 minutes). Download "Marquee-apk"
   from the finished run and unzip it.

## 4. TV

1. Settings > Device Preferences > Security & restrictions > Unknown sources: allow your file manager or Downloader.
2. Install the APK from a USB stick, or with the free Downloader app.
3. Open Marquee, sign in with the same email and password as the website.
4. Settings: install Just Player and VLC (one tap each).

## Notes

- Streaming-service, trending and TMDB list rows need a free TMDB API key (website > Settings).
- Letterboxd and IMDb lists come in through a list add-on (Stremboxd, Multiboxd or MatchLetter):
  website > Home rows > Add a row > "Letterboxd or IMDb list" explains the two steps.
- Torrent links aren't played directly; use a debrid add-on.
