# 02 - The workflow: the Adventure Forge

## What a workflow is
In Phase 1 the **model** was in charge of the control flow: given tools, it decided what to call, in
which order, and when to stop. In a **workflow** the **code** is in charge. The sequence of LLM calls is
written in Kotlin, and each call does one narrow job and returns one JSON document. The model fills in
the steps. It never chooses them.

| | Agent loop (Phase 1, the Game Master) | Workflow (Phase 2, the Forge) |
|---|---|---|
| Who picks the next step | The model, through tool calls | `AdventureForge.pipeline` (`AdventureForge.kt:80`) |
| Number of calls | Unknown in advance, capped at 8 per turn | Bounded by the code: 4 + N if nothing is retried and the critic passes, 8 + N with two fix rounds, at most 27 + 3N if every attempt fails its gate (N = NPCs) |
| What a call returns | Text and tool calls | One JSON document, shape fixed by a schema |
| Who checks the output | The domain, one tool call at a time | The domain, on the whole document, between steps |
| Good for | Open-ended interaction | A task whose steps you already know |

`/new <theme>` runs the Forge. The result is saved to `adventures/<slug>.json`, and the Phase 1 Game
Master plays it. `/load` lists the saved adventures and `/load <name>` plays one.

## The pipeline
Everything is in [`workflow/forge/AdventureForge.kt`](../src/main/kotlin/dungeonloop/workflow/forge/AdventureForge.kt).

```
theme ──► premise ──gate──► map ──gate──► placement ──gate──► personas (N calls, in parallel) ──gate each──►
          Sonnet            Sonnet        Sonnet              Haiku
      ──► critic ──score >= pass?──yes──► save + play
          Haiku        │ no (at most 2 rounds)
                       └──► fixer (Sonnet) ──gate──► critic again ...  then keep the best-scoring version
```

| Step | Where | Returns | Gate (plain Kotlin) |
|---|---|---|---|
| premise | `premiseStep` `:96` | title, setting, tone, intro, quest | lengths, no control characters (`premiseErrors`) |
| map | `mapStep` `:101` | start + locations with exits | the mapper (duplicate ids), then `validateMap` (`domain/WorldValidation.kt:204`) |
| placement | `placementStep` `:106` | goal, items (with uses), NPCs with a one-line role | the mapper, then `validateWorld` (`:208`): everything, **solvability** included |
| personas | `personaStep` `:111`, run by `personas` `:139` | persona + 2-6 facts, one call per NPC | `validateNpcDetails` (`:214`) |
| critic | `criticStep` `:121` | coherence, fun, solvability (1-10) + feedback | scores in 1..10 (the schema cannot say that) |
| fixer | `fixerStep` `:126` | the whole revised adventure | the mapper, then `validatePlayable` (`:218`): the fixer may add NPCs, so they need personas too |

`finish` (`:193`) checks the version that is kept one last time before it is returned.

## Pattern 1: prompt chaining
Each step's output goes into the next step's prompt. The map prompt contains the premise as JSON, and
the placement prompt contains the premise and the map. Each call stays small and focused, and every
intermediate result is visible in the trace (`"` lines) and in the JSONL.

Breaking the work into steps matters because each step has a gate. A single "write me an adventure"
call would give you one big document to accept or reject. With the chain, a broken map is caught and
fixed before anything is placed in it.

## Pattern 2: programmatic gates (code, not the model, decides what is valid)
[`workflow/GatedStep.kt`](../src/main/kotlin/dungeonloop/workflow/GatedStep.kt), `runGatedStep` (`:32`):

1. Call the model with an **explicit JSON schema**. This uses structured outputs, `output_config.format`.
   Forced `tool_choice` returns a 400 on Sonnet 5.5, so a structured output is how you get JSON
   reliably. The schemas are in `ForgeSchemas.kt`.
2. Parse the JSON with kotlinx.serialization.
3. Validate it with **the domain's rules**. The result is recorded as a `gate_checked` event (`:62`).
4. If the gate fails, **append** the model's answer and a user message listing the errors (`:65`),
   then try again, at most `max-retries` (2) times. After that the step fails with the last errors,
   and the Forge stops with a clear message. Nothing half-valid is saved.

Design choices:

- **The schema guarantees the shape, not the content.** It cannot say "4 to 10 locations", "exits
  both ways" or "the key must be reachable". The API also rejects `minimum` and `maxLength`, so even the
  bounds live in Kotlin.
- **Solvability is computed with the real game rules.** `unsolvable` (`WorldValidation.kt:393`) is a
  closure over `GameState`. It moves, takes items and uses keys through the same `move` / `take` / `use`
  functions the Game Master's tools call, until the quest completes or nothing changes. A world the
  gate accepts is a world the engine can finish. There is no second, slightly different implementation
  of the rules.
- **The gate errors are written for the model.** They say what is wrong and how to fix it. Example:
  *"The quest cannot be completed: the goal item 'moonstone' (in 'vault') cannot be reached, because the
  locked exit crypt<->vault has no key reachable before it ... Place each key where the player can reach
  it without crossing the exit it opens."*
