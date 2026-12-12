-- 權限與寫入規則測試。run-local.sh 會在套完 migration 的本機資料庫跑這份。
-- 任何一條不符就 raise exception，psql 用 ON_ERROR_STOP 停下來。
\set ON_ERROR_STOP 1

-- 測試資料：兩家店、四個帳號
insert into auth.users (id, email) values
  ('00000000-0000-0000-0000-00000000000a', 'owner@test'),
  ('00000000-0000-0000-0000-00000000000b', 'viewer@test'),
  ('00000000-0000-0000-0000-00000000000c', 'stranger@test'),
  ('00000000-0000-0000-0000-00000000000d', 'other-owner@test');
insert into public.stores (id, name) values
  ('10000000-0000-0000-0000-000000000001', '測試店'),
  ('20000000-0000-0000-0000-000000000002', '假店');
insert into private.members values
  ('10000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-00000000000a', 'owner', now()),
  ('10000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-00000000000b', 'viewer', now()),
  ('20000000-0000-0000-0000-000000000002', '00000000-0000-0000-0000-00000000000d', 'owner', now());

create function pg_temp.expect_error(p_sql text, p_like text) returns void language plpgsql as $$
begin
  begin
    execute p_sql;
  exception when others then
    if sqlerrm not like p_like then
      raise exception '預期錯誤 % ，實際 %：%', p_like, sqlerrm, p_sql;
    end if;
    return;
  end;
  raise exception '預期失敗但成功了：%', p_sql;
end $$;
create function pg_temp.eq(a anyelement, b anyelement, what text) returns void language plpgsql as $$
begin
  if a is distinct from b then raise exception '% 不符：% <> %', what, a, b; end if;
end $$;
grant execute on function pg_temp.expect_error(text, text), pg_temp.eq(anyelement, anyelement, text) to anon, authenticated;

-- ===== 1. 沒登入（anon）=====
begin;
set local role anon;
select pg_temp.expect_error('select * from public.records', 'permission denied%');
select pg_temp.expect_error('select * from public.stores', 'permission denied%');
select pg_temp.expect_error($q$select public.apply_mutation('brand','b1','b1','{"id":"b1"}',0,gen_random_uuid())$q$, 'permission denied%');
select pg_temp.expect_error($q$select public.import_snapshot('{}')$q$, 'permission denied%');
select pg_temp.expect_error('select public.my_membership()', 'permission denied%');
select pg_temp.expect_error('select * from private.members', 'permission denied%');
rollback;

-- ===== 2. owner 寫入 =====
begin;
set local role authenticated;
set local request.jwt.claim.sub = '00000000-0000-0000-0000-00000000000a';
select pg_temp.eq((public.my_membership()->>'role'), 'owner', 'owner 角色');
-- 直接寫資料表一律被擋
select pg_temp.expect_error($q$insert into public.brands values ('10000000-0000-0000-0000-000000000001','x','{}',false,1,now(),null)$q$, 'permission denied%');
select pg_temp.expect_error($q$update public.records set deleted = true$q$, 'permission denied%');
select pg_temp.expect_error($q$delete from public.records$q$, 'permission denied%');
select pg_temp.expect_error($q$truncate public.records$q$, 'permission denied%');
select pg_temp.expect_error('select * from private.members', 'permission denied%');
select pg_temp.expect_error('select * from private.applied_mutations', 'permission denied%');
select pg_temp.expect_error($q$select nextval('private.revision_seq')$q$, 'permission denied%');
-- 品牌還不存在時，紀錄寫不進去
select pg_temp.expect_error($q$select public.apply_mutation('record','b1','r1','{"id":"r1","type":"income","date":"2026-12-01","amount":800}',0,gen_random_uuid())$q$, 'brand_missing%');
-- 新品牌（base 0）
select pg_temp.eq((public.apply_mutation('brand','b1','b1','{"id":"b1","name":"PULI"}',0,'a0000000-0000-0000-0000-000000000001')->>'status'), 'ok', '新品牌');
-- 同一個 mutation_id 重送：回傳同一個結果，不會多一個版本
do $$
declare r1 jsonb; r2 jsonb; n bigint;
begin
  select revision into n from public.brands where id = 'b1';
  r1 := public.apply_mutation('brand','b1','b1','{"id":"b1","name":"PULI"}',0,'a0000000-0000-0000-0000-000000000001');
  if (r1->>'revision')::bigint <> n then raise exception '重送應回傳原版本 %，實際 %', n, r1; end if;
  if (select revision from public.brands where id = 'b1') <> n then raise exception '重送不該改版本'; end if;
  -- 已存在的資料用 base 0 再建一次 → 衝突
  r2 := public.apply_mutation('brand','b1','b1','{"id":"b1","name":"另一台"}',0,gen_random_uuid());
  if r2->>'status' <> 'conflict' or (r2->'current'->>'revision')::bigint <> n then raise exception '新建撞到既有資料應為衝突：%', r2; end if;
  -- 正確的 base → 成功、版本變大
  r2 := public.apply_mutation('brand','b1','b1','{"id":"b1","name":"PULI2"}',n,gen_random_uuid());
  if r2->>'status' <> 'ok' or (r2->>'revision')::bigint <= n then raise exception '更新失敗：%', r2; end if;
  -- 舊的 base → 衝突，資料不變
  r2 := public.apply_mutation('brand','b1','b1','{"id":"b1","name":"舊版"}',n,gen_random_uuid());
  if r2->>'status' <> 'conflict' then raise exception '舊 base 應衝突：%', r2; end if;
  if (select payload->>'name' from public.brands where id = 'b1') <> 'PULI2' then raise exception '衝突時不該寫入'; end if;
