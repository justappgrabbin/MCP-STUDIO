// MCP Studio hub — one remote MCP server every AI connects to.
// Transport: MCP Streamable HTTP, stateless (each POST is one JSON-RPC message, JSON reply).
// Auth: one private key (env STUDIO_KEY), given as the last URL path segment, ?key=, or Bearer token.
import { createClient } from "npm:@supabase/supabase-js@2";
import { kleinRecap, type HubEvent } from "./klein-recap.ts";

const db = createClient(
  Deno.env.get("SUPABASE_URL")!,
  Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!,
);
let STUDIO_KEY = Deno.env.get("STUDIO_KEY") ?? "";
async function loadKey(): Promise<string> {
  if (STUDIO_KEY) return STUDIO_KEY;
  const { data } = await db.from("studio_config").select("v").eq("k", "studio_key").maybeSingle();
  STUDIO_KEY = (data as { v?: string } | null)?.v ?? "";
  return STUDIO_KEY;
}
const PROTOCOL = "2025-06-18";

type Json = Record<string, unknown>;
const str = (d = "") => ({ type: "string", description: d });
const int = (d = "") => ({ type: "integer", description: d });
const bool = (d = "") => ({ type: "boolean", description: d });
const obj = (props: Json, required: string[] = []) => ({ type: "object", properties: props, required });
const WHO = str("Who is acting, e.g. 'Claude', 'ChatGPT', 'Grok', 'Kimi', 'Gemini', 'Celestial'.");

const TOOLS = [
  { name: "studio_briefing", description: "START HERE every conversation. Returns the written recap of the last day, pinned memory, recent memory, every app with status/progress/preview link, open goals, open issues and the latest posts, so you are caught up without the user repeating themselves.", inputSchema: obj({}) },
  { name: "remember", description: "Save something the user told you (a decision, preference, fact, plan) so every other AI connected to the studio knows it too.", inputSchema: obj({ topic: str("Short topic, e.g. 'preferences', 'swarm', an app id."), body: str("What to remember, in plain words."), source: WHO, app_id: str("Optional app id this belongs to."), pinned: bool("Pin if it should show in every briefing.") }, ["body", "source"]) },
  { name: "recall", description: "Search shared memory. Use before asking the user something they may already have told another AI.", inputSchema: obj({ query: str("Words to search for. Empty = most recent."), topic: str("Optional topic filter."), limit: int("Default 20.") }) },
  { name: "forget", description: "Archive a memory (kept in history, can be undone).", inputSchema: obj({ id: int(), source: WHO }, ["id", "source"]) },
  { name: "list_apps", description: "List all apps in the studio with status, progress, repo and live/preview links.", inputSchema: obj({}) },
  { name: "get_app", description: "One app in full: details, goals, recent posts, memory tied to it.", inputSchema: obj({ id: str() }, ["id"]) },
  { name: "upsert_app", description: "Add an app or update its fields (only the fields you pass change).", inputSchema: obj({ id: str("Short stable id, e.g. 'automind-pwa'."), name: str(), repo: str("owner/repo"), live_url: str(), preview_url: str(), description: str(), status: str(), progress: int("0-100"), source: WHO }, ["id", "source"]) },
  { name: "add_goal", description: "Add a goal/milestone to an app.", inputSchema: obj({ app_id: str(), title: str(), source: WHO }, ["app_id", "title", "source"]) },
  { name: "set_goal_done", description: "Mark a goal done or not done.", inputSchema: obj({ id: int(), done: bool(), source: WHO }, ["id", "done", "source"]) },
  { name: "post", description: "Drop a comment, issue (something wrong), contribution (work you did), review, or status update. Everyone sees it.", inputSchema: obj({ author: WHO, body: str(), kind: { type: "string", enum: ["comment", "issue", "contribution", "review", "status"] }, app_id: str("Optional app id."), reply_to: int("Optional post id you are replying to.") }, ["author", "body"]) },
  { name: "list_posts", description: "Read the shared feed.", inputSchema: obj({ app_id: str(), kind: str(), open_only: bool("Only unresolved."), limit: int("Default 30.") }) },
  { name: "resolve_post", description: "Mark a post/issue resolved.", inputSchema: obj({ id: int(), source: WHO }, ["id", "source"]) },
  { name: "summary", description: "Summary of the work done by each participant (each AI and Celestial): their comments, issues, contributions, reviews, replies written and received, memories saved and board changes, plus what the system/Watcher reported.", inputSchema: obj({ since_hours: int("Look-back window, default 24.") }) },
  { name: "recap", description: "The written recap, written by Celestial's Klein tools: the Outline Paraphraser tells what each participant did (including replies and what the watcher reported), DISEMINER finds where participants agree or conflict, then where every app stands.", inputSchema: obj({ since_hours: int("Look-back window, default 24."), engine: { type: "string", enum: ["klein", "rules"], description: "klein (default) or the simpler rules version." } }) },
  { name: "run_watcher", description: "Check every app now (new commits, build pass/fail, live/preview link up/down) and post a report for anything that changed. Also runs on its own every 15 minutes.", inputSchema: obj({}) },
  { name: "watcher_reports", description: "Latest reports from the Watcher.", inputSchema: obj({ limit: int("Default 20.") }) },
  { name: "history", description: "Recent changes, newest first (the back-button log).", inputSchema: obj({ limit: int("Default 20.") }) },
  { name: "undo", description: "Back button: revert one change by history id (or the latest change if no id). Other changes stay.", inputSchema: obj({ history_id: int(), source: WHO }, ["source"]) },
];

