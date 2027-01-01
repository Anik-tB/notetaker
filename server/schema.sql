-- NoteTaker Self-Hosted PostgreSQL Schema (PostgreSQL 14+)
-- Safe to re-run (idempotent).

create schema if not exists auth;

create table if not exists auth.users (
  id         uuid primary key default gen_random_uuid(),
  google_sub text unique not null,
  email      text not null default '',
  name       text not null default '',
  avatar     text not null default '',
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table if not exists auth.refresh_tokens (
  token_hash text primary key,
  user_id    uuid not null references auth.users(id) on delete cascade,
  expires_at timestamptz not null,
  created_at timestamptz not null default now()
);
create index if not exists refresh_tokens_user on auth.refresh_tokens (user_id);

-- Emulates Supabase's auth.uid() and auth.jwt() via per-transaction GUC request.jwt.claims.
create or replace function auth.jwt()
returns jsonb language sql stable as $$
  select coalesce(nullif(current_setting('request.jwt.claims', true), '')::jsonb, '{}'::jsonb);
$$;

create or replace function auth.uid()
returns uuid language sql stable as $$
  select nullif(coalesce(auth.jwt()->>'sub', ''), '')::uuid;
$$;

-- ------------------------------------------------------------------ NoteTaker tables

create table if not exists public.boards (
  code       text primary key check (length(code) between 10 and 32),
  title      text not null default 'Shared notebook',
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table if not exists public.board_pages (
  code       text not null references public.boards(code) on delete cascade,
  key        text not null,
  pos        double precision not null default 0,
  width      real not null default 1240,
  height     real not null default 1754,
  template   text not null default 'BLANK',
  paper      integer not null default -1,
  infinite   boolean not null default false,
  bg         text,
  deleted    boolean not null default false,
  updated_at timestamptz not null default now(),
  primary key (code, key)
);

alter table public.board_pages add column if not exists bg text;
-- The code of the view-only link ("v-…"), null while there is none.
alter table public.boards add column if not exists view_code text unique;

create table if not exists public.board_items (
  code       text not null references public.boards(code) on delete cascade,
  id         text not null,
  page       text not null,
  data       jsonb not null,
  deleted    boolean not null default false,
  updated_at timestamptz not null default now(),
  primary key (code, id)
);

create table if not exists public.board_members (
  code      text not null references public.boards(code) on delete cascade,
  uid       uuid not null,
  name      text,
  avatar    text,
  last_open timestamptz not null default now(),
  primary key (code, uid)
);

create index if not exists board_items_since on public.board_items (code, updated_at);
create index if not exists board_pages_since on public.board_pages (code, updated_at);
create index if not exists board_items_active on public.board_items (code, page) where (not deleted);
create index if not exists board_members_uid on public.board_members (uid, last_open desc);

-- ------------------------------------------------------------------ RPC functions

create or replace function public.nt_touch_member(p_code text)
returns void language sql security definer set search_path = public, auth as $$
  insert into public.board_members (code, uid, name, avatar, last_open)
  select p_code, auth.uid(),
         coalesce(auth.jwt()->'user_metadata'->>'full_name', auth.jwt()->'user_metadata'->>'name', auth.jwt()->>'email'),
         auth.jwt()->'user_metadata'->>'avatar_url', now()
  where auth.uid() is not null and exists (select 1 from public.boards where code = p_code)
  on conflict (code, uid) do update set last_open = now(), name = excluded.name, avatar = excluded.avatar;
$$;

create or replace function public.nt_create_board(p_code text, p_title text)
returns void language plpgsql security definer set search_path = public, auth as $$
begin
  insert into public.boards (code, title) values (p_code, coalesce(nullif(p_title, ''), 'Shared notebook'))
  on conflict (code) do update set title = excluded.title, updated_at = now();
  perform public.nt_touch_member(p_code);
end $$;

create or replace function public.nt_board(p_code text)
returns jsonb language sql stable security definer set search_path = public as $$
  select jsonb_build_object('code', code, 'title', title) from public.boards where code = p_code;
$$;

create or replace function public.nt_join(p_code text)
returns jsonb language plpgsql security definer set search_path = public, auth as $$
declare b jsonb;
begin
  select jsonb_build_object('code', code, 'title', title) into b from public.boards where code = p_code;
  if b is not null then perform public.nt_touch_member(p_code); end if;
  return b;
end $$;

create or replace function public.nt_my_boards()
returns jsonb language sql stable security definer set search_path = public, auth as $$
  select coalesce(jsonb_agg(jsonb_build_object(
      'code', b.code, 'title', b.title, 'updated', b.updated_at, 'opened', m.last_open,
      'pages', (select count(*) from public.board_pages p where p.code = b.code and not p.deleted),
      'people', (select coalesce(jsonb_agg(jsonb_build_object('name', o.name, 'avatar', o.avatar)), '[]'::jsonb)
                 from public.board_members o where o.code = b.code and o.uid <> auth.uid()))
    order by greatest(b.updated_at, m.last_open) desc), '[]'::jsonb)
  from public.board_members m join public.boards b on b.code = m.code
  where m.uid = auth.uid();
$$;

create or replace function public.nt_rename_board(p_code text, p_title text)
returns void language sql security definer set search_path = public as $$
  update public.boards set title = left(coalesce(nullif(trim(p_title), ''), title), 120), updated_at = now() where code = p_code;
$$;

-- The notebook's view-only link: p_on true makes one, false turns it off, null only asks.
create or replace function public.nt_view_link(p_code text, p_on boolean default null)
returns text language plpgsql security definer set search_path = public as $$
declare v text;
begin
  if p_on then
    update public.boards set view_code = 'v-' || left(replace(gen_random_uuid()::text, '-', ''), 24)
    where code = p_code and view_code is null;
  elsif not p_on then
    update public.boards set view_code = null where code = p_code;
  end if;
  select view_code into v from public.boards where code = p_code;
  return v;
end $$;

create or replace function public.nt_leave_board(p_code text)
returns void language sql security definer set search_path = public, auth as $$
  delete from public.board_members where code = p_code and uid = auth.uid();
$$;

create or replace function public.nt_state(p_code text, p_since timestamptz default null)
returns jsonb language sql stable security definer set search_path = public as $$
  select jsonb_build_object(
    'now', now(),
    'title', (select title from public.boards where code = p_code),
    'pages', coalesce((
      select jsonb_agg(jsonb_build_object(
        'key', key, 'pos', pos, 'w', width, 'h', height, 'tpl', template,
        'paper', paper, 'inf', infinite, 'bg', bg, 'del', deleted) order by pos)
      from public.board_pages
      where code = p_code and (case when p_since is null then not deleted else updated_at > p_since end)
    ), '[]'::jsonb),
    'items', coalesce((
      select jsonb_agg(jsonb_build_object('id', id, 'page', page, 'data', data, 'del', deleted))
      from public.board_items
      where code = p_code and (case when p_since is null then not deleted else updated_at > p_since end)
    ), '[]'::jsonb)
  )
  where exists (select 1 from public.boards where code = p_code);
$$;

create or replace function public.nt_apply(p_code text, p_put jsonb default '[]', p_del text[] default '{}')
returns void language plpgsql security definer set search_path = public as $$
declare
  v_put jsonb := coalesce(p_put, '[]'::jsonb);
  v_del text[] := coalesce(p_del, '{}'::text[]);
begin
  if not exists (select 1 from public.boards where code = p_code) then
    raise exception 'unknown board';
  end if;
  if coalesce(array_length(v_del, 1), 0) > 0 then
    update public.board_items set deleted = true, updated_at = now()
    where code = p_code and id = any(v_del)
      and id not in (select r->>'id' from jsonb_array_elements(v_put) r);
  end if;
  insert into public.board_items (code, id, page, data, deleted, updated_at)
  select p_code, r->>'id', r->>'page', r->'data', false, now()
  from jsonb_array_elements(v_put) r
  on conflict (code, id) do update
    set page = excluded.page, data = excluded.data, deleted = false, updated_at = now();
  update public.boards set updated_at = now()
  where code = p_code and (updated_at is null or updated_at < now() - interval '15 seconds');
end $$;

create or replace function public.nt_pages(p_code text, p_put jsonb default '[]', p_del text[] default '{}')
returns void language plpgsql security definer set search_path = public as $$
declare
  v_put jsonb := coalesce(p_put, '[]'::jsonb);
  v_del text[] := coalesce(p_del, '{}'::text[]);
begin
  if not exists (select 1 from public.boards where code = p_code) then
    raise exception 'unknown board';
  end if;
  insert into public.board_pages (code, key, pos, width, height, template, paper, infinite, bg, deleted, updated_at)
  select p_code, r->>'key', (r->>'pos')::double precision, (r->>'w')::real, (r->>'h')::real,
         coalesce(r->>'tpl', 'BLANK'), coalesce((r->>'paper')::integer, -1),
         coalesce((r->>'inf')::boolean, false), nullif(r->>'bg', ''), false, now()
  from jsonb_array_elements(v_put) r
  on conflict (code, key) do update
    set pos = excluded.pos, width = excluded.width,
        height = greatest(public.board_pages.height, excluded.height),
        template = excluded.template, paper = excluded.paper, infinite = excluded.infinite,
        bg = coalesce(excluded.bg, public.board_pages.bg),
        deleted = false, updated_at = now();
  if coalesce(array_length(v_del, 1), 0) > 0 then
    update public.board_pages set deleted = true, updated_at = now() where code = p_code and key = any(v_del);
    update public.board_items set deleted = true, updated_at = now() where code = p_code and page = any(v_del) and not deleted;
  end if;
  update public.boards set updated_at = now() where code = p_code;
end $$;
