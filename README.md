# Dungeon Loop

A terminal text RPG built to learn, by hand, how **agentic loops** and **agentic workflows** work
and how they combine. An AI Game Master runs the adventure. Every LLM call is traced in the terminal
and in a JSONL file.

| Phase | What | Status |
|---|---|---|
| 1 | Agent loop: the Game Master (model in charge) on a hardcoded world | done |
| 2 | Workflow: the Adventure Forge generates worlds (code in charge) | done |
| 3 | Combining both: router, rules lawyer, a workflow as an agent's tool, an agent GM vs a workflow GM, bench | done |

Docs: [01 - the agent loop](docs/01-agent-loop.md), [02 - the workflow](docs/02-workflow.md),
[03 - combining them](docs/03-combining.md)

## Requirements
- JDK 21+ to run the jar. Gradle provisions a JDK 21 toolchain for the build if needed.
- An Anthropic API key, either:
  - in the `.env` file at the project root (git-ignored, never committed): `ANTHROPIC_API_KEY=sk-ant-...`.
    If it is missing, `cp .env.example .env`. It is read from the working directory, so start the app
    from the project root;
  - or in the `ANTHROPIC_API_KEY` environment variable, which wins over `.env` when both are set.

  Without a key the app still starts and the commands work, but every Game Master turn is aborted with
  a clear message.

## Build and run
```bash
./gradlew build                          # compile + all tests (no network calls in tests)
java -jar build/libs/dungeon-loop.jar    # best interactive experience
./gradlew bootRun --console=plain -q     # also interactive (stdin is wired); --console=plain keeps
                                         # Gradle's progress bar out of the REPL
```
On Windows use `gradlew.bat`. Override any setting on the command line:
```bash
java -jar build/libs/dungeon-loop.jar --dungeon.dice-seed=42 --dungeon.trace.level=full
./gradlew bootRun --console=plain -q --args='--dungeon.dice-seed=42'
```
Bench mode (real API calls: it costs money) replays a scenario against both Game Masters and prints a
comparison table:
```bash
java -jar build/libs/dungeon-loop.jar --bench scenarios/moonstone.txt
```

## Playing
Type what your character does, in free form. Each line goes through the **turn pipeline**: a cheap
**router** first (a question about your state is answered from the game state, an off-topic request is
declined, an action goes on), then **one turn of the Game Master** (the agent loop by default, or the
workflow GM after `/engine workflow`), then the **rules lawyer**, which checks the narration against the
state changes that really happened and sends a mismatch back to the Game Master once:
```
> I look around
> I pick up the lantern and the coin, then head into the forest
> I offer the goblin my silver coin to let me pass
> What am I carrying?                       (answered by the router: no Game Master turn)
```
Or generate a new adventure first with `/new <theme>` (the Adventure Forge workflow), e.g.
`/new haunted lighthouse`, and come back to it later with `/load haunted-lighthouse`.

### Playing in French
Start with `--dungeon.language=fr` (or `language: fr` in `application.yml`), or type `/language fr` in game:
```bash
java -jar build/libs/dungeon-loop.jar --dungeon.language=fr
```
Everything you read is then French: the story (both engines), the router's answers, adventures forged by
`/new` and side quests, the menus and command replies, and the built-in adventure (*La Pierre de Lune de
Brackenford*). You are addressed as *vous*. `/language` switches the menus at once; the story keeps the
language it started in, and the next `/new` or `/load` (e.g. `/load sample`) starts in the new one.
- What stays English: command names, the trace and the bench (developer views), and the AI's instructions,
  which only gain one line asking for French (English prompts are unchanged).
- A saved adventure records its language. One written in English and played in French keeps its place,
  item and character names, so the story, `/state` and what you type agree; `/load` says so.