end $$;
-- payload 的 id 要跟參數一致
select pg_temp.expect_error($q$select public.apply_mutation('record','b1','r9','{"id":"r8"}',0,gen_random_uuid())$q$, 'payload_id_mismatch%');
select pg_temp.expect_error($q$select public.apply_mutation('options','b1','b2','{}',0,gen_random_uuid())$q$, 'bad_id%');
select pg_temp.expect_error($q$select public.apply_mutation('nope','b1','b1','{}',0,gen_random_uuid())$q$, 'bad_kind%');
select pg_temp.expect_error($q$select public.apply_mutation(null,'b1','r7','{"id":"r7"}',0,gen_random_uuid())$q$, 'bad_kind%');
select pg_temp.eq((select count(*) from public.records where id = 'r7'), 0::bigint, 'kind 是 null 不能寫入');
select pg_temp.expect_error($q$select public.apply_mutation('record','b1','r7','{"id":"r7"}',null,gen_random_uuid())$q$, 'bad_args%');
select pg_temp.expect_error($q$select public.apply_mutation('record','b1','r7','{"id":"r7"}',0,null)$q$, 'bad_args%');
select pg_temp.expect_error($q$select public.apply_mutation('record',null,'r7','{"id":"r7"}',0,gen_random_uuid())$q$, 'bad_id%');
-- 雲端沒有這筆、卻送非 0 的 base → 衝突，current 是 null
select pg_temp.eq((public.apply_mutation('record','b1','r8','{"id":"r8","type":"income"}',5,gen_random_uuid())->>'status'), 'conflict', '找不到列＋非 0 base');
select pg_temp.eq((select count(*) from public.records where id = 'r8'), 0::bigint, '找不到列＋非 0 base 不寫入');
-- 同一個 mutation_id 配不同內容 → 拒絕
select pg_temp.expect_error($q$select public.apply_mutation('brand','b1','b1','{"id":"b1","name":"換內容"}',0,'a0000000-0000-0000-0000-000000000001')$q$, 'mutation_id_reused%');
select pg_temp.expect_error($q$select public.apply_mutation('record','b1','r1','[]',0,gen_random_uuid())$q$, 'bad_payload%');
-- 紀錄：新增、刪除標記、刪除後用舊 base 改 → 衝突（刪除優先）
do $$
declare r jsonb; v1 bigint; v2 bigint;
begin
  r := public.apply_mutation('record','b1','r1','{"id":"r1","type":"income","date":"2026-12-01","amount":800}',0,gen_random_uuid());
  v1 := (r->>'revision')::bigint;
  r := public.apply_mutation('record','b1','r1','{"id":"r1","type":"income","date":"2026-12-01","amount":800,"deleted":true}',v1,gen_random_uuid());
  v2 := (r->>'revision')::bigint;
  if not (select deleted from public.records where id = 'r1') then raise exception '刪除標記沒寫入'; end if;
  r := public.apply_mutation('record','b1','r1','{"id":"r1","type":"income","date":"2026-12-01","amount":900}',v1,gen_random_uuid());
  if r->>'status' <> 'conflict' or (r->'current'->>'deleted')::boolean is not true then raise exception '刪除後舊版修改應衝突：%', r; end if;
  -- 明確還原：用目前版本當 base
  r := public.apply_mutation('record','b1','r1','{"id":"r1","type":"income","date":"2026-12-01","amount":900}',v2,gen_random_uuid());
  if r->>'status' <> 'ok' or (select deleted from public.records where id = 'r1') then raise exception '還原失敗：%', r; end if;
  if (select type from public.records where id = 'r1') <> 'income' then raise exception 'type 欄位沒寫'; end if;
  if (select updated_by from public.records where id = 'r1') <> '00000000-0000-0000-0000-00000000000a' then raise exception 'updated_by 不對'; end if;
  -- 品牌設定
  r := public.apply_mutation('options','b1','b1','{"store":{"name":"PULI"}}',0,gen_random_uuid());
  if r->>'status' <> 'ok' then raise exception '設定寫入失敗：%', r; end if;