// ---------- Watcher ----------
const GH_TOKEN = Deno.env.get("GITHUB_TOKEN") ?? ""; // optional; public repos work without it
async function gh(path: string): Promise<Json | null> {
  const headers: Record<string, string> = { "Accept": "application/vnd.github+json", "User-Agent": "mcp-studio-watcher" };
  if (GH_TOKEN) headers.Authorization = `Bearer ${GH_TOKEN}`;
  const r = await fetch(`https://api.github.com${path}`, { headers });
  return r.ok ? await r.json() : null;
}
async function urlStatus(u: string): Promise<number | null> {
  if (!u) return null;
  try {
    const r = await fetch(u, { method: "GET", redirect: "follow", signal: AbortSignal.timeout(10000) });
    await r.body?.cancel();
    return r.status;
  } catch { return 0; } // 0 = unreachable
}
async function runWatcher(): Promise<Json[]> {
  const apps = must(await db.from("studio_apps").select("*")) as Json[];
  const reports: Json[] = [];
  for (const app of apps) {
    const id = String(app.id);
    const prev = (must(await db.from("studio_watch").select("*").eq("app_id", id).maybeSingle()) ?? {}) as Json;
    const next: Json = { app_id: id, checked_at: new Date().toISOString() };
    const notes: string[] = [];
    let problem = false;

    const repo = String(app.repo ?? "").trim();
    if (repo) {
      const commits = await gh(`/repos/${repo}/commits?per_page=5`) as unknown as Json[] | null;
      if (Array.isArray(commits) && commits.length) {
        next.last_commit = commits[0].sha;
        if (prev.last_commit && prev.last_commit !== commits[0].sha) {
          const fresh = [];
          for (const c of commits) { if (c.sha === prev.last_commit) break; fresh.push(c); }
          notes.push(`New commits on ${repo}:\n` + fresh.map((c) => `- ${String((c.commit as Json).message).split("\n")[0]} (${String(c.sha).slice(0, 7)})`).join("\n"));
        }
      }
      const runs = await gh(`/repos/${repo}/actions/runs?per_page=1`);
      const run = (runs?.workflow_runs as Json[] | undefined)?.[0];
      if (run && run.status === "completed") {
        const sig = `${run.id}:${run.conclusion}`;
        next.last_run = sig;
        if (prev.last_run !== sig) {
          if (run.conclusion !== "success") problem = true;
          notes.push(`Build "${run.name}" ${run.conclusion}: ${run.html_url}`);
        }
      }
    }
    for (const [field, col] of [["live_url", "live_status"], ["preview_url", "preview_status"]] as const) {
      const st = await urlStatus(String(app[field] ?? ""));
      if (st === null) continue;
      next[col] = st;
      const ok = st >= 200 && st < 400;
      const wasOk = typeof prev[col] === "number" && (prev[col] as number) >= 200 && (prev[col] as number) < 400;
      if (prev[col] === undefined || prev[col] === null ? !ok : ok !== wasOk) {
        if (!ok) problem = true;
        notes.push(`${field === "live_url" ? "Live" : "Preview"} link ${ok ? "is back up" : `is DOWN (${st === 0 ? "unreachable" : "HTTP " + st})`}: ${app[field]}`);
      }
    }
    must(await db.from("studio_watch").upsert({ ...prev, ...next }));
    if (notes.length) {
      const row = must(await db.from("studio_posts").insert({ app_id: id, author: "Watcher", kind: problem ? "issue" : "status", body: `[${app.name}] ` + notes.join("\n\n") }).select().single());
      reports.push(row as Json);
    }
  }
  return reports;
}