- **Retries append; they don't rebuild the prompt.** This is the same append-only rule as the agent loop,
  which keeps thinking blocks valid. A retry is a short conversation: prompt, wrong answer, errors.
- **Some failures are not retried.** `refusal`, `max_tokens` (truncated JSON) and API errors end the
  step at once, because the same request would fail again.
- **Loaded files go through the same gate.** `/load` (`cli/Commands.kt:98`) treats a file as untrusted.
  `AdventureRepository` checks the name (slug regex, the path must stay inside `adventures/`, no
  symlinks, at most 512 KB). Then the mapper and `validatePlayable` run, as for the Forge's own output.
  A hand-edited file with an unreachable key, or an escape sequence in its title, is refused.

In both real runs below, every gate passed on the first attempt. The prompts state the same rules as
the gates (`ForgePrompts.kt`), so a failure is the exception. The retry path is covered by the tests
(`GatedStepTest`, `AdventureForgeTest`: an asymmetric map is rejected, retried with the errors, then
accepted).

## Pattern 3: parallelization (sectioning)
`personas` (`AdventureForge.kt:139`) starts one persona call per NPC, all at once:

```kotlin
runBlocking {
    draft.npcs.map { npc -> async(Dispatchers.IO) { personaStep(draft, draftWorld, npc) } }.awaitAll()
}
```

- The sections are independent. Each call gets the same read-only summary of the adventure and works
  on one NPC, so nothing is shared and the order doesn't matter.
- `Dispatchers.IO` is used because the SDK call blocks a thread. The rest of the Forge is sequential,
  because each step needs the previous one.
- Each persona is a gated step of its own, with retries. If one persona still fails, the whole Forge
  fails clearly: SDK retries already cover network blips.
- The trace must cope with concurrent calls. `UsageMeter`, `TerminalTracer` and `JsonlTracer` are
  synchronized. A test proves the calls really overlap: each fake persona call waits on a
  `CountDownLatch(2)`, which only opens if both calls are in flight at the same time.

Real run (space station heist, 3 NPCs):
`= step personas: ok, 3 in parallel: wall 4.5s, sum of the persona steps 11.9s`.

## Pattern 4: evaluator-optimizer
`criticLoop` (`AdventureForge.kt:170`): a **critic** (Haiku) scores the adventure, and the overall
score is the mean of coherence, fun and solvability. Below `pass-score` (7.0), a **fixer** (Sonnet)
returns a revised adventure, which goes through the gate again before the critic scores it again. This
happens for at most `max-fix-rounds` (2) rounds. If no version passes, **the best-scoring valid version
is kept**, and the REPL says so.

The gate and the critic do different jobs:

- **The gate proves the mechanics**: ids, exits, placements, and that the quest can be finished.
- **The critic judges what code cannot**: whether the clues make sense, whether the pieces fit the
  premise, and whether it is fun. Its prompt says the mechanics were already verified.

Real run, `/new space station heist` with `--dungeon.forge.pass-score=8.5`. This is a demo setting that
forces fix rounds. With the default of 7.0, the first run below passed in one round.

| Round | Critic (coherence / fun / solvability) | Mean | Some of its feedback |
|---|---|---|---|
| 1 | 6 / 7 / 5 | 6.0 | "Resolve the keycard contradiction: service_galley description and deck_zero_keycard item location say the keycard is in the staff locker, but cook_marguerite says ... a hook by cold storage"; "the toolkit has no clear use" |
| 2 | 6 / 7 / 8 | 7.0 | "The comm badge sets heard_security_chatter, which is never checked"; "Several NPC facts repeat the same solution almost verbatim" |
| 3 | 7 / 7 / 8 | 7.3 | "The deck_zero_keycard item description spells out its own use" |

The pass score of 8.5 was never reached, so the round-3 version (7.3) was kept. What this shows:

- **The critic finds real problems the gate cannot see**: NPC facts that contradict a description, and
  flags that nothing reads. (The domain lets the Game Master read flags in the narration, so an unused
  flag is not a rule violation.)
- **The critic can be wrong about the mechanics.** In every round it flagged the vault door as
  "locked on both sides" and asked for a fix. Locking both sides is correct: unlocking opens both
  directions. The fixer's output still goes through the gate, so a mechanically wrong suggestion cannot
  produce a broken world. The code has the last word.
- **The critic missed things too.** In the lighthouse run, the intro says the lantern waits "somewhere
  above you", while the quest says it is in the flooded cellar. The critic passed it at 7.7.
- **The loop is bounded and returns something.** You always get a playable adventure, not an endless
  polishing loop.

## Why the code, and not the model, decides the path
- **Predictable cost and time.** The number of calls has known bounds. An agent asked to "design an
  adventure, check it and fix it" would choose its own number of iterations.
- **Validation that can't be talked around.** A tool-using agent can be told to check its work, and may
  not do it. Here every step's output is checked by `validateWorld` before the next step starts.
- **Each part is testable in isolation.** Every gate is a pure function with unit tests. The
  orchestration is tested with a routing fake that answers by step (`AdventureForgeTest`). There are no
  real API calls in the tests.
- **The right model for each step.** Sonnet writes; Haiku critiques and voices NPCs, at a fraction of
  the price (see the table below).