end $$;
-- 讀得到自己店
select pg_temp.eq((select count(*) from public.records), 1::bigint, 'owner 讀紀錄');
select pg_temp.eq((select count(*) from public.stores), 1::bigint, 'owner 只看到自己的店');
commit;
reset request.jwt.claim.sub;   -- 在真的 Supabase 上整份包成一個交易跑時，這一段的設定不會留到後面

-- ===== 3. viewer：讀得到、寫不了 =====
begin;
set local role authenticated;
set local request.jwt.claim.sub = '00000000-0000-0000-0000-00000000000b';
select pg_temp.eq((public.my_membership()->>'role'), 'viewer', 'viewer 角色');
select pg_temp.eq((select count(*) from public.records), 1::bigint, 'viewer 讀紀錄');
select pg_temp.eq((select count(*) from public.brand_options), 1::bigint, 'viewer 讀設定');
select pg_temp.expect_error($q$select public.apply_mutation('record','b1','r2','{"id":"r2"}',0,gen_random_uuid())$q$, 'not_owner%');
select pg_temp.expect_error($q$select public.import_snapshot('{"brands":[],"data":{}}')$q$, 'not_owner%');
select pg_temp.expect_error($q$update public.records set deleted = true$q$, 'permission denied%');
rollback;

-- ===== 4. 登入但不是成員 =====
begin;
set local role authenticated;
set local request.jwt.claim.sub = '00000000-0000-0000-0000-00000000000c';
select pg_temp.eq((select count(*) from public.records), 0::bigint, '非成員讀紀錄');
select pg_temp.eq((select count(*) from public.stores), 0::bigint, '非成員讀店');
select pg_temp.eq((public.my_membership()->>'role'), null::text, '非成員角色');
select pg_temp.expect_error($q$select public.apply_mutation('brand','b1','b1','{"id":"b1"}',0,gen_random_uuid())$q$, 'not_owner%');
rollback;

-- ===== 5. 另一家店的 owner：看不到、改不到測試店 =====
begin;
set local role authenticated;
set local request.jwt.claim.sub = '00000000-0000-0000-0000-00000000000d';
select pg_temp.eq((select count(*) from public.records), 0::bigint, '跨店讀紀錄');
select pg_temp.eq((select count(*) from public.brands), 0::bigint, '跨店讀品牌');
-- 寫同一個 id 只會寫進自己的店，不會動到測試店
do $$
declare r jsonb;
begin
  r := public.apply_mutation('brand','b1','b1','{"id":"b1","name":"假店品牌"}',0,gen_random_uuid());
  if r->>'status' <> 'ok' then raise exception '假店自己的品牌應可建立：%', r; end if;
end $$;
reset role;
select pg_temp.eq((select payload->>'name' from public.brands where store_id = '10000000-0000-0000-0000-000000000001' and id = 'b1'), 'PULI2', '測試店品牌未被跨店改動');
rollback;

