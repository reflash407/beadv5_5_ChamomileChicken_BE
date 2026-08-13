BEGIN READ ONLY;
SET LOCAL stats_fetch_consistency = 'snapshot';

SELECT json_build_object(
    'captured_at', clock_timestamp(),
    'server_started_at', pg_postmaster_start_time(),
    'wal_position_bytes', pg_wal_lsn_diff(pg_current_wal_insert_lsn(), '0/0'),
    'wal_directory_bytes', (SELECT coalesce(sum(size), 0) FROM pg_ls_waldir()),
    'max_wal_size_bytes', pg_size_bytes(current_setting('max_wal_size')),
    'wal', (SELECT row_to_json(w) FROM pg_stat_wal AS w),
    'bgwriter', (SELECT row_to_json(b) FROM pg_stat_bgwriter AS b),
    'io', (SELECT json_agg(i ORDER BY i.backend_type, i.object, i.context) FROM pg_stat_io AS i),
    'statements_info', (SELECT row_to_json(s) FROM pg_stat_statements_info AS s),
    'tables', (SELECT json_agg(t ORDER BY t.relname) FROM pg_stat_user_tables AS t WHERE t.schemaname = 'public'),
    'target_heap', (
        SELECT json_build_object('bytes', pg_relation_size(c.oid), 'options', c.reloptions)
        FROM pg_class AS c WHERE c.oid = 'public.settlement_targets'::regclass
    ),
    'indexes', (
        SELECT json_agg(row_to_json(i) ORDER BY i.indexname)
        FROM (
            SELECT s.indexrelname AS indexname, s.relname AS tablename, s.idx_scan, s.idx_tup_read, s.idx_tup_fetch,
                   pg_relation_size(s.indexrelid) AS bytes, pg_get_indexdef(s.indexrelid) AS definition,
                   EXISTS (
                       SELECT 1 FROM pg_constraint AS c
                       WHERE c.conindid = s.indexrelid AND c.contype IN ('p', 'u', 'x')
                   ) AS backs_constraint
            FROM pg_stat_user_indexes AS s
            WHERE s.schemaname = 'public'
        ) AS i
    ),
    'settings', (
        SELECT json_object_agg(name, current_setting(name))
        FROM unnest(ARRAY[
            'server_version', 'TimeZone', 'shared_buffers', 'work_mem', 'effective_cache_size',
            'max_connections', 'checkpoint_timeout', 'checkpoint_completion_target', 'log_checkpoints',
            'max_wal_size', 'wal_buffers', 'wal_compression',
            'synchronous_commit', 'fsync', 'full_page_writes', 'wal_sync_method', 'autovacuum',
            'jit', 'track_io_timing', 'track_wal_io_timing', 'pg_stat_statements.max'
        ]) AS settings(name)
    ),
    'statements', (
        SELECT coalesce(json_agg(s ORDER BY s.queryid, s.toplevel), '[]'::json)
        FROM (
            SELECT queryid::text, toplevel, query, calls, rows, total_exec_time,
                   shared_blks_hit, shared_blks_read, shared_blks_dirtied, shared_blks_written,
                   temp_blks_read, temp_blks_written, blk_read_time, blk_write_time,
                   wal_records, wal_fpi, wal_bytes, jit_functions, jit_generation_time,
                   jit_inlining_time, jit_optimization_time, jit_emission_time
            FROM pg_stat_statements
            WHERE dbid = (SELECT oid FROM pg_database WHERE datname = current_database())
              AND userid = (SELECT oid FROM pg_roles WHERE rolname = current_user)
        ) AS s
    )
);
COMMIT;
