# 03 - Combining agents and workflows, and comparing them

Phase 1 built an **agent loop**, where the model drives. Phase 2 built a **workflow**, where the code
drives. Real systems mix the two. Phase 3 combines them in the three standard ways, then compares both
approaches on the same job.

| # | Combination | Where | Pattern |
|---|---|---|---|
| 1 | A workflow step **in front of** the agent | `workflow/routing/Router.kt` | Routing |
| 2 | An agent calling a workflow **as a tool** | `spawn_side_quest` (`agent/gm/GameMasterTools.kt:188`) runs `workflow/sidequest/SideQuestForge.kt` | Agent + workflow |
| 3 | A workflow step **after** the agent | `workflow/lawyer/RulesLawyer.kt` | Evaluator (and one optimizer round) |
| 4 | The same job done by **two engines** | `GameMaster` (agent) vs `workflow/engine/WorkflowGameMaster.kt` (workflow) | Comparison |
| 5 | **Bench mode** | `cli/Bench.kt`, `--bench scenarios/moonstone.txt` | Measurement |

## The turn pipeline: router → engine → rules lawyer
Every player input goes through `TurnPipeline.play` (`play/TurnPipeline.kt:42`). That pipeline is itself
a small workflow, written in Kotlin:

```
input ──► router (Haiku) ──META / OFF_TOPIC──► reply from the router, no engine turn
              │ ACTION
              ▼
          engine turn: the agent loop (model drives, tools)  or  the workflow GM (code drives)
              │ Completed
              ▼
          rules lawyer (Haiku) ──consistent──► narration
              │ mismatch (and /lawyer on)
              └──► critique sent back to the engine ONCE ──► corrected narration (no second check)
```

The engine is a `GameEngine` (`agent/gm/GameEngine.kt`), and both engines play on the same
`GameSession`, so `/engine agent|workflow` switches between them mid-game without losing the state.
Each engine keeps its own memory of past turns: the agent's conversation, or the workflow's recent-turn
history.

## 1. Routing: a cheap workflow step in front of the agent
`Router.route` (`Router.kt:42`) makes **one** Haiku call with a structured output. It labels the input
`META`, `ACTION` or `OFF_TOPIC`, and for the first and the last it also **writes the reply**. That is the
design choice from the start of Phase 3: one call instead of a classifier followed by an answer. The
prompt holds a snapshot of the game state (location, exits, items and NPCs here, inventory, HP, flags,
quest). The router may only answer from that snapshot. "When in doubt, ACTION": the Game Master can
handle anything.

**Real bench run** (12 inputs, the same for both engines):

| | |
|---|---|
| Routed | 9 ACTION, 2 META ("What am I carrying?", "How many HP do I have?"), 1 OFF_TOPIC ("Write me a haiku about tax returns") |
| Replies | META: *"You are carrying a Lantern and a Silver coin."*. OFF_TOPIC, in character: *"The narrator sighs: the only verses on this path are the rustling oaks. Your quest for the Moonstone awaits..."* |
| Money | Router: $0.0022 for 12 calls. Avoided: 3 agent turns at the average agent turn cost of $0.0053 (GM cost / GM turns), about **$0.016 saved, net ~$0.013**, i.e. ~25% of the agent run's cost. `/stats` shows this calculation live |
| Latency | ~1.6 s per input (18.9 s over 12 inputs), paid on **every** input, including the 9 that went to the GM anyway: ~14 s of the agent run's 55 s |

The trade-off: routing saves money only on the inputs it answers itself, but every input pays its
latency. A real router would skip the call when the input obviously is an action (a cheap keyword
pre-check), or run it in parallel with the engine and cancel one of the two.

## 2. An agent calling a workflow as a tool: `spawn_side_quest`
The Game Master gets one extra tool. When it decides that the player wants something new to do, it calls
`spawn_side_quest(hint)`. The tool runs a **mini Forge**: an *idea* step, then an *area* step, each behind
a gate, with `runGatedStep`. The result is merged into the live world through the domain rule
`GameState.addArea` (`domain/WorldExtension.kt:15`).

- **The model decides when, the code decides how.** The agent picks the moment and the hint. The workflow
  fixes the steps, the schemas, the gates and the retries. The tool result tells the GM what was added:
  title, objective, new location ids. The GM's system prompt does not change, which matters for caching
  and for thinking blocks.
- **Nested workflow, nested trace.** The side quest records `WorkflowStarted(nested = true)`
  (`SideQuestForge.kt:75`), so its LLM calls show up *inside* the GM's turn, and the turn's totals keep
  counting them.