-- ===== 6. 匯入：只成功一次、失敗整批退回 =====
begin;
set local role authenticated;
set local request.jwt.claim.sub = '00000000-0000-0000-0000-00000000000a';
-- 測試店已經有資料（第 2 段寫的），先換一家新店測匯入
reset role;
insert into public.stores (id, name) values ('30000000-0000-0000-0000-000000000003', '匯入店');
insert into auth.users (id, email) values ('00000000-0000-0000-0000-00000000000e', 'import-owner@test');
insert into private.members values ('30000000-0000-0000-0000-000000000003', '00000000-0000-0000-0000-00000000000e', 'owner', now());
set local role authenticated;
set local request.jwt.claim.sub = '00000000-0000-0000-0000-00000000000e';
-- 資料裡有不存在的品牌 → 整批失敗
select pg_temp.expect_error($q$select public.import_snapshot('{"brands":[{"id":"bA","name":"A"}],"data":{"bZ":{"records":[{"id":"x","type":"income"}],"opts":{}}}}')$q$, 'data_brand_missing%');
select pg_temp.expect_error($q$select public.import_snapshot('{"brands":[{"id":"bA","name":"A"}],"data":{"bZ":{"records":[]}}}')$q$, 'data_brand_missing%');
-- 不完整或型別不對的快照一律失敗，不能被當成空快照「成功」
select pg_temp.expect_error($q$select public.import_snapshot('{}')$q$, 'bad_snapshot%');
select pg_temp.expect_error($q$select public.import_snapshot('null')$q$, 'bad_snapshot%');
select pg_temp.expect_error($q$select public.import_snapshot(null)$q$, 'bad_snapshot%');
select pg_temp.expect_error($q$select public.import_snapshot('[]')$q$, 'bad_snapshot%');
select pg_temp.expect_error($q$select public.import_snapshot('{"brands":[{"id":"bA"}]}')$q$, 'bad_snapshot%');
select pg_temp.expect_error($q$select public.import_snapshot('{"data":{}}')$q$, 'bad_snapshot%');
select pg_temp.expect_error($q$select public.import_snapshot('{"brands":[],"data":{}}')$q$, 'empty_snapshot%');
select pg_temp.expect_error($q$select public.import_snapshot('{"brands":[{"id":"bA"}],"data":{"bA":{"records":{"x":1}}}}')$q$, 'bad_data%');
select pg_temp.expect_error($q$select public.import_snapshot('{"brands":[{"id":"bA"}],"data":{"bA":{"opts":{}}}}')$q$, 'bad_data%');
select pg_temp.expect_error($q$select public.import_snapshot('{"brands":[{"id":"bA"}],"data":{"bA":{"records":[],"opts":[1]}}}')$q$, 'bad_data%');
select pg_temp.expect_error($q$select public.import_snapshot('{"brands":[{"id":"bA"}],"data":{"bA":{"records":[5]}}}')$q$, 'bad_record%');
select pg_temp.eq((public.my_membership()->>'imported')::boolean, false, '失敗的匯入不能設已匯入');
select pg_temp.eq((select count(*) from public.brands), 0::bigint, '失敗後沒有殘留');
-- 重複 id → 整批失敗
select pg_temp.expect_error($q$select public.import_snapshot('{"brands":[{"id":"bA"}],"data":{"bA":{"records":[{"id":"x"},{"id":"x"}]}}}')$q$, '%duplicate key%');
-- 正常匯入：含已刪除的品牌和紀錄
do $$
declare r jsonb;
begin
  r := public.import_snapshot('{"brands":[{"id":"bA","name":"A","updatedAt":1},{"id":"bOld","name":"舊","deleted":true}],
    "data":{"bA":{"records":[{"id":"x1","type":"income","date":"2026-01-02","amount":500},{"id":"x2","type":"expense","deleted":true}],"opts":{"store":{"name":"A"}}},
            "bOld":{"records":[{"id":"y1","type":"booking"}],"opts":null}}}');
  if r->>'status' <> 'ok' or (r->>'brands')::int <> 2 or (r->>'records')::int <> 3 or (r->>'options')::int <> 1 then
    raise exception '匯入結果不符：%', r;
  end if;
  if (select count(*) from public.brands where deleted) <> 1 then raise exception '已刪除品牌要照樣匯入'; end if;
  if (select count(*) from public.records where deleted) <> 1 then raise exception '刪除標記要照樣匯入'; end if;
  if (public.my_membership()->>'imported')::boolean is not true then raise exception '匯入標記沒設'; end if;
end $$;
select pg_temp.expect_error($q$select public.import_snapshot('{"brands":[],"data":{}}')$q$, 'already_imported%');
rollback;

