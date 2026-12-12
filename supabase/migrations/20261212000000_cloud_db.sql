-- PuliPuli 雲端資料庫 v1（計畫 v0.4，2026-12-12）
-- 規則重點：
--   1. 網頁角色（anon、authenticated）不能直接寫任何資料表；寫入只走 apply_mutation、import_snapshot。
--   2. 只有 private.members 裡的成員讀得到自己那家店的資料；owner 能寫，viewer 唯讀。
--   3. revision、updated_at、updated_by 由資料庫產生；刪除只用刪除標記，永久保留。
--   4. private schema 不開放給網頁（Supabase 的 API 只開放 public），網頁角色只拿得到 is_member 的執行權。

begin;

create schema if not exists private;
revoke all on schema private from public, anon, authenticated;
grant usage on schema private to authenticated;   -- 只為了讓讀取規則能呼叫 private.is_member

create sequence private.revision_seq as bigint;

-- ===== 資料表 =====

create table public.stores (
  id uuid primary key default gen_random_uuid(),
  name text not null check (length(name) between 1 and 100),
  imported_at timestamptz,
  imported_by uuid,
  created_at timestamptz not null default now()
);

create table private.members (
  store_id uuid not null references public.stores(id) on delete cascade,
  user_id uuid not null references auth.users(id) on delete cascade,
  role text not null check (role in ('owner', 'viewer')),
  created_at timestamptz not null default now(),
  primary key (store_id, user_id)
);
create index members_user_idx on private.members (user_id);

create table public.brands (
  store_id uuid not null references public.stores(id),
  id text not null check (length(id) between 1 and 64),
  payload jsonb not null check (jsonb_typeof(payload) = 'object'),
  deleted boolean not null default false,
  revision bigint not null,
  updated_at timestamptz not null default now(),
  updated_by uuid,
  primary key (store_id, id)
);

create table public.brand_options (
  store_id uuid not null,
  brand_id text not null,
  payload jsonb not null check (jsonb_typeof(payload) = 'object'),
  revision bigint not null,
  updated_at timestamptz not null default now(),
  updated_by uuid,
  primary key (store_id, brand_id),
  foreign key (store_id, brand_id) references public.brands(store_id, id)
);

create table public.records (
  store_id uuid not null,
  brand_id text not null,
  id text not null check (length(id) between 1 and 64),
  type text,
  date text,
  payload jsonb not null check (jsonb_typeof(payload) = 'object'),
  deleted boolean not null default false,
  revision bigint not null,
  updated_at timestamptz not null default now(),
  updated_by uuid,
  primary key (store_id, brand_id, id),
  foreign key (store_id, brand_id) references public.brands(store_id, id)
);
create index records_revision_idx on public.records (store_id, revision);

create table private.applied_mutations (
  store_id uuid not null references public.stores(id) on delete cascade,
  mutation_id uuid not null,
  user_id uuid not null,
  fingerprint text not null,
  result jsonb not null,
  created_at timestamptz not null default now(),
  primary key (store_id, mutation_id)
);

-- ===== 權限：先全部收回，再只開讀取 =====

revoke all on public.stores, public.brands, public.brand_options, public.records from public, anon, authenticated;
revoke all on all tables in schema private from public, anon, authenticated;
revoke all on sequence private.revision_seq from public, anon, authenticated;
grant select on public.stores, public.brands, public.brand_options, public.records to authenticated;

alter table public.stores enable row level security;
alter table public.brands enable row level security;
alter table public.brand_options enable row level security;
alter table public.records enable row level security;
alter table private.members enable row level security;
alter table private.applied_mutations enable row level security;