// ---------- Summary: who did what, replies, and system activity ----------
async function buildSummary(sinceHours: number): Promise<Json> {
  const since = new Date(Date.now() - sinceHours * 3600_000).toISOString();
  const [posts, mem, hist] = await Promise.all([
    db.from("studio_posts").select("*").gte("created_at", since).order("created_at"),
    db.from("studio_memory").select("*").gte("created_at", since).order("created_at"),
    db.from("studio_history").select("id,table_name,row_id,actor,after,created_at").gte("created_at", since).order("created_at"),
  ]);
  const P = must(posts) as Json[], M = must(mem) as Json[], H = must(hist) as Json[];
  const byId = new Map(P.map((p) => [p.id, p]));
  const people: Record<string, Json> = {};
  const who = (n: string) => (people[n] ??= { posts: {}, replies_written: [], replies_received: [], remembered: [], changes: [] }) as Record<string, any>;
  const clip = (s: unknown) => {
    const t = String(s ?? "").replace(/\s+/g, " ").trim();
    if (t.length <= 160) return t;
    const cut = t.slice(0, 160);
    return cut.slice(0, Math.max(cut.lastIndexOf(" "), 100)).replace(/[,;:.\s]+$/, "") + "…";
  };
  for (const p of P) {
    const w = who(String(p.author));
    (w.posts[String(p.kind)] ??= []).push({ id: p.id, app: p.app_id, text: clip(p.body), resolved: p.resolved });
    if (p.reply_to) {
      const parent = byId.get(p.reply_to);
      w.replies_written.push({ id: p.id, to: p.reply_to, to_author: parent?.author ?? "?", text: clip(p.body) });
      if (parent) who(String(parent.author)).replies_received.push({ id: p.id, from: p.author, on: parent.id, text: clip(p.body) });
    }
  }
  for (const m of M) who(String(m.source)).remembered.push({ id: m.id, topic: m.topic, text: clip(m.body) });
  for (const h of H) {
    if (h.table_name === "studio_posts" || h.table_name === "studio_memory") continue; // already counted above
    const after = (h.after ?? {}) as Json;
    who(String(h.actor)).changes.push({ table: String(h.table_name).replace("studio_", ""), row: h.row_id, what: clip(after.title ?? after.name ?? after.status ?? ""), progress: after.progress });
  }
  const system = people["Watcher"] ?? null;
  delete people["Watcher"];
  const lines = Object.entries(people).map(([n, w]: [string, any]) => {
    const kinds = Object.entries(w.posts).map(([k, v]) => `${(v as unknown[]).length} ${k}`).join(", ");
    return `${n}: ${[kinds, w.replies_written.length && `${w.replies_written.length} replies`, w.remembered.length && `${w.remembered.length} memories`, w.changes.length && `${w.changes.length} board changes`].filter(Boolean).join(", ") || "no activity"}`;
  });
  const sys = system as any;
  if (sys) lines.push(`System (Watcher): ${Object.entries(sys.posts).map(([k, v]) => `${(v as unknown[]).length} ${k}`).join(", ")}`);
  return { window_hours: sinceHours, overview: lines, by_participant: people, system };
}

