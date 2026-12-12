-- Watcher: remembers the last thing it saw for each app so it only reports changes.
create table if not exists public.studio_watch (
  app_id text primary key references public.studio_apps(id) on delete cascade,
  last_commit text default '',
  last_run text default '',
  live_status int,
  preview_status int,
  checked_at timestamptz default now()
);
alter table public.studio_watch enable row level security;

-- Private connector key, readable only by the hub function (service role).
create table if not exists public.studio_config (k text primary key, v text not null);
alter table public.studio_config enable row level security;
