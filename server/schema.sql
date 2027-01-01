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

-- ------------------------------------------------------------------ Version history
-- Every change keeps what was there before, with the time it was valid ([at, until)). Together with
-- the current rows that gives the notebook exactly as it was at any moment of the last 30 days.

create table if not exists public.item_history (
  code    text not null references public.boards(code) on delete cascade,
  id      text not null,
  page    text not null,
  data    jsonb not null,
  deleted boolean not null,
  at      timestamptz not null,
  until   timestamptz not null
);
create index if not exists item_history_code on public.item_history (code, until);
create index if not exists item_history_until on public.item_history (until);

create table if not exists public.page_history (
  code    text not null references public.boards(code) on delete cascade,
  key     text not null,
  data    jsonb not null,
  deleted boolean not null,
  at      timestamptz not null,
  until   timestamptz not null
);
create index if not exists page_history_code on public.page_history (code, until);
create index if not exists page_history_until on public.page_history (until);

-- When keeping history began: nothing is known about changes before that.
create table if not exists public.history_start (at timestamptz primary key);
insert into public.history_start select now() where not exists (select 1 from public.history_start);

-- When the content last changed (updated_at also moves when the same content is saved again).
-- Null in rows from before the history.
alter table public.board_items add column if not exists changed_at timestamptz;
alter table public.board_items alter column changed_at set default now();
alter table public.board_pages add column if not exists changed_at timestamptz;
alter table public.board_pages alter column changed_at set default now();

create or replace function public.nt_page_json(p public.board_pages)
returns jsonb language sql immutable as $$
  select jsonb_build_object('key', p.key, 'pos', p.pos, 'w', p.width, 'h', p.height, 'tpl', p.template,
    'paper', p.paper, 'inf', p.infinite, 'bg', p.bg, 'del', p.deleted);
$$;

create or replace function public.nt_keep_item()
returns trigger language plpgsql security definer set search_path = public as $$
declare v_from timestamptz := coalesce(old.changed_at, old.updated_at);
begin
  if old.page = new.page and old.data = new.data and old.deleted = new.deleted then
    new.changed_at := v_from;
    return new;
  end if;
  if v_from < now() then
    insert into public.item_history (code, id, page, data, deleted, at, until)
    values (old.code, old.id, old.page, case when old.deleted then '{}'::jsonb else old.data end, old.deleted, v_from, now());
  end if;
  new.changed_at := now();
  return new;
end $$;
create or replace trigger keep_item before update on public.board_items
  for each row execute function public.nt_keep_item();

create or replace function public.nt_keep_page()
returns trigger language plpgsql security definer set search_path = public as $$
declare v_from timestamptz := coalesce(old.changed_at, old.updated_at);
begin
  if public.nt_page_json(old) = public.nt_page_json(new) then
    new.changed_at := v_from;
    return new;
  end if;
  if v_from < now() then
    insert into public.page_history (code, key, data, deleted, at, until)
    values (old.code, old.key, public.nt_page_json(old), old.deleted, v_from, now());
  end if;
  new.changed_at := now();
  return new;
end $$;
create or replace trigger keep_page before update on public.board_pages
  for each row execute function public.nt_keep_page();

create or replace function public.nt_history_from()
returns timestamptz language sql stable security definer set search_path = public as $$
  select greatest((select min(at) from public.history_start), now() - interval '30 days');
$$;

create or replace function public.nt_items_at(p_code text, p_at timestamptz)
returns table (id text, page text, data jsonb) language sql stable security definer set search_path = public as $$
  select i.id, i.page, i.data from public.board_items i
  where i.code = p_code and not i.deleted and coalesce(i.changed_at, i.updated_at) <= p_at
  union all
  select h.id, h.page, h.data from public.item_history h
  where h.code = p_code and not h.deleted and h.at <= p_at and h.until > p_at;
$$;

create or replace function public.nt_pages_at(p_code text, p_at timestamptz)
returns table (key text, data jsonb) language sql stable security definer set search_path = public as $$
  select p.key, public.nt_page_json(p) from public.board_pages p
  where p.code = p_code and not p.deleted and coalesce(p.changed_at, p.updated_at) <= p_at
  union all
  select h.key, h.data from public.page_history h
  where h.code = p_code and not h.deleted and h.at <= p_at and h.until > p_at;
$$;

