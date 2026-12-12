-- Runs the watcher every 15 minutes. Replace <PROJECT_REF> and <STUDIO_KEY> before applying.
create extension if not exists pg_cron;
create extension if not exists pg_net;
select cron.schedule('mcp-studio-watcher', '*/15 * * * *', $$
  select net.http_post(
    url := 'https://<PROJECT_REF>.supabase.co/functions/v1/studio-mcp/<STUDIO_KEY>?run=watch',
    headers := '{"Content-Type":"application/json"}'::jsonb,
    body := '{}'::jsonb
  );
$$);
