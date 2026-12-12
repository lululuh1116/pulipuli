#!/usr/bin/env bash
# 兩條連線同時寫：同一筆新資料只能一筆成功、另一筆回衝突；同一家店同時匯入只能成功一次。
# 由 run-local.sh 呼叫（PSQL 環境變數是連到暫時資料庫的 psql 指令），不要直接連正式資料庫跑。
set -euo pipefail
OWNER="set local role authenticated; set local request.jwt.claim.sub = '00000000-0000-0000-0000-00000000000a';"
IMP="set local role authenticated; set local request.jwt.claim.sub = '00000000-0000-0000-0000-00000000000f';"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT

# 1. 同一筆新資料，兩個不同 mutation_id、base 都是 0
$PSQL -At -c "begin; $OWNER select public.apply_mutation('record','b1','rc','{\"id\":\"rc\",\"type\":\"income\",\"amount\":1}',0,'c0000000-0000-0000-0000-000000000001')->>'status'; select pg_sleep(1.5); commit;" > "$tmp/a" &
sleep 0.4
$PSQL -At -c "begin; $OWNER select public.apply_mutation('record','b1','rc','{\"id\":\"rc\",\"type\":\"income\",\"amount\":2}',0,'c0000000-0000-0000-0000-000000000002')->>'status'; commit;" > "$tmp/b"
wait
a="$(grep -E '^(ok|conflict)$' "$tmp/a")"; b="$(grep -E '^(ok|conflict)$' "$tmp/b")"
amt="$($PSQL -At -c "select payload->>'amount' from public.records where id = 'rc'")"
[ "$a" = ok ] && [ "$b" = conflict ] && [ "$amt" = 1 ] || { echo "同時新增測試失敗：a=$a b=$b amount=$amt"; exit 1; }

# 2. 同一個 mutation_id 同時重送兩次：只寫一次，兩邊拿到同一個結果
$PSQL -At -c "begin; $OWNER select public.apply_mutation('record','b1','rd','{\"id\":\"rd\",\"type\":\"income\"}',0,'c0000000-0000-0000-0000-000000000003')->>'revision'; select pg_sleep(1.5); commit;" > "$tmp/c" &
sleep 0.4
$PSQL -At -c "begin; $OWNER select public.apply_mutation('record','b1','rd','{\"id\":\"rd\",\"type\":\"income\"}',0,'c0000000-0000-0000-0000-000000000003')->>'revision'; commit;" > "$tmp/d"
wait
c="$(grep -E '^[0-9]+$' "$tmp/c")"; d="$(grep -E '^[0-9]+$' "$tmp/d")"
[ -n "$c" ] && [ "$c" = "$d" ] || { echo "同時重送測試失敗：$c / $d"; exit 1; }

# 3. 同一家店同時匯入兩次：只成功一次
$PSQL -q -c "insert into public.stores (id, name) values ('40000000-0000-0000-0000-000000000004', '並行匯入店');
  insert into auth.users (id, email) values ('00000000-0000-0000-0000-00000000000f', 'conc@test');
  insert into private.members values ('40000000-0000-0000-0000-000000000004', '00000000-0000-0000-0000-00000000000f', 'owner', now());"
$PSQL -At -c "begin; $IMP select public.import_snapshot('{\"brands\":[{\"id\":\"k1\"}],\"data\":{\"k1\":{\"records\":[{\"id\":\"z1\"}]}}}')->>'status'; select pg_sleep(1.5); commit;" > "$tmp/e" 2>&1 &
sleep 0.4
$PSQL -At -c "begin; $IMP select public.import_snapshot('{\"brands\":[{\"id\":\"k2\"}],\"data\":{\"k2\":{\"records\":[]}}}')->>'status'; commit;" > "$tmp/f" 2>&1 || true
wait
grep -q '^ok$' "$tmp/e" && grep -q 'already_imported' "$tmp/f" || { echo "同時匯入測試失敗"; cat "$tmp/e" "$tmp/f"; exit 1; }
n="$($PSQL -At -c "select count(*) from public.brands where store_id = '40000000-0000-0000-0000-000000000004'")"
[ "$n" = 1 ] || { echo "同時匯入後品牌數不對：$n"; exit 1; }

echo "並行測試通過"