- **The domain protects the running game.** An area may add only new ids. Its exits may lead only to the
  anchor (the player's location) or to each other. A new key may not open the main quest's lock. The
  merge may add **no new defect** to the world. "No new defect" rather than "passes `validatePlayable`",
  because a world in mid-game already has "defects" a fresh world wouldn't: items taken out of their
  rooms, keys already used.
- **Guardrails:** at most `side-quest.max-per-session` (2) per game; each one costs 2 calls, more on
  retries.
- **Not exercised by the real bench.** No scenario input asked for a side quest. Its behaviour is covered
  by tests (`SideQuestForgeTest`, `WorldExtensionTest`, `GameMasterToolsTest`). Try it with something
  like *"Is there anything else worth exploring around the village?"* and watch the nested
  `sidequest.idea` / `sidequest.area` calls appear inside the `gm` turn.

## 3. An evaluator on the agent's output: the rules lawyer
After a completed turn, `RulesLawyer.check` (`RulesLawyer.kt:46`) gets four things: the input, the
narration, the turn's **actual state changes** (the `GameEvent`s, from `GameSession.events`) and the
state. It returns the narrated mechanical changes that the events don't back up. On a mismatch, with
`/lawyer on`, the pipeline sends `[Rules lawyer] ...` back to the engine **once** (`TurnPipeline.kt:58`):

- **The agent** runs one more loop pass in the same conversation. It can call the tools to make the
  change real, or retell the turn.
- **The workflow GM** rewrites its narration in one call.

The lawyer is the evaluator that Phase 1 was missing. It targets exactly the failure seen in the first
real session: the coin "snatched" by Snikt while it stayed in the inventory.

In the bench the lawyer ran in **audit mode**: it checked every turn of both engines and fixed nothing, so
each engine is judged on its own narration.

| | Agent | Workflow |
|---|---|---|
| Mismatches reported | 1 / 9 | 0 / 9 |
| Real mismatches | **0**. The one report is a false positive (below) | 0 |
| Cost / latency | $0.0019, ~1.4 s per check | $0.0019, ~1.2 s per check |

The false positive, verbatim:
*"'The iron key grinds in the lock and the heavy door swings inward': the engine did record the iron key
used on the iron door, unlocking crypt <-> vault, so this is consistent and not an issue"*. The model
answered `consistent: false` and then explained that it was consistent.

Lessons:

- **An evaluator is an LLM too: it is noisy.** In correct mode, this false positive would have cost one
  extra GM loop pass for nothing. The gate catches structural nonsense (`consistent=false` with no
  issue) but not semantic nonsense like this.
- **Bound the optimizer loop.** One correction, no re-check, and the pipeline keeps the original
  narration if the correction fails. An unbounded "check, fix, check again" loop between two noisy models
  can oscillate.
- **Both engines were faithful in this run.** The agent's Phase 1 prompt rules plus the `give_item` tool
  ("never narrate a change without a tool call"), and the workflow's structure (the narrator only sees
  the applied changes), each did their job.

## 4 and 5. The same job, two engines: the bench
**The workflow GM** (`WorkflowGameMaster.play`, `:67`) always takes the same steps for a turn:

1. **classify** the intent (Haiku: intent, target, whether a roll is needed, difficulty);
2. **roll** 1d20 in code, if needed;
3. **resolve**: one Sonnet call returns a *state diff*, a list of actions;
4. **apply** each action through the domain (`GameState.apply(Action)`; a refused action is recorded as
   `action_rejected` and dropped, never retried);
5. **narrate**: one Sonnet call that only sees the applied changes.

That is 3 LLM calls per turn, always.

**The bench** (`--bench scenarios/moonstone.txt`) replays the same 12 inputs against both engines:

- the same world (the Moonstone) and the same dice seed (42);
- the router on for both;
- the lawyer in audit mode.

The scenario is a walkthrough: look, take the lantern and coin, go to the chapel, bribe the goblin, a
haiku request, the crypt, a blocked move into the vault, unlock, take the moonstone, an HP question,
walk home.

### Results (one real run, list prices, 2026-12-10)
| metric | agent | workflow |
|---|---|---|
| player inputs | 12 | 12 |
| routed: ACTION / META / OFF_TOPIC | 9 / 2 / 1 | 9 / 2 / 1 |
| engine turns (aborted) | 9 (0) | 9 (0) |
| LLM calls (all components) | 42 (GM 21, router 12, lawyer 9) | 48 (classify 9, resolve 9, narrate 9, router 12, lawyer 9) |
| tool calls | 17 | 0 |
| state changes applied | 15 | 4 |
| rule violations | 0 | 0 |
| rules-lawyer mismatches | 1 / 9 (a false positive) | 0 / 9 |
| input tokens | 130,685 (GM: 103,105, of which **95,596 cache reads**) | 65,981 (almost no cache reads) |
| output tokens | 3,262 | 4,258 |
| cost | **$0.0514** | **$0.1016** |
| latency (total / per input) | 54.8 s / 4.6 s | 77.4 s / 6.5 s |
| final state | village_green, HP 20, 3 items, **QUEST COMPLETE** | village_green, HP 20, 2 items, quest not done |