-- ===== 7. 登入了但 JWT 沒有使用者 id =====
begin;
set local role authenticated;
select pg_temp.expect_error($q$select public.apply_mutation('brand','b1','b1','{"id":"b1"}',0,gen_random_uuid())$q$, 'not_signed_in%');
select pg_temp.expect_error('select public.my_membership()', 'not_signed_in%');
select pg_temp.eq((select count(*) from public.records), 0::bigint, '沒有 sub 讀不到');
rollback;

-- ===== 8. 讀取矩陣：四張表 × 沒登入／非成員／跨店 =====
do $$
declare t text; n bigint;
begin
  foreach t in array array['stores', 'brands', 'brand_options', 'records'] loop
    -- 沒登入：連查都不行
    begin
      set local role anon;
      execute format('select count(*) from public.%I', t) into n;
      raise exception 'anon 讀得到 %', t;
    exception when insufficient_privilege then null;
    end;
    reset role;
  end loop;
end $$;
begin;
set local role authenticated;
set local request.jwt.claim.sub = '00000000-0000-0000-0000-00000000000c';
select pg_temp.eq((select count(*) from public.brands) + (select count(*) from public.brand_options) + (select count(*) from public.records) + (select count(*) from public.stores), 0::bigint, '非成員四張表都是 0');
set local request.jwt.claim.sub = '00000000-0000-0000-0000-00000000000d';
select pg_temp.eq((select count(*) from public.brands b where b.store_id <> '20000000-0000-0000-0000-000000000002')
  + (select count(*) from public.brand_options o where o.store_id <> '20000000-0000-0000-0000-000000000002')
  + (select count(*) from public.records r where r.store_id <> '20000000-0000-0000-0000-000000000002'), 0::bigint, '跨店四張表都看不到別家');
rollback;

-- ===== 9. 函式執行權 =====
do $$
declare f text;
begin
  foreach f in array array['public.apply_mutation(text,text,text,jsonb,bigint,uuid)', 'public.import_snapshot(jsonb)', 'public.my_membership()'] loop
    if has_function_privilege('anon', f, 'execute') then raise exception 'anon 不該能執行 %', f; end if;
    if not has_function_privilege('authenticated', f, 'execute') then raise exception 'authenticated 應能執行 %', f; end if;
  end loop;
  if has_function_privilege('authenticated', 'private.owner_store()', 'execute') then raise exception 'owner_store 不該開放'; end if;
  if has_function_privilege('anon', 'private.is_member(uuid)', 'execute') then raise exception 'anon 不該能執行 is_member'; end if;
  if has_schema_privilege('anon', 'private', 'usage') then raise exception 'anon 不該能用 private schema'; end if;
  if has_schema_privilege('authenticated', 'private', 'create') then raise exception 'authenticated 不該能在 private 建東西'; end if;
  foreach f in array array['private.members', 'private.applied_mutations'] loop
    if has_table_privilege('authenticated', f, 'select') or has_table_privilege('authenticated', f, 'insert')
       or has_table_privilege('anon', f, 'select') then raise exception '網頁角色不該碰 %', f; end if;
  end loop;
  if has_sequence_privilege('authenticated', 'private.revision_seq', 'usage') or has_sequence_privilege('anon', 'private.revision_seq', 'usage') then
    raise exception '網頁角色不該能用版本號序列';
  end if;
  -- SECURITY DEFINER 函式都要固定 search_path（防止日後改 migration 時漏掉）
  if exists (select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
             where n.nspname in ('public', 'private') and p.prosecdef
               and not coalesce(p.proconfig, '{}') @> array['search_path=""']) then
    raise exception '有 SECURITY DEFINER 函式沒固定 search_path';
  end if;
  foreach f in array array['public.stores', 'public.brands', 'public.brand_options', 'public.records'] loop
    if has_table_privilege('anon', f, 'select') then raise exception 'anon 不該能讀 %', f; end if;
    if has_table_privilege('authenticated', f, 'insert') or has_table_privilege('authenticated', f, 'update')
       or has_table_privilege('authenticated', f, 'delete') or has_table_privilege('authenticated', f, 'truncate') then
      raise exception 'authenticated 不該能直接寫 %', f;
    end if;
  end loop;
end $$;

select '全部權限測試通過' as result;