- **The trade-off.** The Forge can only do what the pipeline foresees. It cannot decide that an
  adventure needs a second locked door, or ask the player a question. That flexibility is what the
  agent loop is for.

## Cost and latency of one generation (real traces, list prices)
**Run 1:** `/new haunted lighthouse` → "The Lamp of Gullwatch Point". 5 calls, **30.3 s, $0.0287**.
Every gate passed first time, there was 1 NPC, and the critic gave 8 / 8 / 7 (7.7, pass).

| Step | Model | Input | Output | Latency | Cost |
|---|---|---|---|---|---|
| premise | Sonnet 5.5 | 500 | 289 | 5.9 s | $0.0039 |
| map | Sonnet 5.5 | 1,071 | 823 | 8.3 s | $0.0109 |
| placement | Sonnet 5.5 | 2,380 | 714 | 7.9 s | $0.0131 |
| persona ×1 | Haiku 5.5 | 1,002 | 388 | 4.1 s | $0.0003 |
| critic | Haiku 5.5 | 2,556 | 389 | 4.0 s | $0.0005 |

**Run 2:** `/new space station heist`, pass-score 8.5 → "The Vault of Halcyon Ring". 11 calls,
**77.9 s, $0.1298** (from `/stats`).

| Component | Calls | Input | Output | Cost |
|---|---|---|---|---|
| forge.premise | 1 | 496 | 307 | $0.0041 |
| forge.map | 1 | 1,089 | 1,001 | $0.0127 |
| forge.placement | 1 | 2,566 | 870 | $0.0151 |
| forge.persona | 3 | 3,178 | 1,238 | $0.0010 |
| forge.critic | 3 | 10,731 | 1,311 | $0.0020 |
| forge.fixer | 2 | 11,039 | 6,733 | **$0.0949** |
| **total** | 11 | 29,099 | 11,460 | **$0.1298** |

What the numbers say:

- **Output dominates.** Sonnet output costs $10 per million tokens, against $2 for input. The fixer
  rewrites the whole adventure (3.2K-3.6K output tokens and about 20 s per round), so the two fix rounds
  are **73% of the cost** and more than half the time. Returning a patch instead of the whole document
  would be the first lever, at the price of more code (apply the patch, then gate the result).
- **Haiku is almost free here.** The 3 personas and 3 critic calls together cost $0.003.
- **Parallelism saves wall time, not money.** The 3 persona calls cost the same in parallel. They took
  4.5 s of wall time instead of about 12 s.
- **Prompt caching does not help single-shot steps.** Caching is on for the whole app (Phase 1's
  Game Master loop benefits from it). Every Forge call has a unique prompt, so in run 2 the API wrote
  28,563 tokens to the cache, at 1.25× the input price, and read none. For Sonnet that is about $0.007
  extra, ~6% of the run. A retry *would* read the first attempt's prompt back, because retries append.
  Per-request caching (off for first attempts, on for retries) would remove the premium.

## Failure modes
| Failure | What happens | Tested in |
|---|---|---|
| An output breaks a rule (asymmetric exit, unreachable goal, unplaced item ...) | The gate errors go back to the model; up to 2 retries | `GatedStepTest`, `AdventureForgeTest`, `WorldValidationTest` |
| Invalid JSON | Treated as a gate error, so retried | `GatedStepTest` |
| A step keeps failing its gate | The Forge stops at that step and prints the errors; the current game continues; nothing is saved | `AdventureForgeTest`, `AdventureCommandsTest` |
| `refusal`, `max_tokens`, API error | The step fails without a retry | `GatedStepTest` |
| One persona keeps failing | The whole Forge fails, naming the NPC | `AdventureForgeTest` |
| The critic never passes | After 2 fix rounds, the best-scoring valid version is kept | `AdventureForgeTest` |
| The fixer breaks the rules | Its output is gated like any step and retried | `AdventureForgeTest` |
| Session token budget spent | Checked before every call | `GatedStepTest` |
| `/load ../x`, a tampered or oversized file, an escape sequence in a title | Refused before or after parsing | `AdventureRepositoryTest`, `AdventureCommandsTest` |

To watch for:

- **The critic contradicting the mechanics.** It happened in run 2. The gate keeps the world correct,
  but the fixer may spend a round "fixing" something that wasn't broken.
- **Inconsistencies the critic misses.** In run 1, "above you" in the intro but "the flooded cellar" in
  the quest.
- **Weak puzzles.** The gate guarantees solvable, not interesting. Fix rounds raised run 2's
  solvability score from 5 to 8 by adding hints.

## Try it
```bash
java -jar build/libs/dungeon-loop.jar
> /new haunted lighthouse            # watch: + gate lines, the personas' wall vs sum, the critic score
> /stats                             # cost and tokens per forge step (forge.premise, forge.map, ...)
> /load                              # list the saved adventures (and "sample", the built-in one)
> /load haunted-lighthouse           # play it again later, no LLM call to load
```
To see the evaluator-optimizer work, raise the bar:
`java -jar build/libs/dungeon-loop.jar --dungeon.forge.pass-score=8.5`.
