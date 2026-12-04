-- 처음 띄울 때 한 번(docker-entrypoint-initdb.d). 데이터는 여기서 넣지 않는다 — scripts/load-data.sh.
CREATE EXTENSION IF NOT EXISTS pg_stat_statements;