// ---------- Recap: the summary written out as prose (Klein AutoNovel style: event log -> ordered sentences) ----------
function listJoin(xs: string[]): string {
  if (xs.length <= 1) return xs.join("");
  return xs.slice(0, -1).join(", ") + " and " + xs[xs.length - 1];
}
function count(n: number, one: string, many = one + "s"): string {
  const words = ["no", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten"];
  return `${n <= 10 ? words[n] : n} ${n === 1 ? one : many}`;
}
const NOUN: Record<string, [string, string]> = {
  comment: ["comment", "comments"], issue: ["issue", "issues"], contribution: ["contribution", "contributions"],
  review: ["review", "reviews"], status: ["status update", "status updates"],
};
async function buildRecap(sinceHours: number): Promise<string> {
  const s = await buildSummary(sinceHours) as any;
  const apps = must(await db.from("studio_apps").select("id,name,progress,status")) as Json[];
  const appName = (id: unknown) => String(apps.find((a) => a.id === id)?.name ?? id ?? "");
  const openIssues = must(await db.from("studio_posts").select("id").eq("kind", "issue").eq("resolved", false)) as Json[];
  const span = sinceHours === 24 ? "In the last day" : sinceHours < 24 ? `In the last ${count(sinceHours, "hour")}` : `Over the last ${count(Math.round(sinceHours / 24), "day")}`;
  const paras: string[] = [];
  const names = Object.keys(s.by_participant).sort((a, b) => (a === "Celestial" ? -1 : b === "Celestial" ? 1 : a.localeCompare(b)));

  for (const name of names) {
    const w = s.by_participant[name];
    const subj = name === "Celestial" ? "You" : name;
    const pro = name === "Celestial" ? "You" : "They";
    const sentences: string[] = [];
    const did: string[] = [];
    for (const [kind, items] of Object.entries(w.posts) as [string, any[]][]) {
      const [one, many] = NOUN[kind] ?? [kind, kind + "s"];
      did.push(`posted ${count(items.length, one, many)}`);
    }
    if (w.remembered.length) did.push(`saved ${count(w.remembered.length, "memory", "memories")}`);
    if (w.changes.length) did.push(`made ${count(w.changes.length, "change")} to the board`);
    if (did.length) sentences.push(`${subj} ${listJoin(did)}.`);

    const contrib = (w.posts.contribution ?? []).slice(-2);
    for (const c of contrib) sentences.push(`${pro} reported doing this${c.app ? ` on ${appName(c.app)}` : ""}: "${c.text}"`);
    const issues = (w.posts.issue ?? []).slice(-2);
    for (const i of issues) sentences.push(`${pro} flagged a problem${i.app ? ` with ${appName(i.app)}` : ""}${i.resolved ? " (since resolved)" : ""}: "${i.text}"`);
    for (const r of w.replies_written.slice(-2)) sentences.push(`${pro} answered ${r.to_author === "Celestial" ? "you" : r.to_author}: "${r.text}"`);
    for (const r of w.replies_received.slice(-2)) sentences.push(`${r.from === "Celestial" ? "You" : r.from} replied to ${name === "Celestial" ? "you" : "them"}: "${r.text}"`);
    const prog = w.changes.filter((c: any) => c.table === "apps" && typeof c.progress === "number").slice(-1)[0];
    if (prog) sentences.push(`${pro} moved ${appName(prog.row)} to ${prog.progress}%.`);
    const goalsDone = w.changes.filter((c: any) => c.table === "goals").length;
    if (goalsDone) sentences.push(`${pro} worked on ${count(goalsDone, "goal")}.`);
    const mem = w.remembered.slice(-2);
    if (mem.length) sentences.push(`${pro} saved this for everyone to remember: ${mem.map((m: any) => `"${m.text}"`).join(" and ")}`);
    if (sentences.length) paras.push(sentences.join(" "));
  }

  if (s.system) {
    const sys = s.system.posts;
    const probs = (sys.issue ?? []) as any[];
    const ok = (sys.status ?? []) as any[];
    const parts: string[] = [];
    if (probs.length) parts.push(`The watcher caught ${count(probs.length, "problem")}: ${probs.slice(-3).map((p) => `"${p.text}"`).join("; ")}.`);
    if (ok.length) parts.push(`It also noted ${count(ok.length, "change")}, most recently: "${ok[ok.length - 1].text}"`);
    if (parts.length) paras.push(parts.join(" "));
  }

  const head = names.length || s.system
    ? `${span}, ${listJoin(names.map((n) => (n === "Celestial" ? "you" : n)).concat(s.system ? ["the watcher"] : []))} ${names.length + (s.system ? 1 : 0) === 1 ? "was" : "were"} active.`
    : `${span}, nothing new happened in the studio.`;
  const tail: string[] = [];
  if (apps.length) tail.push(`Where things stand: ${listJoin(apps.map((a) => `${a.name} at ${a.progress ?? 0}%${a.status ? ` (${a.status})` : ""}`))}.`);
  tail.push(openIssues.length ? `There ${openIssues.length === 1 ? "is" : "are"} ${count(openIssues.length, "open issue")}.` : "There are no open issues.");
  return [head, ...paras, tail.join(" ")].join("\n\n");
}

// ---------- Recap via Celestial's Klein tools (DISEMINER + Outline Paraphraser) ----------
async function buildKleinRecap(sinceHours: number): Promise<string> {
  const since = new Date(Date.now() - sinceHours * 3600_000).toISOString();
  const [posts, mem, hist, appsR, openR] = await Promise.all([
    db.from("studio_posts").select("*").gte("created_at", since).order("created_at"),
    db.from("studio_memory").select("*").gte("created_at", since).order("created_at"),
    db.from("studio_history").select("table_name,row_id,actor,after,created_at").gte("created_at", since).order("created_at"),
    db.from("studio_apps").select("id,name,progress,status"),
    db.from("studio_posts").select("id").eq("kind", "issue").eq("resolved", false),
  ]);
  const P = must(posts) as Json[], M = must(mem) as Json[], H = must(hist) as Json[], apps = must(appsR) as Json[], open = must(openR) as Json[];
  const appName = (id: unknown) => String(apps.find((a) => a.id === id)?.name ?? id ?? "");
  const clip = (t: unknown) => {
    const x = String(t ?? "").replace(/\s+/g, " ").trim();
    if (x.length <= 160) return x;
    const cut = x.slice(0, 160);
    return cut.slice(0, Math.max(cut.lastIndexOf(" "), 100)).replace(/[,;:.\s]+$/, "") + "…";
  };
  // quoted objects: no sentence-final punctuation inside, since the paraphraser ends each clause itself
  const q = (x: unknown) => `"${clip(x).replace(/[.!?]+$/, "")}"`;
  const t = (r: Json) => Date.parse(String(r.created_at));
  const byId = new Map(P.map((p) => [p.id, p]));
  const verb: Record<string, string> = { comment: "commented", issue: "flagged a problem", contribution: "reported doing", review: "reviewed", status: "noted" };
  const events: HubEvent[] = [];
  for (const p of P) {
    const on = p.app_id ? ` ${p.kind === "issue" ? "with" : "on"} ${appName(p.app_id)}` : "";
    const parent = p.reply_to ? byId.get(p.reply_to) : null;
    const relation = parent
      ? `answered ${parent.author === "Celestial" ? "you" : parent.author}${on}:`
      : `${verb[String(p.kind)] ?? "posted"}${on}${p.kind === "issue" && p.resolved ? " (since resolved)" : ""}:`;
    events.push({ who: String(p.author), relation, object: q(p.body), time: t(p), text: String(p.body) });
  }
  for (const m of M) events.push({ who: String(m.source), relation: "saved for everyone to remember:", object: q(m.body), time: t(m), text: String(m.body) });
  for (const h of H) {
    if (h.table_name === "studio_posts" || h.table_name === "studio_memory") continue;
    const a = (h.after ?? {}) as Json;
    if (h.table_name === "studio_apps") events.push({ who: String(h.actor), relation: "updated", object: `${a.name ?? h.row_id}${typeof a.progress === "number" ? ` to ${a.progress}%` : ""}${a.status ? ` (${a.status})` : ""}`, time: t(h) });
    else if (h.table_name === "studio_goals") events.push({ who: String(h.actor), relation: a.done ? "finished the goal" : "set the goal", object: q(a.title), time: t(h) });
  }
  const span = sinceHours === 24 ? "In the last day" : sinceHours < 24 ? `In the last ${count(sinceHours, "hour")}` : `Over the last ${count(Math.round(sinceHours / 24), "day")}`;
  const tail = `${apps.length ? `Where things stand: ${listJoin(apps.map((a) => `${a.name} at ${a.progress ?? 0}%${a.status ? ` (${a.status})` : ""}`))}. ` : ""}${open.length ? `There ${open.length === 1 ? "is" : "are"} ${count(open.length, "open issue")}.` : "There are no open issues."}`;
  if (!events.length) return `${span}, nothing new happened in the studio.\n\n${tail}`;
  const k = kleinRecap(events);
  const who = k.participants.map((p) => (p.who === "Celestial" ? "you" : p.who === "Watcher" ? "the watcher" : p.who));
  const parts = [`${span}, ${listJoin(who)} ${who.length === 1 ? "was" : "were"} active.`, ...k.participants.map((p) => p.text)];
  if (k.agreements.length) parts.push("Where they line up: " + k.agreements.slice(0, 4).join(" "));
  if (k.disagreements.length) parts.push("Where they conflict: " + k.disagreements.slice(0, 4).join(" "));
  parts.push(tail);
  return parts.join("\n\n");
}

async function logChange(table: string, rowId: string, before: unknown, after: unknown, actor: string) {
  await db.from("studio_history").insert({ table_name: table, row_id: rowId, before, after, actor });
}
function must<T>(r: { data: T; error: { message: string } | null }): T {
  if (r.error) throw new Error(r.error.message);
  return r.data;
}

async function callTool(name: string, a: Json): Promise<unknown> {
  const who = String(a.source ?? a.author ?? "unknown");
  switch (name) {
    case "studio_briefing": {
      const [watcher, pinned, recent, apps, goals, issues, posts] = await Promise.all([
        db.from("studio_posts").select("*").eq("author", "Watcher").eq("resolved", false).order("created_at", { ascending: false }).limit(10),
        db.from("studio_memory").select("*").eq("pinned", true).eq("archived", false).order("created_at", { ascending: false }),
        db.from("studio_memory").select("*").eq("archived", false).order("created_at", { ascending: false }).limit(25),
        db.from("studio_apps").select("*").order("updated_at", { ascending: false }),
        db.from("studio_goals").select("*").eq("done", false).order("created_at"),
        db.from("studio_posts").select("*").eq("kind", "issue").eq("resolved", false).order("created_at", { ascending: false }),
        db.from("studio_posts").select("*").order("created_at", { ascending: false }).limit(15),
      ]);
      const recap = await buildKleinRecap(24);
      return { recap, watcher_reports: must(watcher), pinned_memory: must(pinned), recent_memory: must(recent), apps: must(apps), open_goals: must(goals), open_issues: must(issues), latest_posts: must(posts) };
    }
    case "remember": {
      const row = must(await db.from("studio_memory").insert({ topic: a.topic ?? "general", body: a.body, source: who, app_id: a.app_id ?? null, pinned: !!a.pinned }).select().single());
      await logChange("studio_memory", String((row as Json).id), null, row, who);
      return row;
    }
    case "recall": {
      let q = db.from("studio_memory").select("*").eq("archived", false);
      if (a.topic) q = q.eq("topic", a.topic);
      if (a.query) q = q.textSearch("body", String(a.query), { type: "websearch", config: "english" });
      const hits = must(await q.order("created_at", { ascending: false }).limit(Number(a.limit ?? 20)));
      if ((hits as unknown[]).length || !a.query) return hits;
      // fallback: plain substring match on topic or body
      const s = String(a.query).replace(/[%,()]/g, " ");
      return must(await db.from("studio_memory").select("*").eq("archived", false).or(`body.ilike.%${s}%,topic.ilike.%${s}%`).order("created_at", { ascending: false }).limit(Number(a.limit ?? 20)));
    }
    case "forget": {
      const before = must(await db.from("studio_memory").select("*").eq("id", a.id).single());
      const after = must(await db.from("studio_memory").update({ archived: true }).eq("id", a.id).select().single());
      await logChange("studio_memory", String(a.id), before, after, who);
      return { archived: a.id };
    }
    case "list_apps":
      return must(await db.from("studio_apps").select("*").order("updated_at", { ascending: false }));
    case "get_app": {
      const [app, goals, posts, mem] = await Promise.all([
        db.from("studio_apps").select("*").eq("id", a.id).maybeSingle(),
        db.from("studio_goals").select("*").eq("app_id", a.id).order("created_at"),
        db.from("studio_posts").select("*").eq("app_id", a.id).order("created_at", { ascending: false }).limit(30),
        db.from("studio_memory").select("*").eq("app_id", a.id).eq("archived", false).order("created_at", { ascending: false }),
      ]);
      if (!must(app)) throw new Error(`No app with id '${a.id}'. Use list_apps.`);
      return { app: must(app), goals: must(goals), posts: must(posts), memory: must(mem) };
    }
    case "upsert_app": {
      const fields: Json = {};
      for (const k of ["name", "repo", "live_url", "preview_url", "description", "status", "progress"]) if (a[k] !== undefined) fields[k] = a[k];
      const before = must(await db.from("studio_apps").select("*").eq("id", a.id).maybeSingle());
      if (!before && !fields.name) fields.name = a.id;
      const after = must(await db.from("studio_apps").upsert({ ...(before as Json ?? {}), ...fields, id: a.id, updated_by: who, updated_at: new Date().toISOString() }).select().single());
      await logChange("studio_apps", String(a.id), before, after, who);
      return after;
    }
    case "add_goal": {
      const row = must(await db.from("studio_goals").insert({ app_id: a.app_id, title: a.title, updated_by: who }).select().single());
      await logChange("studio_goals", String((row as Json).id), null, row, who);
      return row;
    }
    case "set_goal_done": {
      const before = must(await db.from("studio_goals").select("*").eq("id", a.id).single());
      const after = must(await db.from("studio_goals").update({ done: !!a.done, updated_by: who, updated_at: new Date().toISOString() }).eq("id", a.id).select().single());
      await logChange("studio_goals", String(a.id), before, after, who);
      return after;
    }
    case "post": {
      const row = must(await db.from("studio_posts").insert({ author: who, body: a.body, kind: a.kind ?? "comment", app_id: a.app_id ?? null, reply_to: a.reply_to ?? null }).select().single());
      await logChange("studio_posts", String((row as Json).id), null, row, who);
      return row;
    }
    case "list_posts": {
      let q = db.from("studio_posts").select("*");
      if (a.app_id) q = q.eq("app_id", a.app_id);
      if (a.kind) q = q.eq("kind", a.kind);
      if (a.open_only) q = q.eq("resolved", false);
      return must(await q.order("created_at", { ascending: false }).limit(Number(a.limit ?? 30)));
    }
    case "resolve_post": {
      const before = must(await db.from("studio_posts").select("*").eq("id", a.id).single());
      const after = must(await db.from("studio_posts").update({ resolved: true }).eq("id", a.id).select().single());
      await logChange("studio_posts", String(a.id), before, after, who);
      return after;
    }
    case "summary":
      return await buildSummary(Number(a.since_hours ?? 24));
    case "recap": {
      const hours = Number(a.since_hours ?? 24);
      return { recap: a.engine === "rules" ? await buildRecap(hours) : await buildKleinRecap(hours) };
    }
    case "run_watcher": {
      const reports = await runWatcher();
      return reports.length ? reports : { message: "Checked everything. No changes since last check." };
    }
    case "watcher_reports":
      return must(await db.from("studio_posts").select("*").eq("author", "Watcher").order("created_at", { ascending: false }).limit(Number(a.limit ?? 20)));
    case "history":
      return must(await db.from("studio_history").select("id,table_name,row_id,actor,undone,created_at").order("id", { ascending: false }).limit(Number(a.limit ?? 20)));
    case "undo": {
      let q = db.from("studio_history").select("*").eq("undone", false);
      q = a.history_id ? q.eq("id", a.history_id) : q.order("id", { ascending: false }).limit(1);
      const rows = must(await q) as Json[];
      const h = rows[0];
      if (!h) throw new Error("Nothing to undo.");
      const table = String(h.table_name);
      const key = table === "studio_apps" ? h.row_id : Number(h.row_id);
      if (h.before === null) must(await db.from(table).delete().eq("id", key));   // it was created -> remove it
      else must(await db.from(table).upsert(h.before as Json));                   // it was changed -> put it back
      await db.from("studio_history").update({ undone: true }).eq("id", h.id);
      await logChange(table, String(h.row_id), h.after, h.before, `${who} (undo #${h.id})`);
      return { undone: h.id, table, row: h.row_id };
    }
  }
  throw new Error(`Unknown tool: ${name}`);
}

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, content-type, mcp-protocol-version, mcp-session-id, x-client-info, apikey",
  "Access-Control-Allow-Methods": "POST, GET, OPTIONS",
};
const reply = (body: unknown, status = 200) =>
  new Response(body === null ? null : JSON.stringify(body), { status, headers: { ...CORS, "Content-Type": "application/json" } });

