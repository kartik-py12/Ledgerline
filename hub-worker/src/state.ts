/**
 * The §10 state matrix. The worker reports the states it can know (`agent.state`); the phone
 * derives the transport states (it is the only side that knows when the Mac is unreachable).
 * The copy table lists every state with the phone and watch strings, so both clients render the
 * same words; the phone builder can take it verbatim.
 */
import type { Route } from "./ipc/protocol.js";
import type { SupervisorStatus } from "./agent/supervisor.js";
import { clockLabel } from "./util/tz.js";

export const STATES = [
  "not_set_up", "off", "connecting", "connected_lan", "connected_relay", "away_lan_only", "mac_unreachable",
  "relay_unreachable", "syncing", "agent_starting", "busy", "usage_limited", "budget_paused", "auth_needed",
  "degraded_voice", "degraded_web", "version_mismatch", "revoked", "agent_error",
] as const;
export type UiState = (typeof STATES)[number];

/** Who can detect each state. "worker" states arrive in agent.state; "phone" states the phone derives. */
export const DETECTED_BY: Record<UiState, "worker" | "phone" | "hub"> = {
  not_set_up: "phone",
  off: "worker",
  connecting: "phone",
  connected_lan: "worker",
  connected_relay: "worker",
  away_lan_only: "phone",
  mac_unreachable: "phone",
  relay_unreachable: "phone",
  syncing: "worker",
  agent_starting: "worker",
  busy: "worker",
  usage_limited: "worker",
  budget_paused: "worker",
  auth_needed: "worker",
  degraded_voice: "hub",
  degraded_web: "worker",
  version_mismatch: "hub",
  revoked: "hub",
  agent_error: "worker",
};

export interface StateCopy {
  phone: string;
  watch: string | null;
  stillWorks: string;
}

/** Copy from the §10 table. `{until}` is replaced with a local time ("4:30 PM"). */
export const STATE_COPY: Record<UiState, StateCopy> = {
  not_set_up: { phone: "Connect your Mac", watch: null, stillWorks: "Everything except AI" },
  off: { phone: "Mac AI is off", watch: null, stillWorks: "Everything except AI" },
  connecting: { phone: "Connecting to your Mac", watch: null, stillWorks: "All" },
  connected_lan: { phone: "On home Wi-Fi", watch: "•", stillWorks: "All" },
  connected_relay: { phone: "Via your relay", watch: "•", stillWorks: "All" },
  away_lan_only: { phone: "AI works on home Wi-Fi", watch: "At home only", stillWorks: "Local features; queued asks" },
  mac_unreachable: { phone: "Mac asleep or off", watch: "Mac asleep", stillWorks: "Local + last insights" },
  relay_unreachable: { phone: "Relay down, trying Wi-Fi", watch: null, stillWorks: "Local" },
  syncing: { phone: "Syncing changes", watch: null, stillWorks: "All; answers wait for sync end" },
  agent_starting: { phone: "Waking the assistant", watch: "One sec", stillWorks: "Asks queue" },
  busy: { phone: "Answering another question first", watch: "Busy, one moment", stillWorks: "Asks queue (max 5)" },
  usage_limited: { phone: "AI resting until {until}", watch: "Resting till {until}", stillWorks: "Local + last insights" },
  budget_paused: { phone: "Daily AI limit reached", watch: "Daily limit reached", stillWorks: "Local" },
  auth_needed: { phone: "Mac needs a Claude sign-in: run `ledgerline-worker set-token` on the Mac", watch: "Fix on Mac", stillWorks: "Local" },
  degraded_voice: { phone: "Mic uses on-device recognition", watch: null, stillWorks: "Text asks" },
  degraded_web: { phone: "Couldn't check prices online", watch: null, stillWorks: "Ledger answers" },
  version_mismatch: { phone: "Update Ledgerline on the Mac, then run `wristline apps restart ledgerline`", watch: "Update needed", stillWorks: "Local" },
  revoked: { phone: "This Mac forgot this phone. Pair again", watch: null, stillWorks: "Local" },
  agent_error: { phone: "Assistant stopped on the Mac (see the hub log)", watch: null, stillWorks: "Local" },
};

export interface AgentStateMsg {
  t: "agent.state";
  state: UiState;
  /** Epoch ms when a timed state ends (usage_limited, budget_paused). */
  until: number | null;
  untilLabel: string | null;
  /** Asks waiting (excluding the one in flight). */
  queue: number;
  inFlightFrom: "phone" | "watch" | "job" | null;
  route: Route | null;
  phone: string;
  watch: string | null;
  detail: string | null;
  epoch: number;
  usageToday: SupervisorStatus["usageToday"];
  asOf: number;
}

export interface WorkerFacts {
  off: boolean;
  tokenMissing: boolean;
  syncing: boolean;
  webDegraded: boolean;
  route: Route | null;
  zone: string;
  now: number;
}

/** Picks the single state to show, most important first. */
export function deriveState(f: WorkerFacts, s: SupervisorStatus | null): AgentStateMsg {
  let state: UiState;
  let detail = s?.detail ?? null;
  if (f.off) state = "off";
  else if (f.tokenMissing) {
    state = "auth_needed";
    detail = "no Claude token stored for the assistant";
  } else if (!s) state = "agent_starting";
  else if (s.phase === "agent_error") state = "agent_error";
  else if (s.phase === "auth_needed") state = "auth_needed";
  else if (s.phase === "usage_limited") state = "usage_limited";
  else if (s.phase === "budget_paused") state = "budget_paused";
  else if (f.syncing) state = "syncing";
  else if (s.phase === "starting") state = "agent_starting";
  else if (s.phase === "busy" && (s.queue > 0 || s.inFlightFrom === "job")) state = "busy";
  else if (f.webDegraded) state = "degraded_web";
  else state = f.route === "relay" ? "connected_relay" : "connected_lan";
  const until = s?.until ?? null;
  const untilLabel = until ? clockLabel(until, f.zone) : null;
  const copy = STATE_COPY[state];
  const fill = (t: string | null) => (t && untilLabel ? t.replace("{until}", untilLabel) : t?.replace(" until {until}", "").replace(" till {until}", "") ?? null);
  return {
    t: "agent.state",
    state,
    until,
    untilLabel,
    queue: s?.queue ?? 0,
    inFlightFrom: s?.inFlightFrom ?? null,
    route: f.route,
    phone: fill(copy.phone)!,
    watch: fill(copy.watch),
    detail,
    epoch: s?.epoch ?? 0,
    usageToday: s?.usageToday ?? { asks: 0, jobs: 0, inputTokens: 0, outputTokens: 0, costUsd: 0 },
    asOf: f.now,
  };
}
