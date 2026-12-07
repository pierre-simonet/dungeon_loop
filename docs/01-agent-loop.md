# 01 - The agent loop, through this code

## What an agent loop is
In an **agent loop** the model is in charge of the control flow. We give it a goal (the player's
input), a set of tools, and a history. It decides which tools to call and in which order. It reads
their results and decides when it is done. Our code never decides "now look around, then move".
It only:

1. sends the request,
2. executes the tools the model asked for and sends back their results,
3. stops when the model says it is done, or when a guardrail fires.

In a **workflow** (Phase 2), it is the reverse: our code decides the sequence of LLM calls.

## The loop: `runAgentTurn`
Everything is in [`agent/AgentLoop.kt`](../src/main/kotlin/dungeonloop/agent/AgentLoop.kt) (about 110
lines). One call is one player turn.

| Step | Where | What happens |
|---|---|---|
| 0 | `AgentLoop.kt:27` | The player's text is appended to the session's `Conversation` as a user message |
| guardrail | `AgentLoop.kt:37` | Session token budget checked **before** every call |
| 1 | `AgentLoop.kt:43`, `request()` at `:87` | Send the **system prompt + the whole history + all tool definitions**. Nothing is remembered server-side: every call resends everything |
| 2 | `AgentLoop.kt:50` | `stop_reason == tool_use`: the model wants tools |
| 2a | `AgentLoop.kt:57` | Append the assistant message **verbatim**: thinking blocks, text and every `tool_use` block |
| 2b | `AgentLoop.kt:60` | Execute **every** `tool_use`, in order, through `ToolRegistry.execute` (`Tools.kt:64`) |
| 2c | `AgentLoop.kt:63` | Append **one** user message containing all the `tool_result`s, matched by `tool_use_id`. Loop |
| 3 | `AgentLoop.kt:67` | `stop_reason == end_turn`: the text blocks are the narration |
| 4 | `AgentLoop.kt:73-82` | `max_tokens`, `refusal` and anything else (`pause_turn`, ...) end the turn explicitly |
| guardrail | `AgentLoop.kt:52` | Iteration cap: if the **last allowed call** still asks for tools, they are not run |

Design choices worth noticing:

- **Tools run sequentially, never concurrently.** The API allows several `tool_use` blocks in one
  response, and generic advice is to run them in parallel. Ours all mutate the same game state
  (`take_item` then `move_player` is not the same as the reverse), so they run in block order.
- **One user message for all results.** Splitting them into several messages is valid JSON, but it
  teaches the model to stop making parallel calls.
- **Append-only history.** `Conversation` (`Conversation.kt`) can only append. Sonnet 5.5 returns
  `thinking` blocks with a signature. The API checks that they come back unchanged, in an unchanged
  history. Editing an earlier message would invalidate them. That is also why our own content-block
  types have a `Thinking` variant, and why the adapter **throws** on a block type it does not know
  instead of dropping it (`AnthropicLlmClient.kt:159`).
- **Aborts leave a valid history.** The API requires every `tool_use` to be answered by a
  `tool_result` in the next user message. When a turn is aborted while the last response contains
  tool calls (iteration cap, `max_tokens`), `closeWithoutRunning` (`AgentLoop.kt:102`) appends the
  response and answers each call with `is_error: true, "Not executed: turn aborted by the harness
  (...)"`. A refused response is not kept. If the history then ends with a user message, the next
  player input is merged into it (`Conversation.appendUserText`) instead of creating two user
  messages in a row.

## Who decides what: the model proposes, the domain disposes
The model never changes the state. It *asks* through tools:

```
model: tool_use move_player {"location_id":"vault"}
  -> GameMasterTools (validates the JSON input: missing / mistyped args = error result)
  -> GameState.move(...)            domain rule, returns RuleResult (Change | RuleViolation)
  -> GameSession.apply(...)         the only place the state is replaced; emits state_changed
  -> tool_result {"ok":true,...}  or  is_error "'vault' is not adjacent to 'hall'. Exits from 'hall': cellar."
```

