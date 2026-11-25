# FFreader

FFreader turns [fanfiction.net](https://www.fanfiction.net) stories into downloadable PDFs.
Paste a story link into the web UI and the backend scrapes every chapter in the background,
stores the story in PostgreSQL and builds a single readable PDF. Stories can be kept up to date as
authors publish new chapters, translated into other languages with their own PDF, and narrated as
audiobooks you can listen to in the browser or download as MP3s. The interface is available in
English and Ukrainian.

## Repository layout

| Path | Description | Stack |
|------|-------------|-------|
| [`FFreader-API/`](FFreader-API) | REST API, scraper and PDF generator | Java 25, Spring Boot 4.1, Selenium, jsoup, PDFBox, Flyway |
| [`FFreader-UI/`](FFreader-UI) | Web interface | Angular 22, Angular Material |
| [`FFreader-TTS/`](FFreader-TTS) | Speech service that narrates audiobooks | Python 3.12, [Piper](https://github.com/OHF-Voice/piper1-gpl), [edge-tts](https://github.com/rany2/edge-tts), LAME |

## How it works

```
Browser (Angular, :4200) --REST--> API (Spring Boot, :8080) --> PostgreSQL (:5432)
                                     |
                                     +--> headless Chrome --> fanfiction.net
                                     +--> extraction .txt files and generated PDFs on disk
```

1. `POST /api/fanfics` validates the URL, saves the story as `PENDING` and returns `202 Accepted`.
2. A background job on the `fanficTaskExecutor` thread pool reads the story metadata, then loads
   each chapter in headless Chrome. Every page load uses its own browser, which is closed afterwards.
   A chapter is retried up to 10 times before the job gives up.
3. Each chapter is saved to the `chapters` table and to an extraction file on disk.
4. The saved chapters are converted to plain text and assembled into one PDF. If only some
   chapters were loaded, a PDF is still built from those.
5. The UI polls the list every 4 seconds while any story on the current page is in progress, and
   enables the download button once the PDF is ready.

Submitting a story that already exists parses it again and replaces its chapters and PDF. If that
story is still being parsed, the request returns its current state and no second job starts.

### Updates

Every 6 hours, and whenever you click **Check for new chapters**, the API reads each loaded story's
first page and stores the chapter count the site reports. When it has grown, the story card offers
**Download new chapters**, which fetches only the missing chapters and rebuilds the PDF; the old PDF
stays downloadable until the new one replaces it. The same action fills in chapters that failed to
load before. **Reload from scratch** deletes the chapters and PDF and loads the whole story again.

**Refresh story details** in a card's menu reloads only the first page: title, description, tags,
category, fandom, pairings, counts, dates and completion. It doesn't touch the chapters; the PDF is
rebuilt from the stored chapters so its title page matches. Stories added before category, fandom
and completion were stored need this once to show them.

Jobs live in memory, so stories and translations interrupted by a restart are resumed when the API
starts again; stories continue with their missing chapters.

### Finding stories

The search box above the list matches every word you type against the title, description,
characters, fandom and genre. **Filters** narrows the list by fandom, genre, characters, rating,
language, category, pairing (a specific one, any, or none), length (under 10k, 10–50k, 50–150k,
over 150k words) and whether the story is complete. The menus list only values your library has,
most common first, with how many stories each has. Clicking a fandom or pairing on a card filters by
it. The list can be sorted by date added, last site update, publication date, title, length or
favorites.

Pairings are the bracketed groups in the site's character list, such as `[Harry P., Daphne G.]`.

### Translations

**Translate** on a story card picks a target language. The chapters are converted to plain text,
sent to the translation service paragraph by paragraph in batches, and stored, so a story that gains
chapters only needs the new ones translated; with `auto-update` on, that happens by itself after the
new chapters load. Each translation gets its own PDF, and **Download → All files (ZIP)** bundles the
original with every translation.

Two free services are supported:

| Provider | Setup | Notes |
|----------|-------|-------|
| [LibreTranslate](https://github.com/LibreTranslate/LibreTranslate) (default) | Runs in Docker Compose as `libretranslate` | Open source, no key or quota. The first start downloads the language models, a few GB, which takes a while; translations requested before then fail and can be retried |
| [DeepL API Free](https://www.deepl.com/pro-api) | Set `FFREADER_TRANSLATION_PROVIDER=deepl` and `DEEPL_API_KEY` | Better quality; 500,000 characters a month free |
| A local LLM with [Ollama](https://ollama.com), or any OpenAI-compatible API | Set `FFREADER_TRANSLATION_PROVIDER=llm`; see below | Best for fiction: keeps names, tone and dialogue. Free and offline with Ollama, but slow without a GPU |

All providers get the story's source language and the preceding paragraphs as context, so pronouns,
names and tone carry across paragraphs. Lines without letters, such as scene breaks, are kept as
they are.

**LLM translation with Ollama.** Compose includes Ollama under the `llm` profile:

```bash
docker compose --profile llm up -d ollama
docker compose exec ollama ollama pull gemma3:12b   # about 8 GB; gemma3:4b is lighter
FFREADER_TRANSLATION_PROVIDER=llm docker compose up -d api
```

Uncomment the GPU block of the `ollama` service if you have an NVIDIA GPU; on a CPU a chapter can take
several minutes. `FFREADER_LLM_MODEL` picks another model. For a hosted OpenAI-compatible service,
for example one with a free tier, set `FFREADER_LLM_URL` (ending in `/v1`), `FFREADER_LLM_MODEL` and
`FFREADER_LLM_API_KEY`.

When the API runs outside Docker during local development, start the translator on its own with
`docker compose up -d libretranslate`; it listens on `127.0.0.1:5000` (change with
`FFREADER_LT_PORT`). Follow `docker compose logs -f libretranslate` until it reports that it is
running, then press **Try again** on a failed translation.

The translate dialog offers only the languages LibreTranslate has installed. If some are missing,
usually because its first download was interrupted (it doesn't resume one on restart), install them
by hand; this downloads only what is missing:

```bash
docker compose exec libretranslate ./venv/bin/python scripts/install_models.py \
  --load_only_lang_codes en,uk,pl,de,fr,es,it,pt,cs,nl,tr,ru,ja,ko
docker compose restart libretranslate
```

Chrome's built-in page translation can't be used: it isn't exposed to WebDriver and doesn't run in
headless Chrome. Google's unofficial free endpoint rejects automated server traffic, so it isn't
offered either.

A translation never runs while its story is being loaded, checked or deleted; one requested
meanwhile is queued and starts afterwards. Several languages of one story can run at once.

**Stop translating** in a translation's menu stops it after the current chapter; the translated
chapters and their PDF are kept, and the translation shows as `CANCELLED` until you continue it.

### Audiobooks

**Audio** on a story's card narrates the original or any translation with a neural voice. The
speech service (`tts` in Docker Compose) offers two kinds, both free:

- **Natural** voices ([edge-tts](https://github.com/rany2/edge-tts), Microsoft Edge's online read-aloud
  voices) sound closest to a person, and are preferred when available. They need internet access and
  use an unofficial endpoint that could change; set `TTS_EDGE_ENABLED=false` to turn them off.
- [Piper](https://github.com/OHF-Voice/piper1-gpl) voices run on your machine, offline: about 180
  voices in 40+ languages. Each is downloaded (60–110 MB) the first time it is used and kept in the
  `ttsvoices` volume.

The dialog lists the voices for the chosen text, with a recommended voice preselected and a sample
to listen to. Before narrating, the text is tidied: links, markup and scene-break lines are dropped,
shouted words are lowered, and stretched words such as "noooooo" are shortened, with pauses between
sentences and paragraphs.

Chapters are narrated one by one into an MP3 file each (mono, 64 kbps, about 28 MB an hour), and can
be played as soon as each is ready. **Stop narrating** keeps the finished chapters; the audiobook
shows as `CANCELLED` until you continue it. On a normal CPU a medium-quality Piper voice narrates about
35 times faster than real time, a high-quality one about 6 times. When a story or translation gains chapters,
a finished audiobook narrates them too. Choosing another voice narrates the whole book again.

The player stays docked at the bottom of the page while you browse:

- Play, pause, back 10 s and forward 30 s, previous and next chapter, and a seek bar
- Speed from 0.75× to 3× without changing the pitch; each book keeps its own speed
- The listening position is saved on the server, so **Resume** continues where you stopped, on any
  device; it is also shown on the story's card
- Plays the next chapter automatically, and waits for chapters that are still being narrated
- Sleep timer: after 5–60 minutes, with a fade-out, or at the end of the chapter
- Chapter list with each chapter's length and an MP3 download; **Download all chapters (ZIP)** adds
  an `.m3u` playlist for other players
- Lock-screen, notification and headset controls (Media Session)
- Keyboard: Space or K play and pause, ← → or J L skip, P N change chapter, `[` `]` change speed, M mutes

Audiobooks also appear in the card's **Download** menu. Narration runs beside translations, but like
them it holds back loading or reloading the story until it finishes.

### Library settings

The **tune** button in the app bar sets what happens to every story you add. By default each new
story is translated into Ukrainian and gets audiobooks:

1. The story's chapters load.
2. A translation starts for each chosen language, except the language the story is written in.
3. The original is narrated, and each translation is narrated as soon as it finishes.

Each step uses the language's recommended voice. Stories added before a change are left alone;
**Apply to my library** gives every story whatever the current settings call for and it lacks. The
settings are kept in the database. `ffreader.defaults.*` sets their starting values.

### Reading

**Read** on a card opens the story in the app, one chapter at a time. With translations, it asks
which version to read. The reader remembers where you stopped in each version, so **Continue reading**
reopens it at the same paragraph, on any device. The card shows how far you have read.

- Contents, previous and next chapter (← →), Esc or Back to close
- Text size, serif or sans, line spacing, and a light, sepia or dark page, remembered in the browser
- **Listen** plays the version's audiobook from the chapter on screen

### Activity and retrying failed jobs

**Activity** (the clock icon in the header, `/history`) lists every background job, newest first,
grouped by day: loading, loading missing chapters, reloading, checking for new chapters (one story,
or the whole library on schedule), refreshing details, translating, narrating, deleting and retrying.
Each entry shows the story, how it ended, how far it got (for example "12 of 14 chapters"), when it
ran, how long it took, and the error, if any; click a long error to see all of it. Filter by outcome
(**Problems** shows failed, partial and interrupted jobs), by job type, or search the story titles
and errors. **Retry** on a failed entry runs the same job again for that story; clicking a story's
title opens it in the library. Entries are kept for 90 days, and **Clear history** in the page's menu
deletes them sooner. Jobs that were running when the API stopped show as interrupted; the work itself
resumes on the next start, as a new entry.

When anything has failed or finished only partly, the library and the Activity page show
**Retry N failed**. It retries every failed story, translation and audiobook at once, optionally
including partly finished ones. Nothing starts over: stories load only their missing chapters, and
translations and audiobooks fill in the chapters they lack. Stories go first, so a translation of a
story that is retried too waits for it and then translates its new chapters.

### Story statuses

| Status | Meaning | PDF available |
|--------|---------|---------------|
| `PENDING` | Queued, waiting for a worker thread | No |
| `PARSING` | Scraping chapters and building the PDF | No |
| `PARSED` | All chapters loaded and the PDF was generated | Yes |
| `PARSED_PARTIALLY` | Some chapters were loaded, or PDF generation failed; see `errorMessage` | If it was generated |
| `FAILED` | No chapters were loaded; see `errorMessage` | No |

## Quick start with Docker

The only requirement is Docker with the Compose plugin. One command clones, builds and starts it:

```bash
git clone https://github.com/YValerii/FFreader.git && cd FFreader && sh deploy.sh
```

Then open <http://localhost:8081>. The first build takes a few minutes.

Run `sh deploy.sh` again to rebuild everything and restart the containers. Stories and PDFs are kept,
but a restart interrupts any story that is being parsed. Add `--local` to also build on your machine
and run the API unit tests, which needs JDK 25 and a supported Node version.

On Windows, with Docker Desktop running, use `deploy.cmd` instead: double-click it, or run it from a
terminal. It does the same through PowerShell (`deploy.ps1`), without changing the execution policy;
add `-Local` for the local build and tests. From PowerShell you can also run `.\deploy.ps1` directly
if your execution policy allows scripts.

If the project is already cloned, `docker compose up --build -d` from the repository root also starts
it.

Compose starts PostgreSQL, then the API once the database is healthy, then the UI once the API is
healthy. The UI serves the app through nginx and forwards `/api` to the API. PostgreSQL is also
published, on `127.0.0.1:5432` only, for local development.

| Command | What it does |
|---------|--------------|
| `docker compose ps` | Show service status |
| `docker compose logs -f api` | Follow the API logs |
| `docker compose down` | Stop everything and keep your stories |
| `docker compose down -v` | Stop everything and **delete all stories, PDFs, audiobooks and downloaded models** |

To rebuild after changing the code, run `docker compose up --build -d` again.

Compose reads these optional settings from the environment or a `.env` file next to
`docker-compose.yml`:

| Variable | Default | Description |
|----------|---------|-------------|
| `FFREADER_PORT` | `8081` | Port the app is available on |
| `FFREADER_DB_PORT` | `5432` | Port PostgreSQL is published on, on this machine only |
| `POSTGRES_PASSWORD` | `ffreader` | Database password; only takes effect when the database is first created |
| `FFREADER_TTS_PORT` | `5002` | Port the speech service is published on, on this machine only |

The API image runs Google Chrome, which is only published for Linux on amd64. On ARM machines it
runs under emulation, which hasn't been tested.

## Prerequisites for local development

To work on the code without Docker for the apps, you need:

| Tool | Version | Notes |
|------|---------|-------|
| JDK | 25 | `JAVA_HOME` must point to it. The API compiles for Java 25 |
| Node.js | 26 LTS | Angular 22 requires `^22.22.3`, `^24.15.0` or `>=26`; **Node 25 is not supported**. See `FFreader-UI/.nvmrc` |
| Docker | Any recent version | Runs PostgreSQL 18. A local PostgreSQL also works |
| Google Chrome | Latest | WebDriverManager downloads the matching driver when the API starts |

Maven doesn't need to be installed: the API includes the Maven wrapper (`mvnw`), which downloads
Maven 3.10 on first use. On Windows PowerShell, run it as `.\mvnw`.

The API needs internet access at startup to resolve the Chrome driver, and while scraping.

## Running locally

Run each part in its own terminal, starting from the repository root. This uses the same database
as the full Docker setup above. PDFs are stored separately, so downloading a story that the other
setup parsed returns `409` until you submit it again.

**1. Start the database**

```bash
docker compose up -d postgres
```

This starts PostgreSQL on `localhost:5432` with database, user and password all set to `ffreader`.
The API creates the schema itself through Flyway when it starts. Give the database a few seconds on
its first run before starting the API.

For translations and audiobooks, also start the translator and the speech service; they listen on
`127.0.0.1:5000` and `127.0.0.1:5002`:

```bash
docker compose up -d libretranslate tts
```

**2. Start the API**

```bash
cd FFreader-API
./mvnw spring-boot:run
```

The API listens on <http://localhost:8080>. To check it:

```bash
curl "http://localhost:8080/api/fanfics?page=0&size=5"
```

**3. Start the UI**

```bash
cd FFreader-UI
npm ci
npm start
```

Open <http://localhost:4200>, paste a story URL such as
`https://www.fanfiction.net/s/14585136/1/For-Her` and click **Add fanfic**.

**Stopping**

Press `Ctrl+C` in the API and UI terminals, then stop the database:

```bash
docker compose down      # keeps the data; add -v to delete all stories and PDFs as well
```

## Building

```bash
# API: runs the unit tests and produces FFreader-API/target/ffreader-api.jar
cd FFreader-API
./mvnw clean package
java -jar target/ffreader-api.jar

# UI: produces static files in FFreader-UI/dist/ffreader-ui
cd FFreader-UI
npm ci
npm run build
```

The production UI calls the API at the relative path `/api`, so it must be served from the same
origin as the API, for example behind a reverse proxy that forwards `/api` to port 8080 and serves
`dist/ffreader-ui` for everything else. To use another URL, change
[`environment.prod.ts`](FFreader-UI/src/environments/environment.prod.ts). `npm start` uses
[`environment.ts`](FFreader-UI/src/environments/environment.ts), which points to
`http://localhost:8080/api`.

## Testing

```bash
cd FFreader-API
./mvnw test                                 # unit tests; also part of ./mvnw package
docker compose up -d postgres
./mvnw test -Dtest=FanficReparseIT          # parse pipeline on real PostgreSQL, browser mocked
./mvnw test -Dtest=ChromeDriverIT           # starts and closes real Chrome on a local page
```

Neither integration test contacts fanfiction.net. The UI has no automated tests, so `npm test` does
nothing useful yet.

## API reference

| Method | Path | Description | Responses |
|--------|------|-------------|-----------|
| `POST` | `/api/fanfics` | Queue a story; body: `{ "url": "https://www.fanfiction.net/s/..." }` | `202`, `400` invalid URL, `503` queue full |
| `GET` | `/api/fanfics?page=&size=&sort=` | List stories, newest first (default page size 10). Filters: `q` (words in title, description, characters, fandom or genre), `category`, `fandom`, `genre`, `rating`, `language`, `character` (each repeatable), `pairing`, `hasPairing`, `minWords`, `maxWords`, `completed`, `status`. `sort` is one of `createdAt`, `title`, `words`, `favs`, `follows`, `reviews`, `publishedAt`, `siteUpdatedAt`, `chaptersCount`, with `,asc` or `,desc` | `200` |
| `GET` | `/api/fanfics/facets` | The values stories have for each filter, with counts | `200` |
| `GET` | `/api/fanfics/{id}` | Get one story and its status | `200`, `404` |
| `GET` | `/api/fanfics/{id}/download` | Download the PDF | `200`, `404`, `409` not ready |
| `DELETE` | `/api/fanfics/{id}` | Delete a story with its chapters, extraction files, translations and PDFs | `204`, `404`, `409` busy |
| `POST` | `/api/fanfics/{id}/update` | Load only missing chapters, such as newly published ones | `202`, `404`, `409` busy |
| `POST` | `/api/fanfics/{id}/reload` | Delete the chapters and PDF and load the whole story again | `202`, `404`, `409` busy |
| `POST` | `/api/fanfics/{id}/check-updates` | Check the site for new chapters, in the background | `202`, `404`, `409` busy |
| `POST` | `/api/fanfics/{id}/refresh-info` | Reload only the story's details, in the background, and rebuild its PDF | `202`, `404`, `409` busy |
| `POST` | `/api/fanfics/check-updates` | Check every loaded story, in the background | `202` |
| `GET` | `/api/fanfics/{id}/download/all` | ZIP of the original PDF and every finished translation | `200`, `404`, `409` nothing ready |
| `GET` | `/api/translations/languages` | Target languages on offer, as ISO 639-1 codes | `200` |
| `GET` | `/api/fanfics/{id}/translations` | List a story's translations | `200`, `404` |
| `POST` | `/api/fanfics/{id}/translations` | Translate; body: `{ "language": "uk" }`. For an existing language, translates only new chapters | `202`, `400` unsupported language, `404`, `409` nothing loaded |
| `GET` | `/api/fanfics/{id}/translations/{lang}/download` | Download a translated PDF | `200`, `404`, `409` not ready |
| `POST` | `/api/fanfics/{id}/translations/{lang}/cancel` | Stop a queued or running translation, keeping what is done | `200`, `404` |
| `DELETE` | `/api/fanfics/{id}/translations/{lang}` | Delete a translation and its PDF | `204`, `404`, `409` in progress |

Story responses include `newChaptersCount`, `missingChaptersCount`, `lastCheckedAt`,
`checkingForUpdates`, a `translations` array with each language's status and progress, and an
`audiobooks` array with each audiobook's status, progress, voice and listening position.

Audiobooks are addressed by their source: `original`, or a translation's language code.

| Method | Path | Description | Responses |
|--------|------|-------------|-----------|
| `GET` | `/api/audio/voices` | Voices of the speech service | `200`, `503` not running |
| `GET` | `/api/audio/voices/{voice}/sample?speaker=` | A short MP3 sample of a voice | `200`, `404`, `503` |
| `GET` | `/api/fanfics/{id}/audio` | List a story's audiobooks | `200`, `404` |
| `POST` | `/api/fanfics/{id}/audio` | Narrate; body: `{ "source": "original", "voice": "en_US-lessac-medium", "speaker": null }`. Voice defaults to the language's recommended one; for an existing audiobook with the same voice, narrates only missing chapters | `202`, `400` unknown voice or source, `404`, `409` no text or busy |
| `GET` | `/api/fanfics/{id}/audio/{source}` | An audiobook with its chapters | `200`, `404` |
| `POST` | `/api/fanfics/{id}/audio/{source}/cancel` | Stop a queued or running narration, keeping finished chapters | `200`, `404` |
| `DELETE` | `/api/fanfics/{id}/audio/{source}` | Delete an audiobook and its MP3s | `204`, `404`, `409` in progress |
| `GET` | `/api/fanfics/{id}/audio/{source}/chapters/{n}` | A chapter's MP3; supports `Range` for seeking; `?download=true` saves it | `200`, `206`, `404` |
| `GET` | `/api/fanfics/{id}/audio/{source}/download` | ZIP of every narrated chapter with an `.m3u` playlist | `200`, `404`, `409` nothing narrated |
| `PUT` | `/api/fanfics/{id}/audio/{source}/position` | Save the listening position; body: `{ "chapter": 3, "positionSeconds": 812.4, "playbackRate": 1.25 }` | `204`, `400`, `404` |

The reader addresses a version the same way, by `original` or a translation's language code.

| Method | Path | Description | Responses |
|--------|------|-------------|-----------|
| `GET` | `/api/fanfics/{id}/read/{source}` | Chapter list and the saved reading position | `200`, `400` bad source, `404` |
| `GET` | `/api/fanfics/{id}/read/{source}/chapters/{n}` | A chapter's heading, title and paragraphs | `200`, `404` |
| `GET` | `/api/jobs/history?type=&outcome=&fanficId=&q=&page=&size=` | Job history, newest first; `type` and `outcome` can be repeated; at most 100 per page | `200` |
| `DELETE` | `/api/jobs/history` | Delete every finished history entry | `204` |
| `GET` | `/api/jobs/failed` | How many stories, translations and audiobooks failed or finished partly | `200` |
| `POST` | `/api/jobs/retry-failed` | Retry them; optional body `{ "stories": true, "translations": true, "audiobooks": true, "includePartial": true }` | `202` |
| `PUT` | `/api/fanfics/{id}/read/{source}/position` | Save the reading position; body: `{ "chapter": 3, "paragraph": 12, "progress": 0.41 }` | `200`, `400`, `404` |
| `GET` | `/api/settings` | The library settings | `200` |
| `PUT` | `/api/settings` | Change them; body: `{ "translateLanguages": ["uk"], "narrate": true }` | `200`, `400` unsupported language |
| `POST` | `/api/settings/apply` | Give every story what the settings call for; returns the translations and audiobooks started | `202` |

Story responses also include `readingPositions`, one per version that has been opened in the reader.

Errors are returned as JSON with `timestamp`, `status`, `error` and `message` fields.

## Configuration

API settings are in
[`application.yml`](FFreader-API/src/main/resources/application.yml). Each one can be overridden
with an environment variable.

| Property | Environment variable | Default | Description |
|----------|----------------------|---------|-------------|
| `spring.datasource.url` | `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/ffreader` | Database URL |
| `spring.datasource.username` | `SPRING_DATASOURCE_USERNAME` | `ffreader` | Database user |
| `spring.datasource.password` | `SPRING_DATASOURCE_PASSWORD` | `ffreader` | Database password |
| `server.port` | `SERVER_PORT` | `8080` | API port |
| `ffreader.scraper.headless` | `FFREADER_SCRAPER_HEADLESS` | `true` | Set to `false` to watch the browser |
| `ffreader.scraper.page-load-timeout-seconds` | `FFREADER_SCRAPER_PAGELOADTIMEOUTSECONDS` | `120` | Page load timeout |
| `ffreader.scraper.pool-size` | `FFREADER_SCRAPER_POOLSIZE` | `10` | Core worker threads; the maximum is twice this value |
| `ffreader.storage.extraction-dir` | `FFREADER_STORAGE_EXTRACTIONDIR` | `/tmp/ffreader/extractions` | Extraction files |
| `ffreader.storage.pdf-dir` | `FFREADER_STORAGE_PDFDIR` | `/tmp/ffreader/pdfs` | Generated PDFs |
| `ffreader.cors.allowed-origins` | `FFREADER_CORS_ALLOWEDORIGINS` | `http://localhost:4200` | Comma-separated list of allowed origins |

| `ffreader.updates.enabled` | `FFREADER_UPDATES_ENABLED` | `true` | Check stories for new chapters in the background |
| `ffreader.updates.check-interval` | `FFREADER_UPDATES_CHECKINTERVAL` | `PT6H` | Time between background checks (ISO-8601) |
| `ffreader.translation.provider` | `FFREADER_TRANSLATION_PROVIDER` | `libretranslate` | `libretranslate`, `deepl` or `llm` |
| `ffreader.translation.libretranslate-url` | `FFREADER_TRANSLATION_LIBRETRANSLATEURL` | `http://localhost:5000` | LibreTranslate address |
| `ffreader.translation.deepl-api-key` | `FFREADER_TRANSLATION_DEEPLAPIKEY` | | DeepL key; Compose passes `DEEPL_API_KEY` |
| `ffreader.translation.llm-url` | `FFREADER_TRANSLATION_LLMURL` | `http://localhost:11434/v1` | OpenAI-compatible API; Compose passes `FFREADER_LLM_URL` |
| `ffreader.translation.llm-model` | `FFREADER_TRANSLATION_LLMMODEL` | `gemma3:12b` | Model name; Compose passes `FFREADER_LLM_MODEL` |
| `ffreader.translation.llm-api-key` | `FFREADER_TRANSLATION_LLMAPIKEY` | | Bearer key, if the service needs one; Compose passes `FFREADER_LLM_API_KEY` |
| `ffreader.translation.languages` | `FFREADER_TRANSLATION_LANGUAGES` | `en,uk,pl,de,fr,es,it,pt,cs,nl,tr,ru,ja,ko` | Target languages offered; keep in step with `LT_LOAD_ONLY` in Compose |
| `ffreader.translation.pool-size` | `FFREADER_TRANSLATION_POOLSIZE` | `2` | Translations that run at the same time |
| `ffreader.translation.auto-update` | `FFREADER_TRANSLATION_AUTOUPDATE` | `true` | Translate new chapters after a story gains them |
| `ffreader.audio.tts-url` | `FFREADER_AUDIO_TTSURL` | `http://localhost:5002` | Speech service address |
| `ffreader.audio.dir` | `FFREADER_AUDIO_DIR` | `/tmp/ffreader/audio` | Narrated MP3s |
| `ffreader.audio.pool-size` | `FFREADER_AUDIO_POOLSIZE` | `1` | Audiobooks narrated at the same time; narration is CPU-heavy |
| `ffreader.audio.max-chunk-chars` | `FFREADER_AUDIO_MAXCHUNKCHARS` | `1500` | Text sent to the speech service per request |
| `ffreader.audio.auto-update` | `FFREADER_AUDIO_AUTOUPDATE` | `true` | Narrate new chapters after a story or translation gains them |
| `ffreader.defaults.translate-languages` | `FFREADER_DEFAULTS_TRANSLATELANGUAGES` | `uk` | Starting value of the languages new stories are translated into, comma-separated; empty for none |
| `ffreader.history.retention` | `FFREADER_HISTORY_RETENTION` | `P90D` | How long job history is kept; `P0D` keeps it forever |
| `ffreader.defaults.narrate` | `FFREADER_DEFAULTS_NARRATE` | `true` | Starting value of whether new stories and translations get audiobooks |

On Windows, `/tmp/...` resolves against the current drive, for example `E:\tmp\ffreader`.

The speech service reads `TTS_EDGE_ENABLED` (default `true`) and `TTS_PREFERRED_ENGINE` (`edge` or
`piper`, default `edge`), which decides whose voice is recommended.

## PDF text support

PDFs embed the fonts in `FFreader-API/src/main/resources/fonts`, choosing the first one that has each
character: DejaVu Sans (Latin, Cyrillic, Greek and more), then Noto Sans SC (Chinese, Japanese), then
Noto Sans KR (Korean). The large fonts are only read when a story needs them. These fonts add about
19 MB to the jar.

## Known limitations

- **Some scripts don't render properly.** Characters no bundled font covers, such as most emoji and
  Indic scripts, appear as `?`. Right-to-left and connected scripts such as Arabic and Hebrew aren't
  shaped or reordered, so they will not read correctly.
- **Scraping depends on the site.** Bot protection or markup changes on fanfiction.net can make
  jobs end as `FAILED` or `PARSED_PARTIALLY`.
- **Machine translation quality varies.** LibreTranslate is noticeably weaker than DeepL or an LLM, and
  translated PDFs use the same fonts, so the limits above apply to the target language too.
- **There is no authentication.** Run it locally only.
