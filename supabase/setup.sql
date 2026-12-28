-- Marquee: database setup. Paste into Supabase > SQL Editor > New query, then Run.
-- Safe to run again: it only creates what's missing.

create table if not exists public.settings (
  user_id uuid primary key default auth.uid() references auth.users on delete cascade,
  tmdb_key text default '',
  data jsonb not null default '{}'::jsonb,
  updated_at timestamptz not null default now()
);

create table if not exists public.profiles (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null default auth.uid() references auth.users on delete cascade,
  name text not null,
  color text not null default '#e5383b',
  position int not null default 0,
  -- subtitles, backup player, auto-skip choices
  prefs jsonb not null default '{"subs":{"lang":"eng","size":"1","color":"#ffffff","bg":"soft"},"hand":"auto","autoSkip":{"intro":false,"recap":true,"credits":false}}'::jsonb,
  -- optional Stremio link: {"authKey": "...", "email": "...", "sync": true, "lastImport": "..."}
  stremio jsonb,
  created_at timestamptz not null default now()
);

create table if not exists public.addons (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null default auth.uid() references auth.users on delete cascade,
  profile_id uuid not null references public.profiles on delete cascade,
  transport_url text not null,
  manifest jsonb not null,
  position int not null default 0,
  unique (profile_id, transport_url)
);

-- Library and watch progress. item_id is an IMDb id (tt...) or another add-on id.
create table if not exists public.library (
  user_id uuid not null default auth.uid() references auth.users on delete cascade,
  profile_id uuid not null references public.profiles on delete cascade,
  item_id text not null,
  type text not null,
  name text not null default '',
  poster text default '',
  background text default '',
  in_library boolean not null default false,
  video_id text,
  position_ms bigint not null default 0,
  duration_ms bigint not null default 0,
  watched text[] not null default '{}',
  last_watched timestamptz,
  updated_at timestamptz not null default now(),
  primary key (profile_id, item_id)
);

-- Home screen rows, in order. kind: continue | trending | service | tmdb_list | catalog | mylist
-- config examples: {"provider":8} | {"listId":"8291"} | {"addon":"https://.../manifest.json","type":"movie","id":"top"} | {"items":[...]}
create table if not exists public.home_rows (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null default auth.uid() references auth.users on delete cascade,
  profile_id uuid not null references public.profiles on delete cascade,
  kind text not null,
  title text not null,
  config jsonb not null default '{}'::jsonb,
  position int not null default 0,
  enabled boolean not null default true,
  updated_at timestamptz not null default now()
);

create index if not exists library_recent on public.library (profile_id, last_watched desc);
create index if not exists rows_order on public.home_rows (profile_id, position);

-- Security: every row belongs to the signed-in user, and nobody else can read or change it.
do $$
declare t text;
begin
  foreach t in array array['settings','profiles','addons','library','home_rows'] loop
    execute format('alter table public.%I enable row level security', t);
    execute format('drop policy if exists own_rows on public.%I', t);
    execute format('create policy own_rows on public.%I for all to authenticated using (user_id = auth.uid()) with check (user_id = auth.uid())', t);
  end loop;
end $$;

-- Live updates: changes made on the website reach the TV within seconds.
do $$
declare t text;
begin
  foreach t in array array['settings','profiles','addons','home_rows'] loop
    if not exists (select 1 from pg_publication_tables where pubname = 'supabase_realtime' and schemaname = 'public' and tablename = t) then
      execute format('alter publication supabase_realtime add table public.%I', t);
    end if;
  end loop;
end $$;

-- Let signed-in users reach the tables (row level security above still limits them to their own rows).
grant usage on schema public to authenticated;
grant select, insert, update, delete on public.settings, public.profiles, public.addons, public.library, public.home_rows to authenticated;

-- Keep the free project awake: the "Keep Supabase awake" GitHub job calls this every day.
-- It reads a table inside the database (that counts as activity) and only ever answers
-- 'awake', so the public key still can't see anyone's data. Don't give the anon role
-- access to the tables themselves, even if Supabase suggests it.
create or replace function public.keepalive()
returns text
language plpgsql
security definer
set search_path = public
as $$
begin
  perform 1 from public.settings limit 1;
  return 'awake';
end;
$$;
revoke all on function public.keepalive() from public;
grant execute on function public.keepalive() to anon;
