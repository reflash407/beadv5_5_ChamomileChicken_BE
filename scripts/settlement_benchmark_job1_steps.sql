SELECT coalesce(json_agg(
    json_build_object(
        'name', step.step_name,
        'status', step.status,
        'elapsed_ms', round(extract(epoch FROM step.end_time - step.start_time) * 1000)::bigint,
        'created_ms', round(extract(epoch FROM step.create_time) * 1000)::bigint,
        'started_ms', round(extract(epoch FROM step.start_time) * 1000)::bigint,
        'read_count', step.read_count,
        'write_count', step.write_count
    ) ORDER BY step.step_execution_id
), '[]'::json)
FROM public.batch_step_execution AS step
JOIN public.batch_job_execution AS execution USING (job_execution_id)
JOIN public.batch_job_instance AS instance USING (job_instance_id)
JOIN public.batch_job_execution_params AS parameter USING (job_execution_id)
WHERE instance.job_name = :'job_name'
  AND parameter.parameter_name = 'runId'
  AND parameter.parameter_value = :'run_id';
