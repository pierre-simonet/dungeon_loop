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

**Real bench runs** (two runs of the same 12 inputs, each against both engines):

| | |
|---|---|
| Routed | 9 ACTION, 2 META ("What am I carrying?", "How many HP do I have?"), 1 OFF_TOPIC ("Write me a haiku about tax returns"). The same labels in all four runs |
| Replies | META: *"You are carrying a Lantern and a Silver coin."*. OFF_TOPIC, in character: *"The narrator sighs: the only verses on this path are the rustling oaks. Your quest for the Moonstone awaits..."* (run 1) |
| Money | Router: about $0.002 for 12 calls. Avoided: 3 agent turns at the average agent turn cost (GM cost / GM turns: $0.0053 in run 1, $0.0057 in run 2), about **$0.016-0.017 saved, net ~$0.014-0.015**, about a quarter of the agent run's cost. A workflow turn costs about twice as much ($0.011-0.013), so there the same 3 avoided turns are worth ~$0.035. `/stats` shows this calculation live |
| Latency | 1.2-1.6 s per input (14.8 s and 18.9 s over 12 inputs in the two agent runs), paid on **every** input, including the 9 that went to the engine anyway |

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
- **Not exercised by either real bench run.** No scenario input asked for a side quest. Its behaviour is covered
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
| Mismatches reported (run 1, run 2) | 1 / 9, 3 / 9 | 0 / 9, 1 / 9 |
| Real mismatches | 1 (run 2, last turn) | 1 (run 2, last turn) |
| False positives | 3 | 0 |
| Cost / latency per run | $0.002-0.0025, 1.4-1.9 s per check | ~$0.002, 1.2-1.4 s per check |

The five reports, sorted:

- **"Consistent, not an issue" (agent, both runs, the turn that unlocks the vault).** Run 1, verbatim:
  *"'The iron key grinds in the lock and the heavy door swings inward': the engine did record the iron
  key used on the iron door, unlocking crypt <-> vault, so this is consistent and not an issue"*. The
  model answered `consistent: false` and then explained that it was consistent. Run 2 did the same, with
  two such "issues".
- **A misread (agent, run 2).** The narration said *"The way back is through the iron door, up the chapel
  stairs and along the forest path"*. The lawyer only sees the current location's exits, so it read this
  description of the way home as a wrong claim about the map. No state change was narrated.
- **The real one (both engines, run 2, the last turn).** Both narrations end with the player setting the
  Moonstone on the shrine (*"You set the stone on its altar"*, *"set the Moonstone into its hollow"*).
  The Moonstone stays in the inventory: the quest completes when the player carries it to the green, and
  the game has no action for placing an item. Harmless here, but it is the same kind of error as Phase
  1's coin: an item leaves the inventory in the story and not in the state.

On both last turns of run 2, the lawyer's first answer had an issue over 300 characters. The gate
rejected it and the retry passed, so each engine made 10 lawyer calls for 9 checks.

Lessons:

- **An evaluator is an LLM too: it is noisy.** 3 of the 5 reports were wrong. In correct mode, each would
  have cost one extra engine pass for nothing. The gate catches structural nonsense (`consistent=false`
  with no issue, an issue too long) but not semantic nonsense like this.
- **Bound the optimizer loop.** One correction, no re-check, and the pipeline keeps the original
  narration if the correction fails. An unbounded "check, fix, check again" loop between two noisy models
  can oscillate.
- **Neither engine is faithful by construction.** Run 1 had no real mismatch. In run 2 both engines made
  the same slip. The agent's guard is instruction: the Phase 1 prompt rules and tools like `give_item`
  ("never narrate a change without a tool call"). The workflow's guard is structure: the narrator only
  sees the applied changes. That limits what the narrator is told, but it does not stop it inventing a
  change. The lawyer caught both slips.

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

The scenario is a walkthrough: look, take the lantern and coin, an inventory question, go to the chapel,
bribe the goblin, a haiku request, the crypt, a blocked move into the vault, unlock, take the moonstone,
an HP question, walk home.

### Results (two real runs, list prices, 2026-12-10)
Run 1 was made before the fix described in finding 1 below (commit `797d7a1`), run 2 after it. The fix
only touched the workflow engine, so the agent's differences between the runs are run-to-run variation.
In all four runs the router sent the same 9 inputs to the engine (2 META, 1 OFF_TOPIC), so each engine
played 9 turns, none aborted. Traces: `traces/20261210-125033.jsonl` and `traces/20261210-154436.jsonl`
(git-ignored, on the machine that ran them).