- Accents shown as `?`: see [Troubleshooting](#troubleshooting).

| Command | What it does (only `/new` calls the LLM) |
|---|---|
| `/new <theme>` | Forge a new adventure (premise, map, placement, NPC personas in parallel, critic and fixer rounds), save it to `adventures/<slug>.json` and start playing it. A failure keeps the current game |
| `/load [name]` | Without a name: list the saved adventures. With one: play it (`sample` = the built-in Moonstone). Files are validated like the Forge's output: a tampered file is refused |
| `/help` | Help |
| `/state` | Game state, straight from the domain: location, exits, items, HP, inventory, flags |
| `/stats` | LLM calls, tokens (total input, of which cache read / cache write; output), cost, tool calls and errors, aborts, per component and for the session. Also the token budget, what the router saved and the rules lawyer's checks |
| `/engine [agent\|workflow]` | Which Game Master plays: the agent loop (the model drives, through tools) or the workflow (the code drives: classify, roll, resolve, apply, narrate). The game state is shared; each keeps its own memory of past turns |
| `/lawyer [on\|off]` | The rules lawyer, on by default |
| `/language [en\|fr]` | Without an argument: the menus' and the story's languages. With one: the menus switch at once, the story at the next `/new` or `/load` |
| `/trace off\|summary\|full` | Trace verbosity. `full` also prints the system prompt (once) and the exact messages sent with every call |
| `/quit` | Leave. Also `/exit`, or a bare `quit` / `exit` alone on the line (any case). `exit the chapel` still goes to the Game Master |

## Configuration (`src/main/resources/application.yml`, prefix `dungeon`)
| Key | Default | Meaning |
|---|---|---|
| `models.game-master` | `claude-sonnet-5-5` | Model of the agent loop |
| `models.cheap` | `claude-haiku-5-5` | The Forge's critic and NPC personas (routing in Phase 3) |
| `models.forge` | `claude-sonnet-5-5` | The Forge's writer: premise, map, placement, fixer |
| `pricing."[model-id]".input` / `.output` / `.cache-read` / `.cache-write` | Sonnet 5.5: `2.0` / `10.0` / `0.10` / -. Haiku 5.5: `0.10` / `0.50` / - / - | USD per million tokens, list prices as of 2026-12 (check Anthropic's pricing page). When unset, `cache-write` is 1.25x input (5-minute TTL) and `cache-read` 0.1x input. Sonnet 5.5 reads cache at 0.05x input, hence its explicit `cache-read`. Haiku 5.5 costs $0.50 / $2.50 above 100K prompt tokens, which is not modeled. A model with no price shows `$?` |
| `agent.max-iterations` | `8` | Max LLM calls per player turn (guardrail) |
| `agent.max-tokens` | `16000` | Max output tokens per call. Thinking tokens count against it; hitting it aborts the turn |
| `agent.session-token-budget` | `500000` | Total input (cache reads and writes included) + output tokens for the whole session (guardrail) |
| `agent.effort` | `medium` | `low` \| `medium` \| `high` \| `xhigh` \| `max` |
| `agent.thinking-display` | `summarized` | `summarized` shows a summary of the model's reasoning in the trace. `omitted` returns empty thinking blocks |
| `trace.level` | `summary` | `off` \| `summary` \| `full` |
| `trace.dir` | `traces` | One `<timestamp>.jsonl` per session |
| `llm.prompt-caching` | `true` | Automatic prompt caching (top-level `cache_control`): each call caches the prompt it sends and the next call reads it back, for 5 minutes. See [prompt caching](docs/01-agent-loop.md#prompt-caching-on-by-default) |
| `llm.timeout` / `llm.max-retries` | SDK default / `2` | SDK client settings. The default timeout scales with `max-tokens`; timeouts are retried |
| `ui.ansi` | `auto` | `force` gives colours when stdout is not a TTY (e.g. under Gradle). `none` disables them |
| `forge.max-retries` | `2` | Retries per Forge step when its gate rejects the output |
| `forge.max-fix-rounds` | `2` | Critic -> fixer rounds before keeping the best-scoring version |
| `forge.pass-score` | `7.0` | Mean of the critic's coherence, fun and solvability (1-10). Raise it (e.g. `8.5`) to watch the fixer work |
| `forge.effort` / `forge.max-tokens` / `forge.thinking-display` | `low` / `16000` / `summarized` | Request settings of every Forge call |
| `forge.dir` | `adventures` | Where `/new` saves and `/load` reads (git-ignored) |
| `router.enabled` | `true` | The router in front of the Game Master (model: `models.cheap`) |
| `lawyer.enabled` | `true` | The rules lawyer after each turn (model: `models.cheap`). Toggle at runtime with `/lawyer` |
| `engine.default` | `agent` | `agent` \| `workflow`. Switch at runtime with `/engine` |
| `engine.workflow-effort` / `.workflow-max-tokens` / `.history-turns` | `low` / `16000` / `3` | The workflow GM's resolve and narrate calls, and how many recent turns it remembers |
| `side-quest.max-per-session` | `2` | How many times the agent GM may call `spawn_side_quest` per game; `0` removes the tool |
| `bench.seed` | `42` | Dice seed of `--bench` (both engines use the same one) |
| `player.max-hp` | `20` | |
| `dice-seed` | (random) | Fixed seed for reproducible dice |
| `language` | `en` | `en` \| `fr`: what the player reads at startup (story and menus). Switch at runtime with `/language` |

## The trace
Terminal (`summary`): one line per LLM call (`[gm#2]` = the GM agent, 2nd call of the turn), with the
model, stop reason, tokens, latency, cost, the thinking summary, each `>> tool_use` with its JSON
arguments, each `<< tool_result` (errors in red), each `* state` change, aborts (`!!`) and running
totals per turn and per session. During `/new`, the Forge adds `+ gate [forge.map#1] passed` (or `x ... failed`
with the errors, in red), `= step ...` lines with their wall time, `~ critic ... -> 7.3 (pass >= 7.0): PASS|FAIL` and
banners with the workflow's totals. Phase 3 adds `> route [router] META: ...`, `+ lawyer ... matches` or
`x lawyer ... mismatch(es)` with the issues, and `<< REJECTED [engine.resolve] ...` for an action of the
workflow GM that the domain refused. Labels: `forge.map#2` = 2nd attempt, `forge.persona[snikt]` = the persona of Snikt. The tokens read `in 2,587 (cache read 2,356, write 229) out 140`:
`in` is the **total** input (uncached + cache read + cache write), followed by its cache breakdown.

JSONL (`traces/<timestamp>.jsonl`): one object per event, with `ts` and `type`:
`session_started`, `turn_started`, `llm_call` (full request and response, so you can measure how the
context grows), `llm_call_failed`, `tool_executed`, `state_changed`, `loop_aborted`, `turn_ended`,
for Phase 3 `routed`, `lawyer_checked` and `action_rejected`, and for the Forge: `workflow_started`,
`gate_checked` (the errors, empty = passed), `critic_scored`,
`step_finished` (outcome and wall time), `workflow_ended`.
In `response.usage`, `inputTokens` is only the **uncached** part: add `cacheReadInputTokens` and
`cacheCreationInputTokens` to get the total. For example, with `jq`:
```bash
jq -c 'select(.type=="llm_call") | .response.usage as $u | {call: .caller, stop: .response.stopReason.type,
       in: ($u.inputTokens + $u.cacheReadInputTokens + $u.cacheCreationInputTokens),
       read: $u.cacheReadInputTokens, write: $u.cacheCreationInputTokens, out: $u.outputTokens,
       messages: (.request.messages | length)}' traces/<file>.jsonl
```

## Code layout
```
src/main/kotlin/dungeonloop/
  i18n/      Language (en, fr) and the one prompt line that asks for French
  domain/    pure Kotlin: World, GameState (rules return RuleResult, never throw), Dice,
             WorldValidation (the Forge's gate: map / world / NPC rules, solvability over the real rules)
  llm/       LlmClient port + own message types; AnthropicLlmClient (the only SDK user)
  agent/     AgentLoop.kt (the loop), Tools (registry, args), Conversation; gm/ = the Game Master (GameEngine,
             GameSession, the tools including spawn_side_quest)
  adventure/ the adventure file format (AdventureDoc), mapper to and from World, safe file repository
  workflow/  GatedStep.kt (call, parse, validate, retry); forge/ = the Adventure Forge; routing/ = the router;
             lawyer/ = the rules lawyer; sidequest/ = the mini forge behind spawn_side_quest;
             engine/ = the workflow Game Master
  play/      TurnPipeline: router -> engine -> rules lawyer
  trace/     Tracer port, TraceEvent, UsageMeter, PriceTable, TracingLlmClient, terminal + JSONL tracers
  cli/       REPL, commands, Game / GameFactory (both engines on one session), the bench, Spring wiring, the sample world
             (English and French), the message catalogs (Messages: EnglishMessages, FrenchMessages)
```
Tests use `ScriptedLlmClient` (replays canned responses in order) and `RoutingLlmClient` (answers by
request, safe for parallel calls), both in the test sources; they record every request.

## Troubleshooting
- **"Authentication failed" although `.env` is right**: an old `ANTHROPIC_API_KEY` environment variable
  takes precedence. Remove it (`Remove-Item Env:ANTHROPIC_API_KEY` in PowerShell, `unset` in bash).
- **No colours under Gradle**: stdout is not a TTY there. Run the jar, or pass `--dungeon.ui.ansi=force`.
- **Accents or dashes shown as `?` on Windows**: run `chcp 65001` first and start the jar with
  `java -Dstdout.encoding=UTF-8 -jar build/libs/dungeon-loop.jar`.