`ToolRegistry.execute` never throws. Unknown tools, bad arguments, rule violations and even
unexpected exceptions all become `tool_result`s with `is_error: true`. The error messages carry hints
(valid exits, visible items...) so the model can correct itself in the next iteration. That is the
point of returning errors instead of failing.

The sample world shows two kinds of obstacles:
- **Mechanical**: the vault's iron door. The domain refuses `move_player(vault)` until the iron key
  has been used in the crypt. No prompt can get around it.
- **Narrative**: the goblin guarding the crypt stairs. Nothing in the domain stops the move. Only the
  GM's judgement (the system prompt, the goblin's facts, dice rolls, quest flags) enforces it. Watch
  how reliably it does so: this is the kind of gap the Phase 3 "rules lawyer" will check.

## What the history looks like after a turn
Shape of the conversation after one turn with one tool round trip. This comes from the
`a single tool call is executed...` test in `AgentLoopTest`. It is **not** a real trace:

```json
[
  {"role":"user","content":[{"type":"text","text":"look around"}]},
  {"role":"assistant","content":[
     {"type":"thinking","thinking":"<summary>","signature":"<opaque>"},
     {"type":"text","text":"Let me look."},
     {"type":"tool_use","id":"toolu_1","name":"look","input":{}}]},
  {"role":"user","content":[{"type":"tool_result","tool_use_id":"toolu_1","content":"{...}"}]},
  {"role":"assistant","content":[{"type":"text","text":"You see a door."}]}
]
```

### Excerpt from a real session
> **Pending.** No real API call has been made yet. After a first session, pick a turn from
> `traces/<file>.jsonl` (the `request.messages` of its last `llm_call`) and paste it here, together
> with the `/stats` output. See the `jq` one-liner in the README.

## How the context grows
Every call sends `system prompt + tool definitions + the whole history`. So:

- **Within a turn**, each tool round trip adds two messages (assistant + tool results). Call *k* of a
  turn re-reads everything calls 1..k-1 added.
- **Across turns**, nothing is ever dropped. Turn *n* starts with the full history of turns 1..n-1.
- The **input tokens per call** therefore grow steadily (watch the `in` column on each `[gm#k]` line,
  and `running totals`). The **total** input of a session grows roughly quadratically with its length,
  because the whole prefix is re-read on every call.
- The system prompt and the 9 tool schemas are a fixed overhead on every call.
- `/trace full` prints the messages actually sent, so you can watch the list grow.
- Levers (to measure, later): prompt caching (`dungeon.llm.prompt-caching=true`: cache reads are
  billed at 0.1x input), fewer tool round trips (e.g. `move_player` already returns the new location,
  so no `look_around` is needed after it), or summarising old turns (which would break append-only
  history, see above).

## Failure modes
### Handled by design (each one has a test in `AgentLoopTest` / `GameMasterToolsTest`)
| Failure | What happens |
|---|---|
| Tool call violates a rule (non-adjacent move, item not here...) | `is_error` result with hints; the model can retry |
| Unknown tool name | `is_error` listing the available tools |
| Missing or mistyped argument | `is_error` ("Missing required argument 'location_id'.") |
| Model keeps calling tools | Iteration cap (default 8): last calls are not run, turn aborted, history kept valid |
| Response cut by `max_tokens` (maybe mid `tool_use`) | Truncated calls are not run; turn aborted |
| `refusal` | Turn aborted with the category; refused output not kept |
| Unexpected stop reason (`pause_turn`, ...) | Turn aborted, raw reason shown |
| API error, network error, missing key | Turn aborted with the error; history still valid; next turn works |
| Session too expensive | Token budget checked before every call |

### To watch for in real play (fill in after sessions)
- The GM **narrating a change without a successful tool call** ("you grab the sword", but no
  `take_item`). The system prompt forbids it, but nothing in the code enforces it: compare the
  narration with the `* state` lines.
- The GM inventing ids instead of using those returned by tools (shows up as `is_error`, then a retry).
- Redundant reads (`look_around` / `get_player` every turn) inflating the context.
- The narrative goblin gate being ignored or enforced inconsistently.
- *(observed:)* ...