-- 成員判斷（讀取規則用）
create function private.is_member(p_store uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select exists (
    select 1 from private.members m
    where m.store_id = p_store and m.user_id = (select auth.uid())
  );
$$;
revoke all on function private.is_member(uuid) from public, anon;
grant execute on function private.is_member(uuid) to authenticated;

create policy stores_read on public.stores for select to authenticated
  using ((select private.is_member(id)));
create policy brands_read on public.brands for select to authenticated
  using ((select private.is_member(store_id)));
create policy brand_options_read on public.brand_options for select to authenticated
  using ((select private.is_member(store_id)));
create policy records_read on public.records for select to authenticated
  using ((select private.is_member(store_id)));

-- ===== 共用：找出呼叫者是哪家店的 owner =====
create function private.owner_store()
returns uuid
language plpgsql
stable
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_store uuid;
  v_count int;
begin
  if v_uid is null then
    raise exception 'not_signed_in' using errcode = '42501';
  end if;
  select count(*), min(m.store_id::text)::uuid into v_count, v_store
    from private.members m where m.user_id = v_uid and m.role = 'owner';
  if v_count <> 1 then
    raise exception 'not_owner' using errcode = '42501';
  end if;
  return v_store;
end;
$$;
revoke all on function private.owner_store() from public, anon, authenticated;

-- ===== 我是誰：給網頁顯示用（店、角色、是否已匯入） =====
create function public.my_membership()
returns jsonb
language plpgsql
stable
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v jsonb;
begin
  if v_uid is null then
    raise exception 'not_signed_in' using errcode = '42501';
  end if;
  select jsonb_build_object(
           'store_id', s.id, 'store_name', s.name, 'role', m.role,
           'imported', s.imported_at is not null)
    into v
    from private.members m join public.stores s on s.id = m.store_id
   where m.user_id = v_uid
   order by (m.role = 'owner') desc, s.created_at
   limit 1;
  return coalesce(v, jsonb_build_object('role', null));
end;
$$;
revoke all on function public.my_membership() from public, anon;
grant execute on function public.my_membership() to authenticated;

-- ===== 唯一的寫入入口 =====
-- p_kind：brand（p_id＝品牌 id，p_brand_id 同值）、options（p_id＝品牌 id）、record（紀錄 id）
-- p_base_revision：送出的人改之前看到的版本；新資料一律 0
-- 回傳 {status:'ok', revision} 或 {status:'conflict', current:{payload,deleted,revision}|null}
create function public.apply_mutation(
  p_kind text,
  p_brand_id text,
  p_id text,
  p_payload jsonb,
  p_base_revision bigint,
  p_mutation_id uuid
)
returns jsonb
language plpgsql
volatile
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_store uuid;
  v_prev jsonb;
  v_cur record;
  v_found boolean;
  v_deleted boolean;
  v_rev bigint;
  v_result jsonb;
  v_fp text;
  v_prev_fp text;
begin
  v_store := private.owner_store();

  if p_kind is null or p_kind not in ('brand', 'options', 'record') then
    raise exception 'bad_kind' using errcode = '22023';
  end if;
  if p_mutation_id is null or p_base_revision is null or p_base_revision < 0 then
    raise exception 'bad_args' using errcode = '22023';
  end if;
  if p_brand_id is null or length(p_brand_id) not between 1 and 64
     or p_id is null or length(p_id) not between 1 and 64 then
    raise exception 'bad_id' using errcode = '22023';
  end if;
  if p_payload is null or jsonb_typeof(p_payload) <> 'object' or octet_length(p_payload::text) > 300000 then
    raise exception 'bad_payload' using errcode = '22023';
  end if;
  if p_kind in ('brand', 'options') and p_id <> p_brand_id then
    raise exception 'bad_id' using errcode = '22023';
  end if;
  if p_kind in ('brand', 'record') and coalesce(p_payload->>'id', '') <> p_id then
    raise exception 'payload_id_mismatch' using errcode = '22023';
  end if;

  -- 同一個 mutation_id 排隊處理（同 id 同時重送）；同一筆資料的寫入也排隊處理（兩個不同 id 同時新增同一筆）
  -- 參數在上面都檢查過不是 null，鎖的字串不會變成 null
  perform pg_advisory_xact_lock(hashtextextended('m|' || v_store::text || '|' || p_mutation_id::text, 0));
  perform pg_advisory_xact_lock(hashtextextended('r|' || v_store::text || '|' || p_kind || '|' || p_brand_id || '|' || p_id, 0));

  -- 請求指紋：同一個 mutation_id 只能對應同一個內容
  v_fp := p_kind || '|' || p_brand_id || '|' || p_id || '|' || p_base_revision::text || '|' || md5(p_payload::text);
  select a.result, a.fingerprint into v_prev, v_prev_fp from private.applied_mutations a
   where a.store_id = v_store and a.mutation_id = p_mutation_id;
  if found then
    if v_prev_fp <> v_fp then
      raise exception 'mutation_id_reused' using errcode = '22023';
    end if;
    return v_prev;
  end if;

  v_deleted := coalesce(p_payload->'deleted' = 'true'::jsonb, false);

  if p_kind = 'brand' then
    select b.payload, b.deleted, b.revision into v_cur
      from public.brands b where b.store_id = v_store and b.id = p_id for update;
  elsif p_kind = 'options' then
    select o.payload, false as deleted, o.revision into v_cur
      from public.brand_options o where o.store_id = v_store and o.brand_id = p_brand_id for update;
  else
    select r.payload, r.deleted, r.revision into v_cur
      from public.records r where r.store_id = v_store and r.brand_id = p_brand_id and r.id = p_id for update;
  end if;
  v_found := found;

  if (not v_found and p_base_revision <> 0) or (v_found and v_cur.revision <> p_base_revision) then
    v_result := jsonb_build_object(
      'status', 'conflict',
      'current', case when v_found then jsonb_build_object(
        'payload', v_cur.payload, 'deleted', v_cur.deleted, 'revision', v_cur.revision) else null end);
  else
    if p_kind <> 'brand' and not exists (
      select 1 from public.brands b where b.store_id = v_store and b.id = p_brand_id) then
      raise exception 'brand_missing' using errcode = '23503';
    end if;
    v_rev := nextval('private.revision_seq');
    if p_kind = 'brand' then
      insert into public.brands as t (store_id, id, payload, deleted, revision, updated_at, updated_by)
      values (v_store, p_id, p_payload, v_deleted, v_rev, now(), v_uid)
      on conflict (store_id, id) do update
        set payload = excluded.payload, deleted = excluded.deleted, revision = excluded.revision,
            updated_at = excluded.updated_at, updated_by = excluded.updated_by;
    elsif p_kind = 'options' then
      insert into public.brand_options as t (store_id, brand_id, payload, revision, updated_at, updated_by)
      values (v_store, p_brand_id, p_payload, v_rev, now(), v_uid)
      on conflict (store_id, brand_id) do update
        set payload = excluded.payload, revision = excluded.revision,
            updated_at = excluded.updated_at, updated_by = excluded.updated_by;
    else
      insert into public.records as t (store_id, brand_id, id, type, date, payload, deleted, revision, updated_at, updated_by)
      values (v_store, p_brand_id, p_id, left(p_payload->>'type', 32), left(p_payload->>'date', 32),
              p_payload, v_deleted, v_rev, now(), v_uid)
      on conflict (store_id, brand_id, id) do update
        set type = excluded.type, date = excluded.date, payload = excluded.payload,
            deleted = excluded.deleted, revision = excluded.revision,
            updated_at = excluded.updated_at, updated_by = excluded.updated_by;
    end if;
    v_result := jsonb_build_object('status', 'ok', 'revision', v_rev);
  end if;

  insert into private.applied_mutations (store_id, mutation_id, user_id, fingerprint, result)
  values (v_store, p_mutation_id, v_uid, v_fp, v_result);
  return v_result;
end;
$$;
revoke all on function public.apply_mutation(text, text, text, jsonb, bigint, uuid) from public, anon;
grant execute on function public.apply_mutation(text, text, text, jsonb, bigint, uuid) to authenticated;

-- ===== 第一次搬帳：只有 owner、只會成功一次、整批成功或整批退回 =====
-- p_snapshot 是 App 匯出 JSON 的格式：{brands:[{id,name,updatedAt,deleted?}], data:{品牌id:{records:[...], opts:{...}}}}
create function public.import_snapshot(p_snapshot jsonb)
returns jsonb
language plpgsql
volatile
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_store uuid;
  v_imported timestamptz;
  v_brand jsonb;
  v_key text;
  v_val jsonb;
  v_rec jsonb;
  v_nb int := 0;
  v_no int := 0;
  v_nr int := 0;
begin
  v_store := private.owner_store();
  select s.imported_at into v_imported from public.stores s where s.id = v_store for update;
  if v_imported is not null then
    raise exception 'already_imported' using errcode = '55000';
  end if;
  -- 缺欄位時 jsonb_typeof 是 null，要用 is distinct from，不然會被當成空快照「成功」
  if p_snapshot is null
     or jsonb_typeof(p_snapshot) is distinct from 'object'
     or jsonb_typeof(p_snapshot->'brands') is distinct from 'array'
     or jsonb_typeof(p_snapshot->'data') is distinct from 'object' then
    raise exception 'bad_snapshot' using errcode = '22023';
  end if;
  if jsonb_array_length(p_snapshot->'brands') = 0 then
    raise exception 'empty_snapshot' using errcode = '22023';
  end if;

  for v_brand in select * from jsonb_array_elements(p_snapshot->'brands') loop
    if jsonb_typeof(v_brand) is distinct from 'object' or coalesce(v_brand->>'id', '') = '' then
      raise exception 'bad_brand' using errcode = '22023';
    end if;
    insert into public.brands (store_id, id, payload, deleted, revision, updated_by)
    values (v_store, v_brand->>'id', v_brand, coalesce(v_brand->'deleted' = 'true'::jsonb, false),
            nextval('private.revision_seq'), v_uid);
    v_nb := v_nb + 1;
  end loop;

  for v_key, v_val in select * from jsonb_each(p_snapshot->'data') loop
    if jsonb_typeof(v_val) is distinct from 'object'
       or jsonb_typeof(v_val->'records') is distinct from 'array'
       or coalesce(jsonb_typeof(v_val->'opts'), 'null') not in ('object', 'null') then
      raise exception 'bad_data' using errcode = '22023';
    end if;
    if not exists (select 1 from jsonb_array_elements(p_snapshot->'brands') b where b->>'id' = v_key) then
      raise exception 'data_brand_missing' using errcode = '22023';
    end if;
    if jsonb_typeof(v_val->'opts') = 'object' then
      insert into public.brand_options (store_id, brand_id, payload, revision, updated_by)
      values (v_store, v_key, v_val->'opts', nextval('private.revision_seq'), v_uid);
      v_no := v_no + 1;
    end if;
    begin
      for v_rec in select * from jsonb_array_elements(v_val->'records') loop
        if jsonb_typeof(v_rec) is distinct from 'object' or coalesce(v_rec->>'id', '') = '' then
          raise exception 'bad_record' using errcode = '22023';
        end if;
        insert into public.records (store_id, brand_id, id, type, date, payload, deleted, revision, updated_by)
        values (v_store, v_key, v_rec->>'id', left(v_rec->>'type', 32), left(v_rec->>'date', 32), v_rec,
                coalesce(v_rec->'deleted' = 'true'::jsonb, false), nextval('private.revision_seq'), v_uid);
        v_nr := v_nr + 1;
      end loop;
    end;
  end loop;

  update public.stores set imported_at = now(), imported_by = v_uid where id = v_store;
  return jsonb_build_object('status', 'ok', 'brands', v_nb, 'options', v_no, 'records', v_nr);
end;
$$;
revoke all on function public.import_snapshot(jsonb) from public, anon;
grant execute on function public.import_snapshot(jsonb) to authenticated;

commit;