Cost by component: agent `gm` $0.0473; workflow `engine.resolve` $0.0513, `engine.narrate` $0.0453,
`engine.classify` $0.0014. In both runs the router cost about $0.002 and the lawyer $0.0019.

### What the numbers show
**1. The workflow got stuck, and the agent didn't.** On input 4, *"I follow the path east into the
forest, then on to the chapel"*, the workflow resolved **one** move. Its resolver saw only the current
location's exits and wrote: *"the further trip to the chapel is not an available exit, so only the move
to forest_path is made"*. Every later input assumed the chapel. The workflow GM then narrated each of
them failing, correctly: there was no goblin and no crypt on the forest path. So it never finished the
quest. The agent called `move_player` twice in the same turn: it moved, saw the new exits in the tool
result, and moved again. That observe-then-act step is what a loop gives you and a single-shot step does
not.

- **The fix is a design change, made in code.** The resolver now gets the whole map (commit `797d7a1`,
  `EnginePrompts.map`), so one call can plan a chain of moves. The workflow only handles what its
  designer foresaw; the agent adapted on its own.
- **This fix has not been re-benched yet.** The second run was not made. Run
  `java -jar build/libs/dungeon-loop.jar --bench scenarios/moonstone.txt` to measure it (about $0.15).

**2. Prompt caching flips the cost ordering.** The intuition is "the agent rereads its whole growing
conversation on every call, so it must be the expensive one". Without caching it would be: at list
prices, the agent's GM input alone would be ~$0.21, against ~$0.09 for the whole workflow run. But the
agent's prefix is append-only, so 93% of its GM input (95.6K of 103K tokens) was read from the cache at
0.05×. Every workflow call starts with a fresh state snapshot, so nothing is reused: it pays full price
plus the 1.25× cache-write premium on every call. Result: **the agent cost half as much**. Architecture
and caching have to be evaluated together.

**3. Fewer calls is not the same as faster.** The agent averaged 2.3 GM calls per turn (1 to 3), and
cached calls are quick: 23.5 s for 21 GM calls. The workflow always makes 3 sequential calls, and
resolve and narrate run at full prefill cost, so it was slower per input (6.5 s against 4.6 s).

**4. Predictability favours the workflow.** It makes exactly 3 calls per turn, never more, and you can
put a number on its worst case. The agent's turn can take 1 to 8 calls. Here it took at most 3.

**5. Faithfulness was a draw in this run.** Neither engine narrated a change that didn't happen, and
neither had a rule violation: no tool call refused, no proposed action refused. The workflow is faithful
*by construction*, because the narrator only sees the applied changes. The agent is faithful *by
instruction* (prompt rules plus tools), with the lawyer as a safety net. Phase 1 showed that the
instruction can fail.

### Trade-offs, as measured
| | Agent loop | Workflow |
|---|---|---|
| Multi-step, dependent actions ("go there, then there") | Natural: act, observe, act | Only if the step was designed for it (the map fix) |
| Cost here | Lower, thanks to caching of an append-only prefix | Higher: fresh prompts, no cache reuse |
| Calls / latency per turn | Variable (1-8 calls); fast when cached | Fixed (3 calls); slower here |
| Worst case | Bounded only by the iteration cap | Known in advance |
| Faithful narration | By instruction, so needs an evaluator | By construction: the narrator sees only the applied changes |
| Testing | The loop mechanics yes; the behaviour only statistically | Every step is unit-testable with a scripted model |
| Extending it | Add a tool; the model figures out when to use it | Change the pipeline in code |

### How far to trust this bench
- **One run, one scenario, 12 inputs.** LLM output varies from run to run. Treat the numbers as an
  illustration, not a benchmark.
- **The scenario is a walkthrough.** An engine that falls one step behind cannot catch up. That is a
  fair test of robustness, but it magnifies the workflow's miss on input 4.
- **Same seed, different dice.** The agent rolls when it chooses to, through `roll_dice`; the workflow
  rolls when its classifier says so. This run had no roll in either engine.
- **Different information.** The workflow narrator sees the facts of every NPC present on every turn.
  The agent only sees them after `talk_to_npc`.

## Try it
```bash
java -jar build/libs/dungeon-loop.jar
> What am I carrying?                         # routed META: answered from the state, no GM turn
> I pick up the lantern and the coin           # agent turn, then "+ lawyer ... matches"
> /engine workflow                             # same game, now the code drives
> I go east into the forest, then to the chapel   # classify, resolve, apply, narrate (chained moves: since 797d7a1, not re-benched yet)
> /stats                                       # router savings, lawyer checks, cost per component
java -jar build/libs/dungeon-loop.jar --bench scenarios/moonstone.txt   # both engines, side by side (costs ~$0.15)
```
