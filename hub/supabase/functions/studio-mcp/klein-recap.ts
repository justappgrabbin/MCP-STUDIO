// Written recap built from Celestial's own Klein tools (unmodified, see klein/SOURCE.md):
//   DISEMINER  — reads every post into its distributional space, extracts claims per author,
//                and cross-references them across authors (supports / contradictions).
//   Outline Paraphraser — realizes the hub's events (as semantic triples) entity-led per participant.
// This file only translates hub rows into the tools' inputs and joins their outputs.
// @ts-nocheck — the vendored tools are plain JS.
import { OutlineParaphraserAutomaton } from "./klein/src/klein-source-tools.mjs";
import { DiseminerAutomaton } from "./klein/authorities/execution-spine/src/pure-synthia/automata/tools/tool-15-diseminer.js";

export type HubEvent = {
  who: string;          // participant name as stored ("Celestial", "Claude", "Watcher", ...)
  relation: string;     // verb phrase, e.g. "reported", "flagged a problem with MCP Studio:"
  object: string;       // what it was about (already clipped)
  time: number;         // epoch ms
  text?: string;        // full post text for DISEMINER
};

// DISEMINER takes a sentence's first token as its subject; leading articles/determiners
// would make every sentence about "the". Strip them from the input (the tool itself is untouched).
const forDiseminer = (text: string) =>
  text.replace(/^\s*\[[^\]]*\]\s*/, "").replace(/(^|[.!?]\s+)(the|a|an|this|that|these|those|our|my|your|its|their)\s+/gi, "$1");

const display = (who: string) => (who === "Celestial" ? "You" : who === "Watcher" ? "The watcher" : who);

export function kleinRecap(events: HubEvent[]): { participants: { who: string; text: string; coverage: unknown }[]; agreements: string[]; disagreements: string[] } {
  // ---- DISEMINER: observe all text, extract claims per author, cross-reference across authors
  const dis = new DiseminerAutomaton();
  // Only participants' own words are claims; the watcher's system reports are not.
  const withText = events.filter((e) => e.who !== "Watcher" && e.text && e.text.trim().length > 0);
  for (const e of withText) dis.run({ operation: "observe", text: forDiseminer(e.text!) });
  const original = new Map<string, string>(); // stripped sentence -> sentence as written
  for (const e of withText) for (const sent of e.text!.split(/[.!?]+/).map((x) => x.trim()).filter(Boolean)) original.set(forDiseminer(sent).trim(), sent);
  const said = (c: any) => original.get(String(c.text).trim()) ?? c.text;
  const claims: any[] = [];
  for (const e of withText) {
    const out = dis.run({ operation: "extract", text: forDiseminer(e.text!), source: e.who }).output;
    for (const c of out.claims) claims.push(c);
  }
  dis.ownedState.crossReferenceClaims(claims); // the engine's own cross-reference, across every author at once
  const byId = new Map(claims.map((c) => [c.id, c]));
  const pairKey = (a: any, b: any) => [a.id, b.id].sort().join("|");
  const seenA = new Set<string>(), seenD = new Set<string>(); // by claim pair, then by rendered line
  const agreements: string[] = [], disagreements: string[] = [];
  for (const c of claims) {
    for (const id of c.supports) {
      const o = byId.get(id);
      if (!o || o.source === c.source || seenA.has(pairKey(c, o))) continue;
      seenA.add(pairKey(c, o));
      const line = `${display(c.source)} and ${display(o.source)} agree on "${c.subject} ${c.predicate}": "${said(c)}" / "${said(o)}".`;
      if (!agreements.includes(line)) agreements.push(line);
    }
    for (const id of c.contradictions) {
      const o = byId.get(id);
      if (!o || o.source === c.source || seenD.has(pairKey(c, o))) continue;
      seenD.add(pairKey(c, o));
      const line = `${display(c.source)} and ${display(o.source)} disagree about "${c.subject}": "${said(c)}" vs "${said(o)}".`;
      if (!disagreements.includes(line)) disagreements.push(line);
    }
  }

  // ---- Outline Paraphraser: one entity-led realization per participant
  const triples = events.map((e, i) => ({ id: String(i), subject: display(e.who), relation: e.relation, object: e.object, time: e.time }));
  const names = [...new Set(events.map((e) => e.who))]
    .sort((a, b) => (a === "Celestial" ? -1 : b === "Celestial" ? 1 : a === "Watcher" ? 1 : b === "Watcher" ? -1 : a.localeCompare(b)));
  const participants = names.map((who) => {
    const own = triples.filter((t) => t.subject === display(who));
    const para = new OutlineParaphraserAutomaton();
    const out = para.run({ triples: own, mode: "entity-led", entity: display(who) }).output;
    return { who, text: out.text, coverage: out.coverage };
  });
  return { participants, agreements, disagreements };
}
