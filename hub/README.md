# MCP Studio hub

One remote MCP server that all of Celestial's AIs connect to (Claude, ChatGPT, Grok, Kimi, Gemini, ...).
They share one memory and one project board, so nothing has to be repeated between them.

- `supabase/migrations/001_mcp_studio_hub.sql` — tables: apps, goals, posts, memory, history (back button).
- `supabase/functions/studio-mcp/index.ts` — the MCP server (Streamable HTTP, stateless).

Connector URL to paste into each AI:
`https://<project-ref>.supabase.co/functions/v1/studio-mcp/<STUDIO_KEY>`

Tools: studio_briefing, remember, recall, forget, list_apps, get_app, upsert_app,
add_goal, set_goal_done, post, list_posts, resolve_post, summary, run_watcher, watcher_reports, history, undo.
The Watcher (runs every 15 min via migration 003, or on demand) reports new commits, failed builds and down links to the feed.
Every write is logged; `undo` reverts one change at a time without touching the others.
Deploy with verify_jwt off (the function checks STUDIO_KEY itself).
