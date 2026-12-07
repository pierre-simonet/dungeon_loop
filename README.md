# Dungeon Loop

A terminal text RPG built to learn, by hand, how **agentic loops** and **agentic workflows** work
(and how they combine). An AI Game Master runs the adventure; every LLM call is traced.

Status: Phase 1 (hand-written agent loop) in progress.

## Requirements
- JDK 21+ (Gradle downloads a JDK 21 toolchain automatically if needed)
- `ANTHROPIC_API_KEY` environment variable for LLM calls

## Build & run
```bash
./gradlew build                          # compile + tests (no network calls in tests)
java -jar build/libs/dungeon-loop.jar    # best interactive experience
./gradlew bootRun --console=plain -q     # also interactive (stdin is wired)
```
