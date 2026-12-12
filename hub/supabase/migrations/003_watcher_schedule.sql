-- Runs the watcher every 15 minutes (applied live on SynthAi Foundry Official).
create extension if not exists pg_cron;
create extension if not exists pg_net;
select cron.schedule('mcp-studio-watcher', '*/15 * * * *', $$
  select net.http_post(
    url := 'https://leisphnjslcuepflefri.supabase.co/functions/v1/studio-mcp/' || (select v from public.studio_config where k = 'studio_key') || '?run=watch',
    headers := '{"Content-Type":"application/json"}'::jsonb,
    body := '{}'::jsonb
  );
$$);