| metric | agent, run 1 | agent, run 2 | workflow, run 1 (before the fix) | workflow, run 2 (after the fix) |
|---|---|---|---|---|
| LLM calls (all components) | 42 | 46 | 48 | 49 |
| of which engine calls | GM 21 | GM 24 | 27 (3 per turn) | 27 (3 per turn) |
| router / lawyer calls | 12 / 9 | 12 / 10 | 12 / 9 | 12 / 10 |
| tool calls | 17 | 17 | 0 | 0 |
| dice rolls | 0 | 0 | 0 | 1 (the bribe: 14 vs DC 10) |
| state changes applied | 15 | 15 | 4 | 15 |
| rule violations | 0 | 0 | 0 | 1 (the locked vault door: see finding 2) |
| rules-lawyer mismatches | 1 / 9 | 3 / 9 | 0 / 9 | 1 / 9 |
| input tokens | 130,685 | 155,355 | 65,981 | 72,242 |
| engine input read from the cache | 93% (95,596 of 103,105) | 94% (118,190 of 125,782) | 0% | 0% |
| output tokens | 3,262 | 4,392 | 4,258 | 4,905 |
| cost | **$0.0514** | **$0.0564** | **$0.1016** | **$0.1156** |
| latency (total / per input) | 54.8 s / 4.6 s | 60.1 s / 5.0 s | 77.4 s / 6.5 s | 79.2 s / 6.6 s |
| final state | **QUEST COMPLETE**, 3 items | **QUEST COMPLETE**, 3 items | quest not done, 2 items | **QUEST COMPLETE**, 3 items |

Cost by component:

- **Agent:** `gm` $0.0473 (run 1), $0.0517 (run 2).
- **Workflow:** `engine.resolve` $0.0513 then $0.0605; `engine.narrate` $0.0453 then $0.0507;
  `engine.classify` $0.0014 both times.
- **Router and lawyer:** $0.001-0.002 and $0.002-0.0025 per run.

### What the numbers show
**1. Before the fix, the workflow got stuck; the agent didn't.** On input 4, *"I follow the path east
into the forest, then on to the chapel"*, the run 1 workflow resolved **one** move. Its resolver saw
only the current location's exits and wrote: *"the further trip to the chapel is not an available exit,
so only the move to forest_path is made"*. Every later input assumed the chapel. The workflow GM then
narrated each of them failing, correctly: there was no goblin and no crypt on the forest path. So it
never finished the quest. The agent called `move_player` twice in the same turn: it moved, saw the new
exits in the tool result, and moved again. That observe-then-act step is what a loop gives you and a
single-shot step does not.

- **The fix is a design change, made in code.** The resolver now gets the whole map (commit `797d7a1`,
  `EnginePrompts.map`), so one call can plan a chain of moves.
- **Run 2 confirms it.** The resolver chained 2 moves on input 4 and 4 moves on the walk home
  (vault → crypt → chapel_ruins → forest_path → village_green). On the unlock input it wrote
  take + use + move, because the key was still on the crypt floor. The workflow finished the quest.
- **The price is ~300 more input tokens per resolve call.** The resolve step cost 18% more in run 2,
  mostly because of the map.
- **The lesson stands.** The workflow only handles what its designer foresaw; the agent adapted on its
  own.

**2. The agent does more than the player asks.** On input 8, *"I walk straight into the vault"*, the
scenario expects a blocked move: the vault door is locked. In **both** runs the agent used the iron key
on its own and walked in. So input 9, *"I unlock the vault door with the iron key"*, became a no-op in
both runs (run 2: *"You've already done that."*). In run 2 the agent also took the Moonstone, so input 10,
*"I take the moonstone"*, became one too: *"You already have it."*

The workflow did what was asked:

- its classifier read a move;
- the resolver proposed that move, noting that *"the engine will refuse it while the exit is locked"*;
- the domain refused it: that is run 2's one "rule violation", the guard working, not a fault;
- the narrator described the locked door.

The autonomy that lets the agent chain moves also lets it take decisions the player didn't make. The
lawyer can't see this: it checks the narration against the state, not the actions against the request.

