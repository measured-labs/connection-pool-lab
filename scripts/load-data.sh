#!/usr/bin/env bash
# 주문 표를 새로 만들고 DATA_ROWS(scripts/lib.sh)행을 넣는다 — 띄운 뒤(scripts/up.sh) 한 번. 있던 표는 지운다.
# 값은 행 번호에서 식으로 정해진다(난수 없음 — 매번 같은 데이터). 차례: 표 → 적재 → 기본키 → VACUUM (ANALYZE) → 행 수 확인.
# 느린 조회(lower(customer_email) = ...)가 기댈 인덱스는 만들지 않는다. 행 수를 고른 까닭: ADR-000 2절.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib.sh
# 고객마다 같은 수의 행이 되려면 행 수가 고객 수의 배수여야 하고, 7919가 고객 수와 서로소여야 한다(scripts/run.sh가 느린 조회의 조건 값인 행을 센다).
((DATA_ROWS % DATA_CUSTOMERS == 0)) || die "DATA_ROWS($DATA_ROWS)가 DATA_CUSTOMERS($DATA_CUSTOMERS)의 배수가 아니다"

"${COMPOSE[@]}" ps --status running --services | grep -qx postgres || die "postgres가 떠 있지 않다 — scripts/up.sh"
log "적재 ${DATA_ROWS}행"
"${COMPOSE[@]}" exec -T postgres psql -U lab -d lab -v ON_ERROR_STOP=1 -q -v rows="$DATA_ROWS" -v customers="$DATA_CUSTOMERS" <<'SQL'
drop table if exists orders;
create table orders (
  id bigint not null,
  customer_id integer not null,
  customer_email text not null,
  amount integer not null,
  status text not null,
  created_at timestamptz not null
);
-- 고객 DATA_CUSTOMERS명에 고루(7919는 고객 수 10만과 서로소 — 행 번호가 고객을 돌아가며 고른다). 이메일은 대소문자가 섞여 있다(느린 조회가 lower로 견준다).
insert into orders
select i, c, 'Customer' || c || '@Example.com', (i % 10000)::int, (array['new', 'paid', 'shipped', 'cancelled'])[i % 4 + 1],
       timestamptz '2026-01-01 00:00:00+00' + i * interval '1 second'
from generate_series(1::bigint, :rows) as i, lateral (select (i * 7919 % :customers)::int as c) as k;
alter table orders add primary key (id);
vacuum (analyze) orders;
SQL
n=$(psql_lab "select count(*) from orders") || die "행 수를 세지 못했다"
[[ $n == "$DATA_ROWS" ]] || die "행 수가 $n 이다(넣으려던 것 $DATA_ROWS)"
size=$(psql_lab "select pg_size_pretty(pg_relation_size('orders')) || ' (기본키 포함 ' || pg_size_pretty(pg_total_relation_size('orders')) || ')'")
log "적재됨: ${n}행, 표 $size"