-- The moments worth going back to, newest first: the end of every 5 minutes with changes, and the
-- moment right before a lot was removed at once.
create or replace function public.nt_versions(p_code text)
returns jsonb language sql stable security definer set search_path = public as $$
  with start as (select public.nt_history_from() as at),
  event as (
    select coalesce(changed_at, updated_at) as t, 1 as n, deleted::int as gone, deleted::int as weight from public.board_items where code = p_code
    union all select at, 1, deleted::int, deleted::int from public.item_history where code = p_code
    union all select coalesce(changed_at, updated_at), 0, 0, deleted::int * 10 from public.board_pages where code = p_code
    union all select at, 0, 0, deleted::int * 10 from public.page_history where code = p_code
  ),
  moment as (
    select greatest(t, s.at) as t, sum(n) filter (where t > s.at) as n, sum(gone) filter (where t > s.at) as gone,
           coalesce(sum(weight) filter (where t > s.at), 0) as weight
    from event, start s group by 1
  ),
  marked as (
    select *, (weight >= 10 or date_bin('5 minutes', t, 'epoch') is distinct from lag(date_bin('5 minutes', t, 'epoch')) over (order by t))::int as first
    from moment
  ),
  grouped as (select *, sum(first) over (order by t) as g from marked),
  version as (
    select max(t) as at, coalesce(sum(n), 0) as changes, coalesce(sum(gone), 0) as removed
    from grouped group by g order by 1 desc limit 500
  )
  select coalesce(jsonb_agg(jsonb_build_object('at', at, 'changes', changes, 'removed', removed) order by at desc), '[]'::jsonb) from version;
$$;

-- The notebook as it was at p_at, in the form of nt_state.
create or replace function public.nt_version(p_code text, p_at timestamptz)
returns jsonb language sql stable security definer set search_path = public as $$
  select jsonb_build_object(
    'pages', coalesce((select jsonb_agg(data order by (data->>'pos')::double precision) from public.nt_pages_at(p_code, p_at)), '[]'::jsonb),
    'items', coalesce((select jsonb_agg(jsonb_build_object('id', id, 'page', page, 'data', data)) from public.nt_items_at(p_code, p_at)), '[]'::jsonb))
  where exists (select 1 from public.boards where code = p_code) and p_at >= public.nt_history_from() - interval '1 hour';
$$;

-- Makes the notebook what it was at p_at. This is a change like any other: it can be taken back the same way.
create or replace function public.nt_restore(p_code text, p_at timestamptz)
returns void language plpgsql security definer set search_path = public as $$
declare
  v_pages jsonb; v_pages_del text[]; v_items jsonb; v_items_del text[];
begin
  if p_at < public.nt_history_from() - interval '1 hour' then
    raise exception 'this version is no longer kept';
  end if;
  if not exists (select 1 from public.nt_pages_at(p_code, p_at)) then
    raise exception 'there were no pages at that time';
  end if;
  select coalesce(jsonb_agg(o.data), '[]'::jsonb) into v_pages
  from public.nt_pages_at(p_code, p_at) o left join public.board_pages p on p.code = p_code and p.key = o.key
  where p.key is null or public.nt_page_json(p) <> o.data;
  select array_agg(p.key) into v_pages_del from public.board_pages p
  where p.code = p_code and not p.deleted and p.key not in (select o.key from public.nt_pages_at(p_code, p_at) o);
  -- First, because this also deletes what is on the removed pages, and some of that may have to come back.
  perform public.nt_pages(p_code, v_pages, v_pages_del);
  select coalesce(jsonb_agg(jsonb_build_object('id', o.id, 'page', o.page, 'data', o.data)), '[]'::jsonb) into v_items
  from public.nt_items_at(p_code, p_at) o left join public.board_items i on i.code = p_code and i.id = o.id
  where i.id is null or i.deleted or i.page <> o.page or i.data <> o.data;
  select array_agg(i.id) into v_items_del from public.board_items i
  where i.code = p_code and not i.deleted and i.id not in (select o.id from public.nt_items_at(p_code, p_at) o);
  perform public.nt_apply(p_code, v_items, v_items_del);
end $$;

-- ------------------------------------------------------------------ Flashcards
-- The cards are items of the notebook ("card"); when to see each one again is personal.

create table if not exists public.card_reviews (
  code  text not null references public.boards(code) on delete cascade,
  uid   uuid not null,
  card  text not null check (length(card) <= 40),
  state jsonb not null check (pg_column_size(state) <= 1000),
  primary key (code, uid, card)
);

create or replace function public.nt_reviews(p_code text)
returns jsonb language sql stable security definer set search_path = public, auth as $$
  select coalesce(jsonb_object_agg(card, state), '{}'::jsonb) from public.card_reviews where code = p_code and uid = auth.uid();
$$;

-- Saves reviews ({card: state}); of two devices the later review ("t") wins. Cards that are gone are forgotten.
create or replace function public.nt_review(p_code text, p_reviews jsonb)
returns void language plpgsql security definer set search_path = public, auth as $$
begin
  if auth.uid() is null then return; end if;
  insert into public.card_reviews (code, uid, card, state)
  select p_code, auth.uid(), r.key, r.value from jsonb_each(coalesce(p_reviews, '{}'::jsonb)) r
  where exists (select 1 from public.board_items i where i.code = p_code and i.id = r.key and i.data->>'t' = 'card')
  on conflict (code, uid, card) do update set state = excluded.state
  where coalesce((excluded.state->>'t')::double precision, 0) >= coalesce((card_reviews.state->>'t')::double precision, 0);
end $$;