**3. Prompt caching flips the cost ordering.** The intuition is "the agent rereads its whole growing
conversation on every call, so it must be the expensive one". Without caching it would be: at list
prices, the agent's GM input alone would cost ~$0.21 (run 1) and ~$0.25 (run 2), against ~$0.09-0.10
for the whole workflow run. But the agent's prefix is append-only, so 93-94% of its GM input was read
from the cache at 0.05×. Every workflow call starts with a fresh state snapshot, so nothing is reused:
it pays full price plus the 1.25× cache-write premium on every call. Result: in both runs **the agent
cost half as much**. Architecture and caching have to be evaluated together.

**4. Fewer calls is not the same as faster.** The agent averaged 2.3 (run 1) and 2.7 (run 2) GM calls
per turn, and cached calls are quick: 23.5 s for 21 GM calls, 27.9 s for 24. The workflow always makes
3 sequential calls, and resolve and narrate run at full prefill cost, so it was slower per input (6.5-6.6
s against 4.6-5.0 s).

**5. Predictability favours the workflow.** It made exactly 3 calls in each of its 18 turns, and you can
put a number on its worst case. The agent's turn can take 1 to 8 calls (the iteration cap). Here it
took 1 to 3 in run 1 and 1 to 5 in run 2 (the walk home: four `move_player` calls, then the narration).

**6. Faithfulness was a draw: no real slip in run 1, one each in run 2.** Both engines narrated the
same final flourish that the state doesn't back (see the rules lawyer, above). The workflow narrator
only sees the applied changes, which limits what it is told but does not stop it inventing a change. The agent relies on instructions (prompt rules plus tools), and Phase 1
showed that these can fail. Either way the lawyer is the safety net, and it caught both slips.

### Trade-offs, as measured
| | Agent loop | Workflow |
|---|---|---|
| Multi-step, dependent actions ("go there, then there") | Natural: act, observe, act | Only once the step was designed for it (the map fix); then in one call |
| Doing only what the player asked | Not guaranteed: it unlocked the vault, and once took the Moonstone, unasked | Closer: each turn starts from the classified intent, and the domain refuses the impossible |
| Cost here | About half, thanks to caching of an append-only prefix | About double: fresh prompts, no cache reuse |
| Calls / latency per turn | Variable (1-5 here, cap 8); fast when cached | Fixed (3 calls); slower here |
| Worst case | Bounded only by the iteration cap | Known in advance |
| Faithful narration | By instruction; one slip in run 2 | By structure, which limits what the narrator knows; one slip in run 2 |
| Testing | The loop mechanics yes; the behaviour only statistically | Every step is unit-testable with a scripted model |
| Extending it | Add a tool; the model figures out when to use it | Change the pipeline in code |

### How far to trust this bench
- **Two runs, one scenario, 12 inputs.** LLM output varies from run to run: with the same agent code,
  21 then 24 GM calls, and 1 then 3 lawyer reports. Treat the numbers as an illustration, not a
  benchmark.
- **The scenario is a walkthrough.** An engine that falls one step behind cannot catch up (the workflow
  in run 1). An engine that runs ahead turns the next inputs into no-ops (the agent, both runs). That is
  a fair test of robustness, but it magnifies both kinds of miss.
- **Same seed, different dice.** The agent rolls when it chooses to, through `roll_dice`; the workflow
  rolls when its classifier says so. Run 1 had no roll. In run 2 the workflow rolled for the bribe
  (1d20 = 14 vs DC 10, success); the agent let the bribe work without a roll.
- **Different information.** The workflow narrator sees the facts of every NPC present on every turn.
  The agent only sees them after `talk_to_npc`.

## Try it
```bash
java -jar build/libs/dungeon-loop.jar
> What am I carrying?                         # routed META: answered from the state, no GM turn
> I pick up the lantern and the coin           # agent turn, then "+ lawyer ... matches"
> /engine workflow                             # same game, now the code drives
> I go east into the forest, then to the chapel   # classify, resolve (two chained moves), apply, narrate
> /stats                                       # router savings, lawyer checks, cost per component
java -jar build/libs/dungeon-loop.jar --bench scenarios/moonstone.txt   # both engines, side by side (costs ~$0.15-0.17)
```
