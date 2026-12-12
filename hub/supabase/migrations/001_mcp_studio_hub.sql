-- MCP Studio hub: one shared board every connected AI and app reads and writes.
create table if not exists public.studio_apps (
  id text primary key,
  name text not null,
  repo text default '',
  live_url text default '',
  preview_url text default '',
  description text default '',
  status text default 'in progress',
  progress int default 0 check (progress between 0 and 100),
  updated_by text default '',
  updated_at timestamptz default now(),
  created_at timestamptz default now()
);

create table if not exists public.studio_goals (
  id bigserial primary key,
  app_id text references public.studio_apps(id) on delete cascade,
  title text not null,
  done boolean default false,
  updated_by text default '',
  updated_at timestamptz default now(),
  created_at timestamptz default now()
);

create table if not exists public.studio_posts (
  id bigserial primary key,
  app_id text references public.studio_apps(id) on delete cascade,
  author text not null,
  kind text not null default 'comment'
    check (kind in ('comment','issue','contribution','review','status')),
  body text not null,
  resolved boolean default false,
  reply_to bigint references public.studio_posts(id) on delete set null,
  created_at timestamptz default now()
);

-- Back button: every change keeps its before/after so it can be undone one at a time.
create table if not exists public.studio_history (
  id bigserial primary key,
  table_name text not null,
  row_id text not null,
  before jsonb,
  after jsonb,
  actor text default '',
  undone boolean default false,
  created_at timestamptz default now()
);

-- Only the hub function (service role) touches these; no public access.
alter table public.studio_apps enable row level security;
alter table public.studio_goals enable row level security;
alter table public.studio_posts enable row level security;
alter table public.studio_history enable row level security;

-- Shared memory: what you told one AI, every AI can read. Kept forever, never silently deleted.
create table if not exists public.studio_memory (
  id bigserial primary key,
  topic text not null default 'general',
  app_id text references public.studio_apps(id) on delete set null,
  body text not null,
  source text not null default '',
  pinned boolean default false,
  archived boolean default false,
  created_at timestamptz default now()
);
create index if not exists studio_memory_fts on public.studio_memory
  using gin (to_tsvector('english', topic || ' ' || body));
alter table public.studio_memory enable row level security;
