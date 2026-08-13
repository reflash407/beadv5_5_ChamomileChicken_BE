-- Run on a freshly seeded benchmark database, apart from Job 1 timing.
SELECT count(*) AS sample_count,
       md5(string_agg(id::text, ',' ORDER BY occurred_at, id)) AS sample_id_hash,
       string_agg(quote_literal(id), ',' ORDER BY occurred_at, id) AS sample_ids
FROM (
    SELECT id, occurred_at
    FROM public.settlement_targets
    WHERE settlement_month = :'month' AND target_type = 'PAYMENT'
      AND calculation_status = 'PENDING'
    ORDER BY occurred_at, id
    LIMIT :sample_rows
) AS sample
\gset

CHECKPOINT;

BEGIN;
SELECT pg_current_xact_id()::xid AS update_xid, pg_current_wal_insert_lsn() AS start_lsn \gset

EXPLAIN (ANALYZE, BUFFERS, WAL, FORMAT JSON)
UPDATE public.settlement_targets
SET calculation_status = 'CALCULATED',
    calculation_failed_reason = NULL,
    calculation_completed_at = :'completed_at'::timestamp,
    updated_at = :'completed_at'::timestamp
WHERE id IN (:sample_ids);

SELECT pg_current_wal_insert_lsn() AS end_lsn \gset
COMMIT;

WITH target_relations AS (
    SELECT c.relname AS relation, c.relkind AS relation_kind, pg_relation_filenode(c.oid) AS filenode,
           coalesce(nullif(c.reltablespace, 0), d.dattablespace) AS tablespace, d.oid AS database_oid
    FROM pg_class AS c
    CROSS JOIN pg_database AS d
    WHERE d.datname = current_database()
      AND (c.oid = 'public.settlement_targets'::regclass OR c.oid IN (
          SELECT indexrelid FROM pg_index WHERE indrelid = 'public.settlement_targets'::regclass
      ))
), records AS (
    SELECT r.relation, b.resource_manager, b.record_type, b.start_lsn,
           max(b.record_length) AS record_bytes, count(*) FILTER (WHERE b.block_fpi_length > 0) AS fpi_count,
           sum(b.block_fpi_length) AS fpi_bytes
    FROM pg_get_wal_block_info(:'start_lsn', :'end_lsn', false) AS b
    JOIN target_relations AS r ON (r.tablespace, r.database_oid, r.filenode)
        = (b.reltablespace, b.reldatabase, b.relfilenode)
    WHERE b.xid = :'update_xid'::xid
    GROUP BY r.relation, b.resource_manager, b.record_type, b.start_lsn
), totals AS (
    SELECT r.relation, r.relation_kind, w.resource_manager, w.record_type,
           count(w.start_lsn) AS wal_records, coalesce(sum(w.record_bytes), 0) AS wal_record_bytes,
           coalesce(sum(w.fpi_count), 0) AS wal_fpi, coalesce(sum(w.fpi_bytes), 0) AS wal_fpi_bytes
    FROM target_relations AS r
    LEFT JOIN records AS w USING (relation)
    GROUP BY r.relation, r.relation_kind, w.resource_manager, w.record_type
)
SELECT json_build_object(
    'sample_id_hash', :'sample_id_hash', 'sample_rows', :sample_count,
    'updated_rows', (SELECT count(*) FROM public.settlement_targets
                     WHERE id IN (:sample_ids) AND calculation_status = 'CALCULATED'),
    'start_lsn', :'start_lsn', 'end_lsn', :'end_lsn', 'xid', :'update_xid',
    'relations', (SELECT json_agg(t ORDER BY relation, resource_manager, record_type) FROM totals AS t)
);
