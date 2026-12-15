-- Đọc tối đa 1.000 mã đang trực tuyến. Chạy bằng psql -X trong một phiên riêng.
-- Hàng PAGE chứa mã bắt đầu cho lần tiếp theo, số mã đã kiểm và cờ còn trang.
\set ON_ERROR_STOP on
\if :{?after_id}
\else
  \set after_id '00000000-0000-0000-0000-000000000000'
\endif

BEGIN READ ONLY;
SET LOCAL lock_timeout = '500ms';
SET LOCAL statement_timeout = '5s';
WITH candidates AS MATERIALIZED (
    SELECT action_id, tx_id, request_hash
      FROM action_registry
     WHERE action_id > :'after_id'::uuid
     ORDER BY action_id LIMIT 1001
), page AS MATERIALIZED (
    SELECT * FROM candidates ORDER BY action_id LIMIT 1000
), bounds AS MATERIALIZED (
    SELECT * FROM bzn_wallet_partition_bounds('tx_registry'::regclass)
), checked AS (
    SELECT p.action_id, p.tx_id,
           CASE WHEN t.tx_id IS NULL THEN
                    CASE WHEN EXISTS (SELECT 1 FROM bounds b WHERE p.tx_id >= b.lo AND p.tx_id < b.hi)
                         THEN 'MISSING_TX' ELSE 'CHECK_PARTITION' END
                WHEN t.kind <> 4 THEN 'WRONG_KIND'
                WHEN t.state NOT IN (4, 7) THEN 'WRONG_STATE'
                WHEN t.request_hash IS DISTINCT FROM p.request_hash THEN 'HASH_MISMATCH'
                WHEN NOT EXISTS (
                    SELECT FROM account a WHERE a.account_id=t.debit_account AND a.kind=1
                        AND a.currency=t.currency AND a.partition_id=t.partition_id
                ) THEN 'INVALID_DEBIT'
           END AS issue
      FROM page p
      LEFT JOIN LATERAL (
          SELECT tx_id, kind, state, request_hash, debit_account, currency, partition_id
            FROM tx_registry WHERE tx_id=p.tx_id LIMIT 1
      ) t ON true
), report AS (
    SELECT issue AS status, action_id, tx_id, NULL::bigint AS scanned, NULL::boolean AS more
      FROM checked WHERE issue IS NOT NULL
    UNION ALL
    SELECT 'PAGE', (SELECT action_id FROM page ORDER BY action_id DESC LIMIT 1), NULL::uuid,
           (SELECT count(*) FROM page), (SELECT count(*) > 1000 FROM candidates)
)
SELECT status, action_id, tx_id, scanned, more
  FROM report ORDER BY status='PAGE', action_id;
COMMIT;