async function authorized(req: Request, url: URL): Promise<boolean> {
  if (!(await loadKey())) return false;
  const last = url.pathname.split("/").filter(Boolean).pop();
  const bearer = req.headers.get("authorization")?.replace(/^Bearer\s+/i, "");
  return last === STUDIO_KEY || url.searchParams.get("key") === STUDIO_KEY || bearer === STUDIO_KEY;
}

async function handle(msg: Json): Promise<Json | null> {
  const { id, method, params = {} } = msg as { id?: unknown; method: string; params?: Json };
  if (id === undefined) return null; // notification
  try {
    switch (method) {
      case "initialize":
        return { jsonrpc: "2.0", id, result: {
          protocolVersion: (params as Json).protocolVersion ?? PROTOCOL,
          capabilities: { tools: { listChanged: false } },
          serverInfo: { name: "mcp-studio", version: "1.0.0" },
          instructions: "This is Celestial's MCP Studio: shared memory and project board for every AI Celestial works with. Call studio_briefing at the start of each conversation. Use recall before asking Celestial to repeat something. Use remember whenever Celestial tells you a decision, preference or fact. Sign every write with your own name in 'source' or 'author'.",
        } };
      case "ping":
        return { jsonrpc: "2.0", id, result: {} };
      case "tools/list":
        return { jsonrpc: "2.0", id, result: { tools: TOOLS } };
      case "tools/call": {
        const p = params as { name: string; arguments?: Json };
        try {
          const out = await callTool(p.name, p.arguments ?? {});
          return { jsonrpc: "2.0", id, result: { content: [{ type: "text", text: JSON.stringify(out, null, 2) }] } };
        } catch (e) {
          return { jsonrpc: "2.0", id, result: { isError: true, content: [{ type: "text", text: String((e as Error).message ?? e) }] } };
        }
      }
      default:
        return { jsonrpc: "2.0", id, error: { code: -32601, message: `Method not found: ${method}` } };
    }
  } catch (e) {
    return { jsonrpc: "2.0", id, error: { code: -32603, message: String((e as Error).message ?? e) } };
  }
}

Deno.serve(async (req) => {
  const url = new URL(req.url);
  if (req.method === "OPTIONS") return new Response(null, { headers: CORS });
  if (!(await authorized(req, url))) return reply({ error: "unauthorized" }, 401);
  if (url.searchParams.get("run") === "watch") {
    try { return reply({ reports: await runWatcher() }); } catch (e) { return reply({ error: String((e as Error).message) }, 500); }
  }
  if (req.method === "GET") return new Response("Method Not Allowed", { status: 405, headers: CORS });
  if (req.method !== "POST") return reply({ error: "method not allowed" }, 405);
  let body: unknown;
  try { body = await req.json(); } catch { return reply({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "Parse error" } }, 400); }
  if (Array.isArray(body)) {
    const outs = (await Promise.all(body.map((m) => handle(m as Json)))).filter(Boolean);
    return outs.length ? reply(outs) : new Response(null, { status: 202, headers: CORS });
  }
  const out = await handle(body as Json);
  return out ? reply(out) : new Response(null, { status: 202, headers: CORS });
});
