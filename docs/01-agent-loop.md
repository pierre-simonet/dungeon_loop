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
  instead of dropping it (`AnthropicLlmClient.kt:164`). The same property keeps prompt caching
  effective (see [Prompt caching](#prompt-caching-on-by-default)).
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
- **Narrative**: the goblin guarding the crypt stairs. Nothing in the domain stops the move, even
  with `give_item`: giving Snikt the coin removes it from the inventory, but `move_player(crypt)` is
  allowed with or without it. Only the GM's judgement (the system prompt, the goblin's facts, dice
  rolls, quest flags) enforces the gate. Watch how reliably it does so: this is the kind of gap the
  Phase 3 "rules lawyer" will check.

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
Session A, `traces/20261209-120735.jsonl` (2026-12-09). It predates `give_item`: the GM had 9 tools,
prompt caching was off and prices were still 0. Turn 5 of 6 takes place in the ruined chapel, where
Snikt the goblin stands. The player types "I offer the goblin my silver coin to let me pass", and the
turn takes 4 calls. Below is the `request.messages` of the 4th call (`gm#4`) from the turn's user
message onward (the 16 earlier messages are turns 1-4), then that call's response. **Abridged**: long
`tool_result` contents are cut with `…` and the thinking signature is replaced.

```json
[
  {"role":"user","content":[{"type":"text","text":"I offer the goblin my silver coin to let me pass"}]},
  {"role":"assistant","content":[
     {"type":"tool_use","id":"toolu_01MpdnsFw8rWLLKc7u3phVx9","name":"talk_to_npc",
      "input":{"npc_id":"snikt","message":"I offer you this silver coin to let me pass down the stairs."}}]},
  {"role":"user","content":[
     {"type":"tool_result","tool_use_id":"toolu_01MpdnsFw8rWLLKc7u3phVx9",
      "content":"{\"npc\":\"Snikt the goblin\",\"persona\":\"A scrawny, greedy goblin … loves shiny things.\",\"facts\":[…,\"Snikt lets anyone pass for something shiny, like a silver coin.\",…],…}",
      "is_error":false}]},
  {"role":"assistant","content":[
     {"type":"thinking","thinking":"I'm weighing whether to use the item on the goblin to get coin from it.\n\n","signature":"<opaque>"},
     {"type":"tool_use","id":"toolu_01A7Cg4tpaa5wMo5LuAQbqzS","name":"use_item",
      "input":{"item_id":"silver_coin","target":"Snikt the goblin"}}]},
  {"role":"user","content":[
     {"type":"tool_result","tool_use_id":"toolu_01A7Cg4tpaa5wMo5LuAQbqzS",
      "content":"{\"ok\":true,\"effect\":\"no mechanical effect\",…,\"inventory\":[{\"item_id\":\"lantern\",…},{\"item_id\":\"silver_coin\",…}],\"flags\":{}}",
      "is_error":false}]},
  {"role":"assistant","content":[
     {"type":"tool_use","id":"toolu_01Loz6AHBL62KveCHM6V61oQ","name":"set_quest_flag",
      "input":{"key":"snikt_bribed","value":"true"}}]},
  {"role":"user","content":[
     {"type":"tool_result","tool_use_id":"toolu_01Loz6AHBL62KveCHM6V61oQ",
      "content":"{\"ok\":true,\"flags\":{\"snikt_bribed\":\"true\"}}","is_error":false}]}
]
```
Response of `gm#4`, with stop reason `end_turn`:
```json
{"content":[{"type":"text","text":"Snikt's eyes go wide at the glint of the coin. He snatches it, bites it, and clutches it to his chest.\n\n\"Shiny, shiny! Snikt likes you, tall-thing. Snikt lets you pass.\" …"}]}
```

What it shows:
- **The loop at work.** The model chose every step: talk, use the coin, set a flag, narrate. Each
  `tool_use` is answered in the next user message by a `tool_result` with the same `tool_use_id`. The
  request still resends turns 1-4: 23 messages, 4,628 input tokens.
- **Thinking replayed.** The session's only thinking block (from `gm#2`) went back unchanged,
  signature included, in `gm#3`, `gm#4` and turn 6's call. The API accepted it all three times, which
  confirms that the append-only replay works.
- **The bug, visible in the trace.** The player wanted to hand the coin over, and no tool could do
  that, so the model improvised. `use_item` returned `"no mechanical effect"` (pure narration),
  `set_quest_flag` recorded the bribe, and the narration says Snikt "snatches it". Yet the
  `use_item` result two messages up still lists `silver_coin` in the inventory, and nothing removed
  it afterwards. The fix is `give_item` (see [Failure modes](#failure-modes)).

## How the context grows
Every call sends `system prompt + tool definitions + the whole history`. So:

- **Within a turn**, each tool round trip adds two messages (assistant + tool results). Call *k* of a
  turn re-reads everything calls 1..k-1 added.
- **Across turns**, nothing is ever dropped. Turn *n* starts with the full history of turns 1..n-1.
- The **input tokens per call** therefore grow steadily: in session A, from 2,104 to 4,824 over 6
  turns (table below). Watch the `in` figure on each `[gm#k]` line, and `running totals`.
- The **total** input of a session grows roughly quadratically with its length, because the whole
  prefix is re-read on every call. Session A used 46,464 input tokens over 13 calls, against 1,343
  output tokens.
- The system prompt and the 10 tool schemas are a fixed overhead on every call. A session's first
  call is little more than that: 2,104 tokens in session A (9 tools then) and 2,360 in session B
  (10 tools and one more prompt rule).
- `/trace full` prints the messages actually sent, so you can watch the list grow.
- Levers: prompt caching (on by default, below), fewer tool round trips (e.g. `move_player` already
  returns the new location, so no `look_around` is needed after it), or summarising old turns. The
  last one would break the append-only history, and with it both the cache and the thinking replay.

Session A, input tokens per call (all uncached, since caching was off):

| Turn | Player input | Calls | Input tokens per call |
|---|---|---|---|
| 1 | I look around | 2 | 2,104 / 2,331 |
| 2 | I pick up the lantern and the coin, then head into the forest | 2 | 2,491 / 3,134 |
| 3 | I offer the goblin my silver coin to let me pass | 2 | 3,273 / 3,493 |
| 4 | I'm heading east | 2 | 3,600 / 3,831 |
| 5 | I offer the goblin my silver coin to let me pass | 4 | 3,970 / 4,266 / 4,519 / 4,628 |
| 6 | exit | 1 | 4,824 |

### Prompt caching (on by default)
`dungeon.llm.prompt-caching: true` adds a top-level `cache_control` to every request
(`AnthropicLlmClient.kt:89`). This is automatic caching: the API moves the cache breakpoint to the
last block of each request. Each call therefore caches the whole prompt it sends, and the next call,
which starts with that same prompt, reads it back. Every call still sends everything: caching only
changes how the resent prefix is billed. An entry lives 5 minutes. Sonnet 5.5 caches prefixes of 512
tokens or more, and our fixed overhead alone is over 2,000.

**Reading the numbers.** The `in` figure on each `[gm#k]` line is the **total** input: uncached +
cache read + cache write (`Usage.totalInputTokens`, `LlmTypes.kt:116`). It is followed by
`(cache read X, write Y)` (`TerminalTracer.kt:76`). The `/stats` "input" column is the same total,
and `cache rd` / `cache wr` are parts of it. The JSONL keeps the three usage counts separately:
there, `inputTokens` is only the uncached remainder (2 to 4 tokens per call in session B).

**The healthy signature.** Session B, `traces/20261210-104832.jsonl` (2026-12-10, caching on, list
prices), plays "I look around" then "I take the lantern":

| Call | in (total) | cache read | cache write | out | cost |
|---|---|---|---|---|---|
| turn 1, gm#1 | 2,360 | 0 | 2,356 | 26 | $0.0062 |
| turn 1, gm#2 | 2,587 | 2,356 | 229 | 140 | $0.0022 |
| turn 2, gm#1 | 2,737 | 2,585 | 148 | 51 | $0.0011 |
| turn 2, gm#2 | 2,881 | 2,733 | 146 | 61 | $0.0013 |

- The first call costs **more** than it would uncached ($0.0062 instead of $0.0050). Its prefix
  (tools, system prompt, first message) is written to the cache at 1.25x the input price.
- Every later call reads almost the whole previous prompt and writes only the delta: the previous
  response plus the new tool results or player input.
- `/stats` for the session: 4 calls, input 10,565 (cache rd 7,674, cache wr 2,879), output 278,
  $0.0108. Without caching the same tokens would cost about $0.0239 (10,565 x $2 + 278 x $10 per
  million).

**Session A at today's prices.** Uncached, session A costs about **$0.11**: $0.093 of input (46,464
tokens at $2 per million) and $0.013 of output. Input is about 87% of the bill. With caching, an
**estimate**:

| Part | Tokens | Price per million | Cost |
|---|---|---|---|
| Cache writes: about the final prompt | 4,824 | $2.50 | $0.012 |
| Cache reads: the rest of the input | 41,640 | $0.10 | $0.004 |
| Output (unchanged) | 1,343 | $10 | $0.013 |
| **Total** | | | **≈ $0.03** |

This assumes that every call reads the previous call's entry. That fits this session: consecutive
calls started at most about a minute apart, well inside the 5-minute TTL.

**The 5-minute TTL.** Each read refreshes the entry, and the 5 minutes count from the start of the
call. A pause of more than 5 minutes between two turns (reading, thinking about your next move)
expires the entry. The next call then reads nothing and rewrites the whole prefix at 1.25x
(`cache read 0`, `write` close to `in`). After that, the pattern resumes.

**What would break caching.** The cache is a prefix match over tools, then the system prompt, then
the messages: one changed byte invalidates everything after it. Each of these would break it:
- editing or removing an earlier message (trimming old tool results, summarising old turns);
- a system prompt rebuilt per turn, e.g. one that includes the current state or a timestamp. Ours is
  built once per session (`GameMaster.kt:32`);
- adding, removing or rewording a tool mid-session;
- changing the effort, the thinking settings or the model mid-session (caches are per model).

This is the same append-only property the thinking blocks need: a history that only grows keeps both
the cache and the replayed signatures valid.

## Failure modes
### Handled by design (each one has a test in `AgentLoopTest`, `GameMasterToolsTest` or `GameStateRulesTest`)
| Failure | What happens |
|---|---|
| Tool call violates a rule (non-adjacent move, item not here...) | `is_error` result with hints; the model can retry |
| Unknown tool name | `is_error` listing the available tools |
| Missing or mistyped argument | `is_error` ("Missing required argument 'location_id'.") |
| `give_item` with the quest item, or to an NPC who is not here | `is_error` with a hint: "'moonstone' is needed for the quest and cannot be given away. Keep it and bring it to the quest's goal location instead." / "NPC 'snikt' is not in 'forest_path'. NPCs here: none." |
| Model keeps calling tools | Iteration cap (default 8): last calls are not run, turn aborted, history kept valid |
| Response cut by `max_tokens` (maybe mid `tool_use`) | Truncated calls are not run; turn aborted |
| `refusal` | Turn aborted with the category; refused output not kept |
| Unexpected stop reason (`pause_turn`, ...) | Turn aborted, raw reason shown |
| API error, network error, missing key | Turn aborted with the error; history still valid; next turn works |
| Session too expensive | Token budget checked before every call |

### Observed in real play
Session A (`traces/20261209-120735.jsonl`): 6 turns, 13 calls, 9 tool calls, no tool errors, no
aborts.

| Turn | What happened | Outcome |
|---|---|---|
| 2 | One response with 3 `tool_use` blocks: `take_item` lantern, `take_item` silver_coin, `move_player` forest_path | Run in block order, all results in one user message: as designed |
| 3 | "I offer the goblin my silver coin" on the forest path, where there is no goblin. The GM called `look_around`, then narrated "There's no goblin here… Your coin stays in your pocket" | It neither talked to an absent NPC nor invented a bribe |
| 5 | The coin handover ([excerpt above](#excerpt-from-a-real-session)): `use_item` gave "no mechanical effect", then came a `snikt_bribed` flag and "He snatches it". The coin stayed in the inventory | **Fixed**: `give_item` (`GameState.give`, `GameState.kt:76`). `use_item`'s description now points to it, and a prompt rule forbids narrating a handover without a successful `give_item` (`GameMasterPrompt.kt:14`) |
| 6 | A bare `exit` went to the GM as an action (one call, 4,824 input tokens). The narration claimed "Your progress is saved in the game state" (nothing is persisted) and "You carry the lantern" (the state also had the coin) | **Fixed in the REPL**: a bare `quit` / `exit` leaves like `/quit` (`Repl.kt:57`), while `exit the chapel` still goes to the GM. The false claims are another narration-vs-state mismatch |

- No invented ids: every id the GM used came from a tool result.
- Thinking appeared in 1 call of 13 (effort `medium`, adaptive thinking).
- At turn 6, the model went with its own turn-5 narration ("He snatches it") rather than the
  inventory in the `use_item` result, which still listed the coin. Once a narration drifts from the
  state, later turns build on the narration.
- `give_item` and the REPL fix close these two cases only. The general narration-vs-state gap
  remains: nothing in the code compares what the GM says with the state. That is what the Phase 3
  rules lawyer is for.

### Still to watch for
- The GM **narrating a change without a successful tool call** ("you grab the sword", but no
  `take_item`). The system prompt forbids it, but nothing in the code enforces it: compare the
  narration with the `* state` lines.
- Whether the GM actually calls `give_item` for a bribe: no session has offered an item since the fix.
- Voicing an NPC without `talk_to_npc`. At turn 4 the GM gave Snikt a line ("Snikt sees you") right
  after `move_player`, without the `talk_to_npc` call the prompt asks for.
- The GM inventing ids instead of using those returned by tools (shows up as `is_error`, then a retry).
- Redundant reads (`look_around` / `get_player` every turn) inflating the context. None in session A:
  the GM looked only when asked to (turn 1) or when the goblin's presence was in doubt (turn 3).
- The narrative goblin gate: nobody has yet tried to go down the stairs without paying Snikt.
- Cache misses: `cache read 0` on any call but the first of a session means that the prefix changed
  or the entry expired.
