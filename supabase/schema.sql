-- NoteTaker live collaboration: run once in Supabase → SQL Editor (safe to re-run).
--
-- Access model: a board's random 12-letter code is the key ("anyone with the link can edit").
-- Tables are closed to the public API (RLS on, no policies); clients only call the
-- SECURITY DEFINER functions below, which all require the code.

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
  deleted    boolean not null default false,
  updated_at timestamptz not null default now(),
  primary key (code, key)
);

create table if not exists public.board_items (
  code       text not null references public.boards(code) on delete cascade,
  id         text not null,
  page       text not null,
  data       jsonb not null,
  deleted    boolean not null default false,
  updated_at timestamptz not null default now(),
  primary key (code, id)
);

create index if not exists board_items_since on public.board_items (code, updated_at);
create index if not exists board_pages_since on public.board_pages (code, updated_at);

alter table public.boards      enable row level security;
alter table public.board_pages enable row level security;
alter table public.board_items enable row level security;
revoke all on public.boards, public.board_pages, public.board_items from anon, authenticated;

-- ---------------------------------------------------------------- functions

create or replace function public.nt_create_board(p_code text, p_title text)
returns void language sql security definer set search_path = public as $$
  insert into boards (code, title) values (p_code, coalesce(nullif(p_title, ''), 'Shared notebook'))
  on conflict (code) do update set title = excluded.title, updated_at = now();
$$;

create or replace function public.nt_board(p_code text)
returns jsonb language sql stable security definer set search_path = public as $$
  select jsonb_build_object('code', code, 'title', title) from boards where code = p_code;
$$;

-- Everything changed after p_since (tombstones included), or the full live state when p_since is null.
create or replace function public.nt_state(p_code text, p_since timestamptz default null)
returns jsonb language sql stable security definer set search_path = public as $$
  select jsonb_build_object(
    'now', now(),
    'title', (select title from boards where code = p_code),
    'pages', coalesce((
      select jsonb_agg(jsonb_build_object(
        'key', key, 'pos', pos, 'w', width, 'h', height, 'tpl', template,
        'paper', paper, 'inf', infinite, 'del', deleted) order by pos)
      from board_pages
      where code = p_code and (case when p_since is null then not deleted else updated_at > p_since end)
    ), '[]'::jsonb),
    'items', coalesce((
      select jsonb_agg(jsonb_build_object('id', id, 'page', page, 'data', data, 'del', deleted))
      from board_items
      where code = p_code and (case when p_since is null then not deleted else updated_at > p_since end)
    ), '[]'::jsonb)
  )
  where exists (select 1 from boards where code = p_code);
$$;

-- One edit: p_put = [{id, page, data}] upserted, p_del = item ids tombstoned.
create or replace function public.nt_apply(p_code text, p_put jsonb default '[]', p_del text[] default '{}')
returns void language plpgsql security definer set search_path = public as $$
begin
  if not exists (select 1 from boards where code = p_code) then
    raise exception 'unknown board';
  end if;
  if coalesce(array_length(p_del, 1), 0) > 0 then
    update board_items set deleted = true, updated_at = now()
    where code = p_code and id = any(p_del)
      and id not in (select r->>'id' from jsonb_array_elements(p_put) r);
  end if;
  insert into board_items (code, id, page, data, deleted, updated_at)
  select p_code, r->>'id', r->>'page', r->'data', false, now()
  from jsonb_array_elements(p_put) r
  on conflict (code, id) do update
    set page = excluded.page, data = excluded.data, deleted = false, updated_at = now();
  update boards set updated_at = now() where code = p_code;
end $$;

-- Page list changes: p_put = [{key, pos, w, h, tpl, paper, inf}], p_del = page keys removed.
create or replace function public.nt_pages(p_code text, p_put jsonb default '[]', p_del text[] default '{}')
returns void language plpgsql security definer set search_path = public as $$
begin
  if not exists (select 1 from boards where code = p_code) then
    raise exception 'unknown board';
  end if;
  insert into board_pages (code, key, pos, width, height, template, paper, infinite, deleted, updated_at)
  select p_code, r->>'key', (r->>'pos')::double precision, (r->>'w')::real, (r->>'h')::real,
         coalesce(r->>'tpl', 'BLANK'), coalesce((r->>'paper')::integer, -1),
         coalesce((r->>'inf')::boolean, false), false, now()
  from jsonb_array_elements(p_put) r
  on conflict (code, key) do update
    set pos = excluded.pos, width = excluded.width,
        -- infinite pages only ever grow, whoever wrote lower down wins
        height = greatest(board_pages.height, excluded.height),
        template = excluded.template, paper = excluded.paper, infinite = excluded.infinite,
        deleted = false, updated_at = now();
  if coalesce(array_length(p_del, 1), 0) > 0 then
    update board_pages set deleted = true, updated_at = now() where code = p_code and key = any(p_del);
    update board_items set deleted = true, updated_at = now() where code = p_code and page = any(p_del) and not deleted;
  end if;
end $$;

revoke all on function public.nt_create_board(text, text), public.nt_board(text),
  public.nt_state(text, timestamptz), public.nt_apply(text, jsonb, text[]), public.nt_pages(text, jsonb, text[]) from public;
grant execute on function public.nt_create_board(text, text), public.nt_board(text),
  public.nt_state(text, timestamptz), public.nt_apply(text, jsonb, text[]), public.nt_pages(text, jsonb, text[]) to anon, authenticated;
