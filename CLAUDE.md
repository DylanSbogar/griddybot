# Griddybot

A Spring Boot Discord bot using JDA. Runs on a Raspberry Pi.

## Architecture

- **BotConfig** — wires JDA, registers all listeners and slash commands
- **MessageListener** — handles all incoming messages (not slash commands)
- Slash commands each have their own listener class under `commands/`
- Services live under `utils/`
- Database entities and repositories under `entities/` and `repositories/`

## Environment Variables

All env vars are read as static fields at startup (required for the Pi environment).

| Variable | Used by |
|---|---|
| `BOT_TOKEN` | BotConfig |
| `OPENROUTER_API_KEY` | OpenRouterService, ConversationService |
| `GOOGLE_API_KEY` | GoogleSearchService |
| `GOOGLE_SEARCH_ENGINE_ID` | GoogleSearchService |
| `EXCHANGE_RATE_API_KEY` | YenService |
| `POSTGRES_USERNAME` / `POSTGRES_PASSWORD` / `DATABASE_NAME` | application.yaml |
| `CHANNEL_ID` | BotConfig (OzBargain deal posting + reminders) |
| `ADVENT_MODEL` (optional) | AdventService (OpenRouter model for the Advent Calendar, default `anthropic/claude-haiku-5.5`) |
| `ADVENT_POST_CHANNEL_ID` (optional) | AdventService (where the Advent Calendar posts, default #actually-gtnh) |
| `TLDR_MODEL` (optional) | TldrService (OpenRouter model for `/tldr`, default `deepseek/deepseek-v4.1-flash-1017` routed to cheapest ZDR providers) |

## AI (OpenRouter)

- Model defaults to `minimax/minimax-m2.7`, changeable at runtime via `/model`
- Mention the bot (`@griddybot <prompt>`) to send a prompt
- Uses tool calling — the model decides when to call `web_search` via the Google Custom Search JSON API (100 free queries/day)
- Per-channel conversation history is kept in memory (resets on restart)
- History auto-compacts at 21 messages: the first 20 are summarised by `deepseek/deepseek-v4.1-flash-1017` (cheapest ZDR providers) and stored as a rolling summary injected as a system message on every request
- **Provider pinning note**: `ConversationService.SUMMARY_PROVIDERS` pins the 15 cheapest ZDR endpoints for `deepseek/deepseek-v4.1-flash-1017` (used by both history compaction and `/tldr` when using the default model). If `SUMMARY_MODEL` is changed, update or remove `SUMMARY_PROVIDERS` to match the new model's available OpenRouter providers.

## GTNH Advent Calendar

Every day in December at 9am Melbourne time (`Australia/Melbourne`, so daylight saving is handled), Griddy posts one
quote from the GTNH server's history to #actually-gtnh.

- `advent/AdventEngine` is the algorithm (random 100-message windows from #gtnh and #actually-gtnh -> the AI scores each
  against `src/main/resources/advent-calendar/rubric.md` -> verify quotes -> rank the passes -> retry -> if nothing passes,
  random pick from the top 3 below-the-bar candidates). It never posts; it returns the text.
- `advent/AdventService` ties it to Discord and Postgres. `BotConfig` schedules it hourly 9am-8pm (a no-op once today is
  posted) plus once at startup. December only. Uses OpenRouter (`OPENROUTER_API_KEY`, model `ADVENT_MODEL`).
- Memory is in Postgres: `advent_posts` (unique post date, so never twice a day; also blocks repeating a moment) and
  `advent_checked_windows` (windows already evaluated).
- Logs: every step of a run is logged by `AdventService` at INFO (settings, each window, the AI's score/reason/quotes,
  the decision, the final post, then a one-line summary), plus one startup line showing the config (post channel, model,
  whether `OPENROUTER_API_KEY` is set). The log includes snippets of real chat. When nothing happens (not December,
  before 9am Melbourne, already posted today) it logs at DEBUG only, so enable DEBUG for
  `com.dylansbogar.griddybot.advent` to see why. If something goes wrong, look for:
  - `OPENROUTER_API_KEY is not set` (ERROR): set the key on the Pi and restart.
  - `AI call FAILED: OpenRouter error (HTTP n): ... [code ..] [provider ..] [upstream: ..]`: the message now includes the
    provider's own reason. Transient errors are retried 3 times with a growing pause; bad key / no credit (401/402/403)
    aren't. A window whose AI call failed is not marked as checked, so the hourly run tries it again.
  - `Channel <id> not found`: Griddy can't see a source channel (membership or permissions).
  - `post channel <id> not found` / `failed to post` (ERROR): usually Griddy lacks Send Messages in #actually-gtnh. The
    day is released, so the next hourly run retries.
  - `nothing could be evaluated ... (failed run n of 4)` (WARN): no window gave a usable verified quote; see the lines
    above it. It retries at the next hourly run, but after 4 failed runs in a day it logs `GIVING UP for today` (ERROR)
    and stops until the bot restarts (the count is in memory), so a broken key can't keep spending calls.
  - `Griddy can't send messages in #...` / `post channel ... not found` (ERROR): checked before any AI call is spent, and
    these don't use up the day's tries.
  - `NO WINDOW MET THE BAR: RANDOM PICK FROM THE TOP N`: nothing scored 7+, so a top-3 below-the-bar quote was posted.
    Normal on a quiet day.
- To tune it locally: `scripts/debug-timecapsule.ps1` runs the same engine with every decision printed and nothing posted.
  Its Anthropic backend is purely for the repo owner's own use (they have Anthropic API credits); the live bot uses OpenRouter.
- The rubric file contains real server chat as calibration examples.
- Posting is at most once a day, even across restarts and the hourly retries: the day is reserved in `advent_posts`
  (unique post date) before the message is sent, and released if sending fails.
- Tests (`src/test/.../advent`, run with `.\mvnw.cmd test "-Dtest=Advent*Test"`): the AI is mocked and chat is a fake
  `ChatHistory`, so they need no Discord, AI key or Postgres (the repository tests use in-memory H2). The algorithm
  reads chat through the `ChatHistory` interface (`JdaChatHistory` for Discord) so it can be tested.
  `GriddybotApplicationTests.contextLoads` still needs the real environment (Postgres + `BOT_TOKEN`), as before.

## Message Triggers (MessageListener)

| Trigger | Response |
|---|---|
| Message starts with `https://www.ozbargain.com.au/node/` | Repost check + embed |
| `gm` / `gn` | Echoes back |
| `thanks griddy` | "No worries <3" |
| `i love <x>` | "I love x charlie / I love x!!!" |
| `@griddybot <prompt>` | AI response via OpenRouter |

## Slash Commands

| Command | Description |
|---|---|
| `/coinflip` | Heads or tails |
| `/daylist <daylist>` | Log a Spotify daylist and track mood |
| `/undodaylist` | Remove most recent daylist entry |
| `/emote <name>` | Retrieve a 7TV emote |
| `/minecraft <server>` | Get status of a Minecraft server |
| `/yen` | AUD → JPY conversion rate |
| `/remindme <date> <message>` | Set a reminder (checked daily at 9am) |
| `/model <model_id>` | Switch the OpenRouter model at runtime |
| `/tldr <content> [query]` | Summarize a URL (Twitter/X, YouTube, articles) or pasted text, optionally guided by a query |
## Database (PostgreSQL)

Used for: daylists, daylist descriptions, emotes, exchange rates, reminders, OzBargain deal history (repost detection),
GTNH Advent Calendar posts and checked windows.
