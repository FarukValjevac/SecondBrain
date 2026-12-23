# Development guide

See the [README](../README.md) for prerequisites, setup, startup, tests, and shutdown. This guide covers configuration and diagnostics for the implemented application.

## Configuration

### Database

| Setting             | Default       | Purpose                              |
| ------------------- | ------------- | ------------------------------------ |
| `POSTGRES_PASSWORD` | Required      | Password for the local database user |
| `POSTGRES_DB`       | `secondbrain` | Database name                        |
| `POSTGRES_USER`     | `secondbrain` | Database user                        |
| `POSTGRES_PORT`     | `5432`        | Local database port                  |

These settings can be supplied through `.env` or environment variables. For an existing database, the application also accepts standard Spring settings: `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD`. That database must have pgvector installed and permit the configured user to enable the extension.

Compose uses `pgvector/pgvector:0.8.7-pg18-bookworm` and binds PostgreSQL to `127.0.0.1:5432` by default. Its named volume preserves data across `docker compose down`. PostgreSQL's initial user, password, and database settings apply when the volume is first initialized; editing `.env` later does not change existing database credentials.

### Original document storage

The upload size limit defaults to `10MB` per file (`secondbrain.documents.max-upload-size`). The browser form accepts up to 10 files at once (`secondbrain.documents.max-files-per-upload`, 1–100) in one request of at most `50MB` (`secondbrain.documents.max-upload-request-size`, at least the per-file limit); `server.tomcat.max-swallow-size` is `64MB` so an oversized request still gets a readable error page. The private original-file directory defaults to `./data/documents` (`secondbrain.documents.storage-directory`), relative to the application's working directory. The default directory is excluded from Git and is not served as a web resource. On POSIX filesystems, new storage directories and files receive owner-only permissions; an existing directory with group or other access is rejected. Other filesystems use their normal access controls. Both settings can be overridden with Spring environment variables such as `SECONDBRAIN_DOCUMENTS_MAX_UPLOAD_SIZE` and `SECONDBRAIN_DOCUMENTS_STORAGE_DIRECTORY`.

The same upload limit applies while parsing multipart file parts and while streaming the original into private storage. The total multipart request is bounded at that limit plus 1 MiB for headers and form fields; both bounds follow the configured upload limit.

Tomcat may need to read and discard the rest of a rejected upload before the browser can receive its error response. `server.tomcat.max-swallow-size` is set to `16MB`, allowing an 11 MiB oversized-file check to return the form's error feedback with the default 10 MB upload limit. This does not increase the accepted file/request limits. Larger rejected bodies can still exhaust this finite discard bound and cause a connection reset; review this setting when changing the upload limit. See [Tomcat's maxSwallowSize](https://tomcat.apache.org/tomcat-11.0-doc/config/http.html).

### Abandoned-file cleanup

The application periodically removes old originals that have no document metadata. This covers files left by a crash before acceptance committed, including partial writes. It retains files owned by any document state, recent files, symbolic links, directories, and unrelated filenames. Cleanup skips deletion while an upload is writing or committing; a database lookup failure stops that batch and retains the file.

| Setting                                      | Default | Allowed values          |
| -------------------------------------------- | ------- | ----------------------- |
| `secondbrain.documents.cleanup.enabled`      | `true`  | `true` / `false`        |
| `secondbrain.documents.cleanup.grace-period` | `1h`    | 1 minute through 7 days |
| `secondbrain.documents.cleanup.interval`     | `1m`    | 1 second through 1 hour |
| `secondbrain.documents.cleanup.batch-size`   | `100`   | 1 through 1000 entries  |

The first batch starts after one interval; each later batch starts one interval after the previous batch finishes. The batch size bounds all inspected directory entries, including retained and unrelated entries. A cursor continues across batches and starts a new scan after reaching the end; it closes at shutdown and restarts from the beginning after an application restart. Ownership lookups have a five-second JDBC query timeout. Disabling durable events also disables cleanup.

Run one application process for each storage directory and keep that directory paired with its database. Upload/cleanup protection is shared within the process; sharing a folder across multiple processes or changing its database is unsupported.

After restarting with `./mvnw spring-boot:run`, look for JSON console entries with `operation=original_cleanup`. Successful batches report `inspected`, `deleted`, and `busy` counts; failures report the fixed `STORAGE_OR_DATABASE_UNAVAILABLE` code. No filenames, paths, document text, or exception details are logged. `busy` means deletion was deferred because an upload was protected. These are original-file cleanup diagnostics; document extraction uses the durable event worker.

To exercise cleanup with isolated temporary files and a controlled clock:

```sh
./mvnw -Dtest=OriginalFileReconcilerTest,DocumentAcceptanceServiceTest test
```

Run `./mvnw verify` for the PostgreSQL restart and concurrent-upload checks as well.

### HTTP port

To use another application port on macOS/Linux:

```sh
SERVER_PORT=8081 ./mvnw spring-boot:run
```

### Executable JAR

Build and run the packaged application:

```sh
./mvnw verify
java -jar target/secondbrain-0.1.0-SNAPSHOT.jar
```

It serves the same local URL and reads configuration from the working directory, just like the Maven startup command.

## Removed features and their data

Answer ratings, flashcards and quizzes were removed from the application earlier; migration V26 (`drop_removed_feature_tables`) drops their tables (`answer_feedback`, `answer_feedback_sources`, `flashcards`, `quizzes`, `quiz_questions`) and trigger functions, so the private questions, answers and study text they held are deleted for good. The related-documents search and the standalone passage page were removed as well.

## Static files and caching

`web.StaticResources` serves stylesheets, fonts and icons under content-hashed names (`/css/app-<md5>.css`); Thymeleaf `@{...}` links and `url(...)` references in the stylesheet are rewritten automatically. Those files are cached for a year (`Cache-Control: max-age=31536000, public, immutable`): a changed file gets a new name. Scripts are hashed too, but sent with `Cache-Control: no-cache`, because module imports such as `./dialogs.js` keep their plain names; browsers revalidate them (a cheap 304) and never run an outdated copy. The `dev` profile sets `secondbrain.web.static-max-age=0s`. Check with `./mvnw -Dit.test=StaticResourcesIT verify`.

The sidebar's chats and folder tree are lazy model values: they are read only when a rendered page uses them, so redirects and the conversation fragment cost no query. A reopened chat looks up the sources of all its answers in one read.

## Development reload

Start PostgreSQL as described in the README, then run:

```sh
./mvnw -Pdev spring-boot:run
```

The Maven `dev` profile adds Boot-managed DevTools 4.1.1 and activates the Spring `dev` settings. Those settings read templates and static files directly from `src/main/resources` using filesystem locations, with their caches disabled. Application configuration and migrations remain on the normal compiled classpath. Normal startup uses `./mvnw spring-boot:run`; DevTools is absent from the default dependency set and excluded from executable JARs by Spring Boot's packaging defaults.

- **HTML/CSS:** save the template or stylesheet and refresh the browser. No compilation or application restart is required. Browser refresh is manual; the LiveReload server is disabled.
- **Java:** save the code, then run the following in another terminal from the project root:

    ```sh
    ./mvnw compile
    ```

    DevTools detects changed compiled classes and automatically restarts the application context. Wait for the startup log before making another request. This resets in-memory metrics; committed documents and events remain in their configured database/storage.

- **IDE builds:** an IDE that compiles changed Java classes into `target/classes` can replace the manual compile command. Saving source alone does not compile Java, and IDE output in another directory will not update the Maven-launched application.
- **Dependency/build changes:** stop and relaunch the Maven command after changing `pom.xml`. Changes to classpath application properties can trigger a restart; changes to the external `.env` require a manual restart.

To check the setup, make a temporary text change in `src/main/resources/templates/library.html`, refresh and confirm it appears, then revert it. For Java, temporarily append `" (reload check)"` to the `maximumUploadSize` model value in `LibraryController.java`, compile, and confirm a new startup log and the marker next to the form's size limit; revert and compile again. Stop the existing normal-mode process before starting development mode on the same port. Do not edit applied Flyway migrations to test reloads.

If tests report missing application settings, missing templates, or missing tables after finding zero Flyway migrations, stop any development process started with the older build configuration. Run `./mvnw clean verify` to restore and check the compiled resources, then relaunch development mode. The previous Maven `addResources` setting removed resource copies from `target/classes`; the current configuration preserves them for tests. Relaunching the old process once is necessary because it keeps its original Maven configuration.

The [DevTools reference](https://docs.spring.io/spring-boot/reference/using/devtools.html) explains restart behavior; the [Maven plugin reference](https://docs.spring.io/spring-boot/maven-plugin/run.html) documents how `addResources` removes duplicate output resources.

## Uploading documents in the browser

Open the library at [http://127.0.0.1:8080/library](http://127.0.0.1:8080/library), choose one supported file (PDF, Word `.docx`, HTML, Markdown or UTF-8 text) and select **Upload document**. The page displays the supported extensions and configured size limit. A successful submission returns to the library with **Saved and queued** and status **QUEUED**. Validation or storage failures return to the form with a safe error message; select a file again to retry.

To upload several files, select them together in the file picker or drop them onto the **Add a document** card, then select **Upload document**. Dropping only fills the picker; nothing is sent until you submit. Each file is checked and saved on its own: the library shows **N of M files saved** with one line per file, linking saved documents and giving the reason for each rejected one, so one unsupported or empty file never blocks the others. A single file behaves as before. The JSON endpoint `POST /documents` still takes exactly one file.

The browser uses a normal multipart form and a `303 See Other` redirect after submission. Feedback appears once; refreshing the resulting page does not repeat the upload. **Your documents** lists stored uploads with their processing states and detail links, newest first, with 50 per page. Use **Previous** and **Next** for other pages; refresh to update processing states. When durable events are disabled, the form is hidden and the library reports that it is unavailable.

Allow cookies for the local application to receive this feedback. Sessions use cookies only (`server.servlet.session.tracking-modes=cookie`), so redirects keep the library URL `/` without adding a session ID. After changing application configuration, restart the server and check the first upload in a fresh browser session as well as subsequent uploads.

### Interface shell and design system

Every page renders inside one shared shell (`templates/fragments/shell.html`): a skip link, a sidebar with **Ask**, **Library** and **Search** (Ask appears only when questions are enabled, via `ShellModel`), an **Add document** button, and the page content. The current page is marked with `aria-current="page"`. On screens narrower than 48rem every page gets the full screen under the same compact top bar: the menu button on the left (where the sidebar opens), the app name, and **Jump to…** on the right. Page padding and heading sizes are the same on every page. Page content never grows wider than the screen: the content grid lets its items shrink below their natural width, and reading text breaks long links, dotted lines and long words where needed. With JavaScript, all navigation, the folder list and **Add document** live in a native modal `<dialog>` drawer opened by the menu button, which handles focus, Escape and making the page inert. Without JavaScript, the links stay a scrollable row under the bar.

The look is "Frost and slate": a cool off-white ground, slate ink and one teal accent (`#0d7480`, `#4fb6c2` in dark mode), hairline borders instead of heavy shadows, one soft radius scale and one card style. Type is IBM Plex Sans for the interface and IBM Plex Mono for small labels, served from `static/fonts` (SIL Open Font License, `OFL-IBM-Plex.txt`) so the browser never contacts a font service; reading keeps a book serif. Buttons step up on hover and press on click, linked cards lift 2px and the home page enters once, all switched off under reduced motion. The logo, "Two minds" (two overlapping circles, your mind and your second brain, meeting in white), is the browser-tab icon (`favicon.svg` with `favicon-32.png` and `apple-touch-icon.png` fallbacks) and the sidebar mark. Lists show readable dates ("Today, 14:30", "Yesterday, 09:05", "22 Nov 2025", `DateLabels`) while each `<time datetime>` keeps the exact instant.

`static/css/app.css` is organised in cascade layers (`reset, tokens, base, layout, components, utilities`) so priority never depends on selector specificity. Each layer is declared in one block, with its sections (conversation, library, palette, folders, reading, phone layout, notes, error page…) as commented parts inside it; a selector is styled in one place unless a later rule deliberately overrides it (for example a hover state after the current-page state). There is one breakpoint, `48rem`, where the phone layout starts. Colours, type, spacing, radius, shadows and motion are tokens on `:root`. The dark theme changes only role tokens, so components never branch on the theme. Page navigations cross-fade with view transitions only when the user has not asked for reduced motion, and the sidebar stays still during them. The app adds no build step and no runtime dependency.

### Conversation home and saved chats

`GET /` starts a new chat (`HomeController`, `templates/home.html`). With questions enabled it shows a centred ask box over the whole library or a folder; otherwise it explains that questions are off and links to the library. `static/js/chat.js` sends each question to `POST /questions/turn`, which runs exactly the same validation, retrieval and citation checks as `/questions`, and returns one server-rendered `<li class="turn">` from `templates/fragments/answer.html`; the script inserts it through a `<template>` element, so all escaping stays on the server. Enter sends unless an input method is composing; Shift+Enter adds a line; one question is in flight at a time.

Chats are saved like in the Claude app. Every answered question (and every "insufficient information" reply) is stored in its conversation in the local database (`conversations`, `conversation_turns`, `conversation_turn_sources`, migration V23): the question, the scope (whole library or folder), the answer text and references to the cited passages — never a copy of document text. The first question starts a chat titled after it; the page address changes to `/chats/<id>` and the chat appears at the top of the sidebar's **Chats** list (12 most recent, plus **All chats**). Opening a chat shows its turns with numbered citations; sources are looked up again, and a source whose document was deleted or reprocessed shows as "no longer available". Asking in an open chat continues it: the previous question is added to the retrieval and answer prompt as context ("Earlier question in this conversation …") so follow-ups like "and why?" work, while only your own question is shown and saved. A chat can be renamed or deleted from its header; **All chats** (`/chats`) lists every chat with **Delete all**. Deleting a chat never affects documents. Without JavaScript the ask box posts to `/chats/ask`, which answers, saves and redirects to the chat. Chat pages are `no-store` and `no-referrer`; questions and answers are never logged.

### Library and document pages

The library at `/library` shows each document as a card: a type label taken from the name's extension (display only, via `FileTypeLabel`; names without a short extension show **Document**), the text-extraction state, processing progress, and **Ask**/**Delete** actions. The whole card opens the document through its title link, and the actions stay separately focusable. Cards form one column in a narrow container and a grid once their container is at least 34rem wide (a container query, so the layout follows the space the cards get rather than the window). `static/js/library.js` reveals a **Filter this page** box that hides non-matching cards as you type and announces only the match count. Without JavaScript the box stays hidden and every card is shown. The upload area is a dashed drop zone that highlights while files are dragged over it or a control inside it has focus.

The document page opens with a header: type label and name, extraction state and web source, then one labelled action group (**Ask about this document**, **Delete document**). Deletion still goes through its confirmation page. Processing progress, the document itself (see [Reading a document](#reading-a-document)) and the summary follow as separate cards.

### Command palette, shortcuts and toasts

Every page carries a command palette, a shortcut help dialog and a notification stack in the shell. All three stay inert without JavaScript. `static/js/app.js` loads small modules (`dialogs.js`, `palette.js`, `toasts.js`) and reveals the **Jump to…** button in the sidebar.

| Shortcut     | Action                                                                                  |
| ------------ | --------------------------------------------------------------------------------------- |
| Ctrl+K or ⌘K | Open or close the command palette (works even while typing, because it inserts no text) |
| `/`          | Focus the ask box on the home page, or the query box on Search and Questions            |
| `?`          | Show the keyboard shortcuts                                                             |
| Esc          | Close the open dialog                                                                   |

`/` and `?` do nothing while focus is in a field or a dialog is open. The palette is a native modal `<dialog>` opened with `showModal()`, so the browser makes the page inert, keeps focus inside and returns it to where it was on close. Its input is a combobox over a server-rendered list of pages and actions (only enabled features appear). Typing filters the list, the arrow keys, Home and End move the highlighted option, and Enter opens it. Both dialogs use `closedby="any"` so a click outside closes them, with a pointer-based fallback for browsers without `closedby`.

One-time success messages (upload receipt, deletion, retry, summary request, folder and chat changes) are marked `data-toast`. `toasts.js` moves them into one `popover="manual"` stack in the top layer. Each toast stays until it is dismissed, is announced politely (through `ariaNotify()` where available, otherwise a hidden live region) and has a keyboard-reachable dismiss button. Errors stay inline in the page. Without JavaScript or the Popover API, the same messages remain ordinary notices in the page.

### Search results

Search results are passage cards: the document's type label and name, page and line location, the escaped excerpt, **Open source passage** and, when questions are enabled, **Ask about this document**.

### Highlights and notes

In the reading view (or the lines view), select text: a small toolbar appears with four colours and **Add note**. Saving highlights the lines the selection covers (line-level, so highlights stay exact across both views and never depend on how the reading view joins lines); the quote is taken from the stored lines on the server, not from the browser. Each document page lists its **Highlights & notes** (jump to the lines, edit the note or colour, remove), and **Notes** in the sidebar (`/notes`) shows all highlights newest first with a filter over quotes, notes and document names. Without JavaScript, **Highlight lines by number** does the same. Highlights belong to one extraction of a document (`document_highlights`, migration V25): reprocessing hides them because line numbers may change, and deleting the document removes them. Notes are stored only locally, are never logged, and the Notes page is `no-store`.

### Duplicate uploads

Every stored original has a SHA-256 content fingerprint. After a file upload or web import, the library looks for other visible documents with the same fingerprint and, if there are any, shows **Already in your library** with a link to the earlier copy (and its folder) and **Delete the new copy**, which opens the normal deletion confirmation. The upload itself is never blocked, so keeping both stays possible; deleted documents do not count. Batch uploads report each file separately.

### Folders

**Manage folders** on the library opens `/folders`. Create a folder with a name, an optional parent ("Inside") and a colour; folders nest up to three levels and at most 200 exist. Names are unique among siblings regardless of case. Each folder can be renamed, recoloured, given a subfolder or deleted. Deleting asks first and never deletes documents: they and any subfolders move one level up (top-level folders release their documents to **Unfiled**).

The library is browsed like a file explorer. Its top shows coloured folder cards (with document and subfolder counts, including subfolders) and the **Unfiled documents**; opening a folder (`/library?folder=<id>`) shows a clickable path such as **Library › Psychology › Cognitive biases**, its subfolders and its own documents, with **New subfolder** and **Delete folder** in the header. Documents come first and the upload area follows, preset to the open folder. Top-level folders are listed in the sidebar (and drawer), and every folder can be reached by typing its name in **Jump to…** (Ctrl/⌘K). With JavaScript, a document card can be dragged onto a folder card or a breadcrumb (Library means Unfiled) to move it; the move is announced and the card leaves the view. The document page's **Move** form does the same without JavaScript or a pointer. An unknown folder address returns 404.

A folder is also a scope. Its page offers **Ask this folder** (opens the conversation with the folder preselected), and **Search this folder**. The home ask box gets a menu (**Whole library** or any folder; it submits `scope=folder:<id>`), and the question and search pages get **A folder and its subfolders** with a folder menu (`scope=folder` plus `folder=<id>`). The server resolves the folder to the visible documents in it and all its subfolders and hands them to the existing selected-documents scope, so retrieval, visibility and citation checks are unchanged; answers show "Scope: Psychology › Biases (including subfolders)". An empty folder answers "No documents in this folder" instead of searching everything; a folder with more than 10,000 documents asks you to pick a subfolder (hand-picked selections stay limited to 100 ticked documents); a deleted folder returns 404.

Once a folder exists, the upload and **Import a web page** forms show **Save to folder**; the document is filed in the same database transaction that saves it. The document page shows its folder as a coloured chip and offers **Folder → Move**. Documents uploaded before folders existed are unfiled; nothing is re-uploaded or re-indexed. Folder names are never logged.

### Reading a document

The document page has a **Document** card with three views, switched by links (`?view=original|reading|lines`) that work without JavaScript:

- **Original** (PDFs, and their default): the stored original in the browser's own PDF viewer, in a tall frame fitted to the page width (`#view=FitH`), embedded from `GET /documents/{id}/original`. That endpoint streams only visible documents. PDFs go inline as `application/pdf`; everything else, and any `?download=1` request, goes as an `application/octet-stream` attachment, so an imported HTML page never runs in the app. Responses are `no-store`, `nosniff`, `no-referrer` and `frame-ancestors 'self'`. **Download original** is offered for every type. Phone and tablet browsers cannot show a PDF inside a page, so on narrow or touch screens the embedded viewer is replaced by **Open PDF** (the phone's own viewer) and **Read it here instead**; desktops keep the embedded viewer.
- **Reading view** (default for other types): a book-like column rebuilt from the extracted lines. Wrapped lines join into paragraphs; a word split by a hyphen at a line break is rejoined; Markdown `#` headings and `-`/`1.` list items are recognised; the first short line becomes the title and short standalone lines that introduce text become headings; PDF page breaks are marked. Every source line keeps its `line-N` anchor (blank lines as empty anchors), so source links still land on the right place and highlight it.
- **Long documents** are shown one section at a time in the reading and lines views: 20 PDF pages, or 1,000 lines for documents without pages (`DocumentInspectionService.findSection`). Navigation above and below the text offers **Previous**, **Next** and a jump menu ("Pages 21–40"); `?part=N` picks a section and out-of-range numbers show the nearest one. Source links (`from`) and highlight links (`at`) open the section holding their line. Short documents show no navigation. Only the section's lines are read from the database and rendered.
- **Cited passages**: source links in answers, saved chats, summaries and search results open the reading view with the cited line range (`?view=reading&from=12&to=18#line-12`). Those lines are highlighted and scrolled into view, with **Remove highlight** above the text; malformed or very long ranges (over 500 lines) are ignored. The older passage page (`/documents/{id}/passages/{passageId}`) was removed (US-13-06); old bookmarks now show the styled 404 page.
- **Lines**: the exact extracted lines with line numbers and a page label where a page starts, as used for search and citations.

Word documents have no browser viewer, so they use the reading view and download.

### Page appearance and form behavior

Pages follow the operating system's light or dark setting (`color-scheme` plus a dark palette in `static/css/app.css`); form controls, scrollbars and checkboxes are themed to match. Colors are CSS custom properties on `:root`, and text, control borders and focus rings meet WCAG contrast minimums in both palettes.

`static/js/forms.js` guards forms. After a form passes its built-in validation, it ignores further submissions of that form, so a double click cannot send a second upload, search or question to the provider. Forms still submit normally without it, and the server keeps all checks. A page restored with the browser's Back button accepts submissions again.

Search results add a visually hidden document name to each **Open source passage** link so screen-reader link lists can tell them apart. A rejected search or question links its error message to the input with `aria-describedby`. Check with `./mvnw -Dtest=LibraryControllerTest,SearchControllerTest,QuestionControllerTest test`.

### Browser and restart walkthrough

Use small, non-sensitive UTF-8 fixtures. Return to document details through **Your documents** on the library page.

1. Start the database and application using the README. Open the library in a fresh browser session with cookies enabled. Check the form at desktop and narrow window widths.
2. Upload one non-empty TXT file and one Markdown file. Each should return to `/` with **Saved and queued** and **QUEUED**, including the first upload in the fresh session. Follow **Open document** and wait for **EXTRACTED**; verify Unicode, blank lines, and numbered source anchors.
3. Refresh after success. The message should disappear and the browser should not resubmit the file. The database should still contain one accepted record per submission.
4. Submit an empty file and a TXT file larger than the displayed limit. Each should return to the form with a useful error and no success message or new accepted record. The native file picker filters unsupported extensions; use the [HTTP check](#uploading-documents-over-http) below to verify server-side rejection too. Select the file again when retrying.
5. Use [database inspection](#database-inspection) to record the two document IDs, storage keys, checksums, and correlated events. Check that each `<storage_key>.original` exists in the configured storage directory and matches its source file.
6. Stop the application with `Ctrl+C`, then start it again from the same working directory with the same configuration. Repeat the database and original-file checks: IDs, bytes, checksums, and events should remain unchanged, and extracted text should remain available at the saved document URLs. If checking Compose persistence too, run `docker compose down`, bring PostgreSQL back using the README command, and restart the application.

Rollback, interrupted writes, abandoned-file recovery, and concurrent acceptance use isolated automated fixtures; see [verification](#verification-and-formatting). Passing this browser walkthrough does not replace `./mvnw verify`.

## Supported formats

| Extension                                                                                                                                                                                                                                                 | Stored as  | How it is read                                                                                                                                                                                                                                                                                                   |
| --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `.pdf`                                                                                                                                                                                                                                                    | `PDF`      | Selectable text per physical page; see [PDF support and limits](#pdf-support-and-limits).                                                                                                                                                                                                                        |
| `.docx`                                                                                                                                                                                                                                                   | `DOCX`     | Body text of `word/document.xml`: one line per paragraph, tabs and line breaks kept. Headers, footers, comments, footnotes, deleted revisions, field codes and images are ignored.                                                                                                                               |
| `.html`, `.htm`                                                                                                                                                                                                                                           | `HTML`     | Visible text: scripts, styles and comments are dropped, block elements such as `<p>`, `<li>` and `<h1>` become lines, and named entities (Latin-1 letters such as `&auml;` and `&szlig;`, plus common typography such as `&mdash;` and `&hellip;`) and numeric entities are decoded; unknown names stay literal. |
| `.md`, `.markdown`                                                                                                                                                                                                                                        | `MARKDOWN` | UTF-8 text, Markdown syntax kept as written.                                                                                                                                                                                                                                                                     |
| `.txt`, `.text`, `.log`, `.csv`, `.tsv`, `.json`, `.xml`, `.yaml`, `.yml`, `.toml`, `.ini`, `.rst`, `.tex`, `.sql` and source code (`.java`, `.kt`, `.py`, `.js`, `.ts`, `.c`, `.h`, `.cpp`, `.hpp`, `.cs`, `.go`, `.rs`, `.rb`, `.php`, `.sh`, `.swift`) | `TXT`      | UTF-8 text kept exactly, so structure and syntax stay searchable reference text.                                                                                                                                                                                                                                 |

HTML and Word text is rebuilt from markup, so line numbers refer to the extracted text shown on the document page, not to the original file's source lines. Consecutive blank lines collapse to one there. HTML, Markdown and text must be valid UTF-8.

Both extractors use only the JDK, with no new dependency. A `.docx` is read as a zip archive: at most 10,000 entries are scanned, and its body may decompress to at most four times the upload limit, so a zip bomb stops early. DTDs and external entities are disabled, so a crafted document cannot expand entities or read local files. Encrypted Word files and legacy `.doc` files are not zip archives and fail with **The Word document is corrupt, encrypted or not a .docx file.** The HTML scan is a single forward pass that stays linear in the input size.

Legacy `.doc`, spreadsheets (`.xlsx`), presentations (`.pptx`), `.odt`, `.rtf` and `.epub` are rejected at upload. Check with:

```sh
./mvnw -Dtest=DocxTextExtractorTest,HtmlTextExtractorTest,DocumentUploadPolicyTest test
./mvnw -Dit.test=ExampleWorkflowIT,DatabaseMigrationIT verify
```

## PDF support and limits

PDFs with selectable text are read directly; PDFs without selectable text (scans) are read with local text recognition, see [scanned PDFs](#scanned-pdfs-text-recognition). Encrypted PDFs (including those that open with an empty password) and corrupt/unsupported files fail with a fixed message. **Saved and queued** or HTTP `202` confirms that the original was stored and processing was queued. **Text ready** on the document card confirms successful extraction. Pages show friendly state names (Queued, Reading text, Text ready, Failed) and local times; the JSON upload API keeps the stored names such as `QUEUED`.

Source links show physical PDF pages, counted from the first page including covers and blank pages; printed page numbers may differ. Each **Page N** link targets a stable numbered source line. A blank page retains a labeled empty line. Filenames and extracted text remain literal, escaped content.

| Limit                      | Current policy                                                                 |
| -------------------------- | ------------------------------------------------------------------------------ |
| Input bytes                | Configured upload limit (10MB by default), capped at 32 MiB for PDF extraction |
| Physical pages             | 1,000                                                                          |
| Glyph text and output text | 1,000,000 UTF-16 code units each                                               |
| Content operators          | 1,000,000                                                                      |
| Parsing time               | Cooperative 15-second budget                                                   |
| Stored lines               | 100,000 across all pages, including empty and trailing lines                   |

The upload limit is configured through `secondbrain.documents.max-upload-size`; the other PDF budgets are fixed application policy. The time/work limits are cooperative application checks, not hard process or heap isolation. Invalid input and exceeded PDF budgets stop automatic delivery after one attempt. Source I/O failures use bounded retries; manual retry resumes the same failed delivery without repairing the original file. The existing retry and deletion controls apply.

### PDF browser check

1. Choose a small selectable-text PDF using **Choose a file**, then select **Upload document** and **Open document**. Wait for **EXTRACTED** and check that the text and **Page N** labels match its physical pages, including any blank pages. Select a page label and confirm the URL targets that numbered source line.
2. Return to **Your documents** and reopen it. Restart the application using the README commands, then confirm its content and page references remain available.
3. Select **Delete**, then **Cancel**, and confirm the PDF remains available. Repeat deletion and confirm it; the entry should disappear and its old detail URL should remain unavailable after restart. Your source file stays unchanged.

Run `./mvnw verify` with Docker available as the full automated gate. Generated fixtures in `DocumentExtractionIT` cover permanent PDF failures, retry/restart recovery, stored page identity, and cleanup without using the real library. Parser budget/failure cases are in `PdfTextExtractorTest`. The browser check supplements these tests.

## Text extraction and retry

The worker decodes TXT/Markdown strictly as UTF-8. It removes an optional leading byte-order mark, recognizes CR/LF/CRLF, and preserves Unicode, indentation, blank lines, and literal Markdown syntax. The upload byte budget also bounds extraction; documents may contain at most 100,000 numbered lines. Empty/whitespace-only text, NUL characters, and invalid encoding produce safe failures. The detail page escapes all names and content; it does not render document HTML.

Open `/documents/{documentId}` or follow **Open document** after uploading. Library and document pages show the saved processing stage and offer **Refresh status** rather than refreshing automatically. **Retry processing** appears only for eligible terminal failures with the consumer and worker polling enabled. It resumes the same delivery and preserves document/event/index identity, saved passage batches and lifetime attempt history. It does not repair invalid source content; upload a corrected document when needed. Extraction alone does not make a searchable index; optional embeddings must finish and publish a complete index.

Existing accepted uploads are reconciled in batches of 100 one second after startup and then every 30 seconds (`secondbrain.documents.reconcile-interval`, `secondbrain.documents.reconcile-initial-delay`; the same schedule applies to deletion and indexing reconciliation). New work never waits for this: events deliver it directly. `secondbrain.documents.extraction.enabled=false` disables the handler and reconciliation while acceptance remains possible; `secondbrain.documents.extraction.reconcile-enabled=false` disables only legacy scheduling. Worker polling/retry/concurrency settings remain under `secondbrain.events`. Restarting with normal settings resumes committed work; reconciliation never resets failed deliveries.

Use existing `secondbrain.event.delivery.attempts`, `secondbrain.event.delivery.duration`, and backlog metrics for processing diagnostics. `event.delivery` observations and safe structured logs carry document/version/event/delivery/correlation IDs across restart; fixed outcomes/codes distinguish completion, skipped stale work, retries, and failure. No document text, names, or exception messages enter this telemetry. Failure state and attempt/retry bookkeeping commit together under the same lease fence as successful completion.

## Processing progress and manual retry

The library and document pages distinguish **Queued**, **Processing**, **Failed**, **Paused**, **Text available**, and **Ready**. Stages explain whether text is being extracted, passages prepared, search prepared, or a complete index made available. **Ready** requires the current desired generation to be active; extracted text alone is not search readiness. Saved line/passage/embedding counts describe actual persisted work, not estimated percentages or time remaining. Embeddings saved for a staged generation do not become searchable until publication. Existing active indexes remain searchable while a replacement is prepared. Processing can be paused by the existing worker/consumer switches; no new `.env` keys are needed.

Select **Refresh status** to reload the current page. GET and refresh perform no inference or retry. **Retry processing** is an explicit POST from the library or detail page, followed by a `303` redirect to the detail page and one-time queued feedback. A stale, duplicate, changed, removed or paused selection receives fixed `409` feedback; malformed retry selections return `400`; storage failures return safe `503` text. Refresh first before retrying again. No document name, provider response or exception text is inserted into feedback.

A manual retry requeues the same terminal **FAILED** delivery; it creates no event or index generation. The configured `secondbrain.events.max-attempts` (default five, allowed one through ten) bounds each automatic cycle. `attempts` remains the lifetime attempt sequence; `cycle_attempts` resets to zero only for an accepted explicit retry, and `retry_cycle` increases once. Worker attempts, expiry recovery and backoff use the cycle count while history keys and logs retain lifetime attempt numbers. Restart and reconciliation do not reset a cycle. Duplicate/concurrent submissions identify the observed cycle, so the same old form cannot reopen work even if its newly requested cycle has already failed. There is no automatic sequence of new cycles and no automatic billing/provider fallback.

The events feature locks the delivery first, validates the registered event schema/consumer, then runs the document feature's current visibility/version/stage guard while locking its owner. Clearing obsolete extraction failure, requeue and the retry audit commit together. A new desired generation, deletion marker or absent owner rejects old retry work. A successful worker retry clears ordinary delivery failure through the normal claim/completion flow and publishes via the existing version/lease fences. Reindexing remains the separate `DocumentIndexingService.requestNext` operation with a new generation; it is not the Retry button.

`event_delivery_retries` records operator intent (cycle, timestamp, request correlation), not another queue. The unchanged original envelope preserves its correlation/causation/trace; the audit and safe retry-request log connect the operator's request to its event/delivery. Audit/attempt rows follow delivery retention and deletion cleanup, rather than forming an unlimited history ledger. The library also displays aggregate deleted-document cleanup counts, without restoring deleted entries, names or retry controls; detailed cleanup recovery remains separate.

`secondbrain.document.processing.retries` uses only fixed `outcome=requested|unchanged|unavailable`; `secondbrain.document.processing.retry.duration` and the `document.processing.retry` observation cover the command. Existing event/provider metrics cover execution. IDs stay out of metric labels; default logs/traces contain no filenames, content or raw exceptions. Telemetry failures cannot change retry results.

```sh
./mvnw -Dtest=DocumentProcessingServiceTest,EventRetryServiceTest,DocumentDetailControllerTest,LibraryControllerTest,DocumentTelemetryTest test
./mvnw -Dit.test=ManualProcessingRetryIT,DocumentExtractionIT,DatabaseMigrationIT verify
./mvnw verify
```

The integration suite uses a disposable container and deterministic provider with a failed later batch, restart and successful recovery; it preserves prior passage IDs/vectors, audit/history and one publication. It also exercises bounded cycles, concurrent/old forms, deletion/reindex fences and retry-transaction rollback. It requires Docker but no Cloudflare account or allowance. MVC checks render both pages and submit the actual retry form without model calls. These checks do not establish browser layout or live semantic quality.

For a simple browser failure check without an AI call, upload a disposable TXT file containing invalid UTF-8, open its detail page, refresh until extraction fails, and inspect its safe message and Retry button. For example, create it with `printf '\303(' > /tmp/secondbrain-invalid-encoding.txt`. Retry stops again on the unchanged invalid bytes; upload a corrected file rather than expecting retry to repair it. A separate successful upload can demonstrate the normal pipeline with your configured embeddings. The fake-provider recovery tests establish the recoverable-error-to-ready transition without spending live allowance; no failure injector is installed in the application. Browser layout and a user-run full build must be checked separately.

## Indexing requests

Once text extraction completes, a durable `TextExtracted` delivery selects an independent index generation and publishes `ReindexRequested` in the same transaction as its acknowledgment. A bounded reconciliation pass also enrolls existing extracted documents after startup, without needing their historical extraction events. Repeated enrollment reuses the selected generation; extraction retries and document deletion prevent old work from applying.

The passage consumer reads the stored extraction, splits it locally (see [passage splitting](#passage-splitting)), and commits the passages, their configuration/count metadata, and a durable `PassagesPrepared` fact with its delivery acknowledgment. Existing retained requests receive missing passage deliveries during reconciliation. `PassagesPrepared` remains stored while embeddings are disabled; the opt-in embedding consumer processes it when enabled. The library still shows extraction status; a prepared passage set is not yet a searchable index. No model call or credential is needed for passage preparation.

The Java application operation is `DocumentIndexingService.requestNext(documentId, correlationId)` for a deliberate new generation. `request(documentId, indexingVersion, correlationId)` repeats one specified generation idempotently; obsolete versions and missing, hidden, or unextracted documents return an empty result. These operations do not yet have a browser or HTTP reindex control.

To inspect enrollment, start the app normally, wait a few seconds, then run this read-only query in the database shell described below:

```sql
SELECT d.document_id, d.original_name, d.processing_version AS extraction_version,
       d.desired_indexing_version, i.passage_count,
       i.passage_configuration_version, k.event_id, delivery.state AS passage_delivery_state
FROM documents d
LEFT JOIN document_index_versions i ON i.document_id = d.document_id
    AND i.indexing_version = d.desired_indexing_version
LEFT JOIN event_keys k ON k.document_id = d.document_id
    AND k.processing_version = d.desired_indexing_version
    AND k.event_type = 'ReindexRequested'
LEFT JOIN event_deliveries delivery ON delivery.event_id = k.event_id
    AND delivery.handler_id = 'documents.prepare-passages.v1'
WHERE d.deleted_at IS NULL AND d.extraction_state = 'EXTRACTED'
ORDER BY d.document_id;
```

After processing, expect a positive desired version/event ID, `passage_count` greater than zero, configuration version 2 (1 for documents prepared before US-13-08), and a COMPLETED passage delivery. Pending or failed deliveries retain their corresponding state; no partial snapshot is marked complete. Source and index version numbers may differ. `secondbrain.documents.indexing.enabled=false` pauses automatic extraction handoffs/enrollment and passage consumption; `secondbrain.documents.indexing.reconcile-enabled=false` disables only reconciliation. `secondbrain.documents.indexing.passages.enabled=false` pauses just the passage consumer, preserving requests for reconciliation when re-enabled. Explicit Java indexing requests remain available.

Safe request measurements are `secondbrain.document.indexing.requests` and `secondbrain.document.indexing.request.duration`, with fixed requested/unchanged/unavailable outcomes. Success is recorded only after commit. Request counts include repeated calls; they are not unique index counts. Existing event metrics and correlated logs describe durable handoffs. No filenames, text, or credentials become metric labels.

## Embedding configuration

Embedding settings are opt-in. Enabling them constructs the Cloudflare HTTP adapter after validation; client construction and health probes make no inference request. The document embedding consumer is enabled by the same opt-in and can process new and retained passages when background polling runs. This sends bounded passage text to Cloudflare; normal disabled startup needs no AI credentials and makes no model calls. Run `./mvnw -Dtest=CloudflareEmbeddingProviderTest,EmbeddingConfigurationTest,EmbeddingVectorTest test` for configuration/protocol checks without an account.

The supported contract is explicitly selected `@cf/baai/bge-m3` with 1024 dimensions; it is not a default; select it explicitly. A bounded live evaluation on 2026-11-16 retrieved the expected passages for a small synthetic corpus, but that does not measure your own documents. Unknown models and incompatible dimensions fail validation. Model changes require deliberate reindexing. A vector must have exactly the configured number of finite components, with at least one nonzero component for cosine retrieval; callers cannot mutate its stored components.

| Setting                                  | Default | Accepted value or purpose                                                  |
| ---------------------------------------- | ------- | -------------------------------------------------------------------------- |
| `SECONDBRAIN_EMBEDDINGS_ENABLED`         | `false` | Enable the provider and background passage embedding consumer              |
| `CLOUDFLARE_ACCOUNT_ID`                  | Empty   | Required 32-character hexadecimal account ID when enabled                  |
| `CLOUDFLARE_API_TOKEN`                   | Empty   | Required API token when enabled; keep private in `.env` or the environment |
| `CLOUDFLARE_EMBEDDING_MODEL`             | Empty   | Explicitly select `@cf/baai/bge-m3`                                        |
| `CLOUDFLARE_EMBEDDING_DIMENSIONS`        | `0`     | Explicitly select `1024`                                                   |
| `secondbrain.embeddings.batch-size`      | `8`     | Between 1 and 32 inputs per provider request                               |
| `secondbrain.embeddings.connect-timeout` | `2s`    | Between 100 ms and 10 seconds                                              |
| `secondbrain.embeddings.request-timeout` | `30s`   | At least the connect timeout and at most 60 seconds                        |

The uppercase settings work in the imported `.env` file; corresponding application properties use the `secondbrain.embeddings` prefix. The endpoint is fixed to the account-scoped HTTPS API on `api.cloudflare.com`. Credentials are excluded from settings diagnostics and validation messages. Each explicit Java `embed` call enforces those settings. An explicitly supplied `EmbeddingProvider` bean replaces the default adapter without requiring Cloudflare credentials, supporting controlled tests.

Live inference requires a Cloudflare account on **Workers Free** and an API token with Workers AI access, and sends passage/query text to Cloudflare. Originals and persisted content remain local. Stay on Workers Free: the application cannot inspect or enforce an account's billing plan. The free allowance is shared and finite; calls after exhaustion fail. See [Cloudflare pricing](https://developers.cloudflare.com/workers-ai/platform/pricing/) and [data usage](https://developers.cloudflare.com/workers-ai/platform/data-usage/). Your own account permissions and remaining allowance are never verified by the application; the 2026-11-16 evaluation covers only a small synthetic corpus.

## Embedding HTTP adapter

`CloudflareEmbeddingProvider` sends one bounded application request to the account-scoped compatible embeddings endpoint and validates one vector per input. It restores input ordering using response indexes. Calls are rejected inside database transactions. Inputs are limited to the configured batch size (default 8, maximum 32), 1200 Unicode code points per nonblank input, valid Unicode without NUL, and a 256 KiB encoded body. Response reading is capped at 1 MiB; JSON depth, strings, numbers, and token counts are bounded. Incorrect model metadata, indexes/counts, dimensions, nonnumeric/nonfinite/zero components, malformed JSON, and unexpected success content types fail safely.

Redirects are disabled, and production has no endpoint override. The configured request deadline includes receiving the complete body; timeout/interruption cancels the pending operation. The shared embedding client permits at most two in-flight requests across background batches and interactive queries; an excess call waits in arrival order for at most the connect timeout, then fails as unavailable. Its two networking threads and 64-task internal executor queue are independently bounded. Owned HTTP resources close with the application. The adapter performs no automatic application retry, fallback, paid upgrade, database write, or event acknowledgment.

Failures expose fixed reasons: access denial, unavailable model, invalid input/response, rate limiting, daily quota exhaustion, provider/transport unavailability, and timeout. Valid `Retry-After` hints are returned as timestamps for retryable rate/quota/service failures. Documented Cloudflare quota code `3036` also suggests the next UTC reset; private message text is not used for classification. Oversized/incomplete response streams are safe transport failures. The adapter never sleeps until a retry time. The document handler passes these hints to durable delivery scheduling, using the later of normal backoff and the hint. The configured attempt limit still applies; no worker waits until the reset. Raw parser/transport causes remain private and outside the default logged/serialized cause chain.

Run `./mvnw -Dit.test=CloudflareEmbeddingHttpIT verify` for a real loopback stub with synthetic credentials/text. It needs local socket permission, but no Docker or Cloudflare account. It covers request/response ordering, bounds, status/quota errors, redirect refusal, slow headers/body, interruption, and connection failure. Full `./mvnw verify` remains the completion gate. No live BGE-M3 response or retrieval quality is established by the stub.

## Provider timeout and retry budgets

These are application limits, not a guarantee of remote cancellation, refunded allowance or exactly-once inference. Both adapters issue one `sendAsync` application attempt per call, use a fixed origin with redirects disabled, and never select a fallback model/provider. The JDK transport and remote service may have behavior outside that application-attempt count. Routine verification uses local stubs and synthetic credentials; no account or live quota is needed.

| Boundary                                 | Default                            | Bounds and behavior                                                                                                                                                                                                        |
| ---------------------------------------- | ---------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Embedding connection / complete response | `2s` / `30s`                       | `secondbrain.embeddings.connect-timeout`: 100 ms–10 s; `request-timeout`: connect timeout–60 s. Deadline includes body reception; cancellation releases local capacity.                                                    |
| Chat connection / complete response      | `2s` / `30s`                       | Same ranges under `secondbrain.questions`; no automatic interactive retry.                                                                                                                                                 |
| Shared embedding requests                | 2 in flight                        | Background and query calls share one client; a third call waits in arrival order for up to the connect timeout, then fails as unavailable. Two HTTP executor threads, 64 queued internal transport tasks.                  |
| Chat requests                            | 2 in flight                        | A third call fails immediately. Two HTTP executor threads, 32 queued internal transport tasks.                                                                                                                             |
| Embedding batch / chat output            | 8 inputs / 512 tokens              | Batch 1–32 under `secondbrain.embeddings.batch-size`; output 1–2048 under `secondbrain.questions.max-output-tokens`. Existing text/body limits still apply.                                                                |
| Event workers / claims per poll          | 2 / 2                              | `secondbrain.events.concurrency`: 1–4; `claim-batch-size`: 1–concurrency. More workers do not increase provider capacity; sustained shared-client contention beyond the connect timeout can still consume a retry attempt. |
| Poll / renewable lease                   | `1s` / `30s`                       | Poll 50 ms–30 s; lease at least three poll intervals, at most 5 minutes. Renewal never extends the fixed attempt deadline.                                                                                                 |
| Attempt deadline / database transaction  | `2m` / `5s`                        | Execution from lease duration through 15 minutes; transaction whole seconds from 1 second through half a lease. PostgreSQL statement/transaction limits apply; lock timeout is 1 second.                                   |
| Automatic attempts per cycle             | 5                                  | `secondbrain.events.max-attempts`: 1–10, including the first claim. Restart and reconciliation preserve the budget; an explicit eligible manual retry starts another cycle.                                                |
| Retry backoff                            | `1s` initial, `1m` ceiling         | Exponential ceiling `min(max-backoff, initial-backoff × 2^(cycleAttempt−1))`, with 50–100% jitter. Eligibility is the later of backoff and the typed provider hint.                                                        |
| Worker shutdown waits                    | Up to 5 s each for poller/executor | Cooperative interruption. An uncooperative handler retains its slot; the same worker cannot start a replacement pool until the old one terminates. This is not a hard process-stop deadline.                               |

Use the existing Spring application properties or command-line overrides for these limits. No additional `.env` variables are required. Keep background concurrency near the embedding client's two-request limit; interactive queries share it. A single answer can include a query embedding, bounded database reads, a chat call and a final source check. The provider's 30-second timeout is per call, not a 30-second deadline for the entire answer. The application installs no background question job or retry timer for interactive requests.

For a generation with `N` passages and batch size `b`, at most `B = ceil(N/b)` batches need vectors. One automatic cycle has at most `A` delivery attempts, so `A × B` is a conservative application-request bound for that delivery cycle. Successful checkpoints normally reduce subsequent requests to missing batches; a failure after a response but before persistence can repeat that request. This is not a token/neuron/monetary estimate. Manual retries deliberately add another bounded cycle, preserving lifetime history. With default five attempts there are only four automatic waits: ordinary backoff alone totals 7.5–15 seconds, plus execution and poll/DB overhead. Provider hints may delay work much longer; there is no total wall-clock completion SLA or automatic new cycle after reset.

| Failure                                                                       | Background document processing                                                                                                              | Search or question                                                                                        |
| ----------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------- |
| Access denied, unavailable/unsupported model, invalid input or response       | Terminal failure after that attempt. Correct configuration or source before an explicit retry; unchanged invalid content will fail again.   | Safe configuration/invalid-response feedback; no automatic retry.                                         |
| Rate limit, classified daily quota, service/transport unavailability, timeout | Bounded automatic attempts. Retain saved batches and release the worker while waiting; exhaustion stays Failed.                             | Safe quota/rate/unavailable/timeout feedback. Failed query embedding never calls chat.                    |
| Cancellation, lease loss or shutdown                                          | Interrupt owned I/O; retain committed checkpoints. Expired/stale tokens cannot publish. Another attempt may repeat uncommitted remote work. | Preserve interruption and return safe failure; local cancellation does not establish remote nonexecution. |

The protocol translates valid numeric/date `Retry-After` hints for rate/quota/service failures. Classified daily-quota code `3036` uses the later of that hint and next UTC midnight as application scheduling policy; it does not inspect the account balance or guarantee the provider has reset. Waiting is a persisted `eligible_at`, not a sleeping worker/transaction. On final exhaustion the delivery remains Failed; correct the cause and explicitly retry after the appropriate reset. Restart never refills attempts or bypasses eligibility.

For diagnosis, start with the document's safe stage/message and `secondbrain.event.backlog` (ready/delayed/retrying/running/failed). `secondbrain.event.workers.active` shows occupied slots; delayed quota work should not occupy one. Scrapes cache the durable backlog projection for five seconds, so an immediate repeat is not a fresh database read. Check `secondbrain.event.backlog.available` before interpreting counts. Attempt counters/durations describe committed transitions; provider request counters/durations distinguish closed failure reasons. Use safe event/delivery/correlation IDs to connect retry logs and `event.delivery` spans. Metrics and spans are process-local diagnostics, not the persisted attempt ledger or account usage balance; they may reset after restart. Do not log request/response bodies to diagnose failures.

```sh
./mvnw -Dtest=CloudflareEmbeddingProviderTest,DurableEventWorkerTest test
./mvnw -Dit.test=CloudflareEmbeddingHttpIT,CloudflareChatHttpIT,ProviderRecoveryIT,ManualProcessingRetryIT,DurableEventsIT,ObservabilityIT verify
./mvnw verify
```

`ProviderRecoveryIT` composes real servlet-independent HTTP adapter calls, PostgreSQL and automatic workers using only a disposable local HTTP stub. It exercises permanent and transient errors, malformed output, quota/rate hints across restart, budget exhaustion and manual recovery with saved batches, automatic recovery before exhaustion, and shutdown with a valid late response. One-worker quota coverage also processes another document while the first waits. Captured numeric metrics, correlated attempt links, logs and private sentinels verify diagnostics without a telemetry backend. The existing generic failure tests cover transaction rollback, commit-before-dispatch, duplicate/out-of-order work, unsupported schemas, stale leases and failed acknowledgment. Required tests fail rather than skip when Docker or loopback sockets are unavailable; a compiled case is not evidence that it executed. Live compatibility, allowance use and semantic answer quality require a separate authorized evaluation.

## Question provider boundary

Questions are available at `/questions` when embeddings and questions are enabled and the provider is configured. The browser form calls the public answer service described below, including citation validation and fresh source resolution. Startup, opening the form and paging through document choices make no inference request. Submitting a valid question can send the question and bounded retrieved text to the configured provider. Automated checks use controlled inputs or local servers.

| Setting                                                     | Current behavior                                                                                                                                                                                                                                                                   |
| ----------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `SECONDBRAIN_QUESTIONS_ENABLED`                             | Defaults to false. Opting in validates settings and creates the chat client; with embeddings enabled it also enables the answer service and question form. Construction makes no inference request.                                                                                |
| `CLOUDFLARE_ACCOUNT_ID` / `CLOUDFLARE_API_TOKEN`            | Same external account/token keys as embeddings; required when settings are enabled.                                                                                                                                                                                                |
| `CLOUDFLARE_CHAT_MODEL`                                     | No default. The supported initial candidate is `@cf/meta/llama-3.3-70b-instruct-fp8-fast`; quality was measured only on a small synthetic corpus (see [grounding evaluation](#separate-retrieval-and-answer-grounding-evaluation)); inspect cited excerpts for your own documents. |
| `CLOUDFLARE_CHAT_MAX_OUTPUT_TOKENS`                         | Defaults to 512; permitted range 1–2,048.                                                                                                                                                                                                                                          |
| `secondbrain.questions.connect-timeout` / `request-timeout` | Default 2s / 30s. Connect range 100ms–10s; request range connect-timeout–60s.                                                                                                                                                                                                      |

Enable questions explicitly after configuring [embeddings](#embedding-configuration) and the same external account/token. Example plain entries in your ignored `.env`:

```dotenv
SECONDBRAIN_QUESTIONS_ENABLED=true
CLOUDFLARE_CHAT_MODEL=@cf/meta/llama-3.3-70b-instruct-fp8-fast
CLOUDFLARE_CHAT_MAX_OUTPUT_TOKENS=512
```

`SECONDBRAIN_EMBEDDINGS_ENABLED=true` and completed indexes are also required for answers. Restart after changing configuration, then open [http://127.0.0.1:8080/questions](http://127.0.0.1:8080/questions). No new credential or provider account is introduced.

Cloudflare lists this candidate with a 24,000-token context and [JSON Mode support](https://developers.cloudflare.com/workers-ai/features/json-mode/). Model/account eligibility and the shared free allowance follow [Cloudflare pricing](https://developers.cloudflare.com/workers-ai/platform/pricing/); code cannot verify an account's billing plan. The [model page](https://developers.cloudflare.com/workers-ai/models/llama-3.3-70b-instruct-fp8-fast/) links its terms. Documentation compatibility was checked on 2026-11-02; live protocol behavior, language quality and grounding were not evaluated. No automatic model choice, paid upgrade or fallback is configured.

`ChatProvider.Request` carries a question and distinct passage UUID/text pairs. Its hard limits are 1,200 Unicode code points per question/passage, five nonempty passages and 8,000 combined UTF-8 text bytes. That byte count excludes labels, JSON framing and trusted instructions; it is not an exact token budget. Evidence keeps its original text. The selector described below chooses whole retrieved passages that fit this envelope.

`ChatProvider.Reply` is an **untrusted candidate**, with `ANSWERED` or `INSUFFICIENT_INFORMATION`. An answered candidate needs nonblank bounded text; the public answer service validates its citation identities and duplicates before returning answer data. An insufficient-information candidate contains empty answer text and no citations. These values cannot establish factual support or document visibility. Diagnostic strings omit questions, passages, answer text, IDs and credentials.

An explicit call to the HTTP adapter sends the question, application instructions and bounded evidence text to Cloudflare using the same account as query embeddings. Read the provider's [data policy](https://developers.cloudflare.com/workers-ai/platform/data-usage/) before live use. The current configuration/contract checks use only synthetic inputs:

```sh
./mvnw -Dtest=ChatProviderTest,ChatConfigurationTest test
```

For a console example after compilation, launch `jshell --execution local --class-path target/classes` and enter:

```java
import dev.secondbrain.questions.ChatProvider;
import java.util.List;
import java.util.UUID;
var id = UUID.randomUUID();
ChatProvider fake = request -> new ChatProvider.Reply(
    ChatProvider.Outcome.ANSWERED, "The sample note says yes.", List.of(id));
fake.generate(new ChatProvider.Request("Are duplicates allowed?",
    List.of(new ChatProvider.Passage(id, "ArrayList permits duplicates."))));
/exit
```

Expect `ChatReply[outcome=ANSWERED, citations=1]`. This calls a Java fake, with no database or model request. `./mvnw verify` remains the full completion check.

### Bounded evidence selection

[EvidenceContext](../src/main/java/dev/secondbrain/questions/EvidenceContext.java) is an internal, pure selection rule. Given the validated `SearchQuery` and its `SearchResult`, it preserves retrieval order and stable passage UUIDs, takes at most five whole passages and includes the question in the 8,000-byte UTF-8 text budget. It skips a passage that cannot fit and tries later candidates; it never truncates evidence or recomputes source coordinates. This greedy policy preserves the order of accepted passages and does not claim to find an optimal combination for answer quality.

The returned context contains the exact chat request plus matching immutable source records, including document ID, generation and line/PDF locations. IDs, text and order must match between the two lists. The answer service validates citations against this **selected** set, which can be smaller than the retrieved set.

An explicit empty selected-document scope produces no context. For a nonempty selected scope, any candidate from another document is rejected, including candidates beyond the five-passage limit. A result set larger than the query's requested limit is also rejected. No matches or no whole passage fitting the remaining byte budget returns `Optional.empty()`; the question service turns that absence into insufficient information without a chat call. Selection itself makes no retrieval, database or provider call and adds no settings.

Run the focused selection checks:

```sh
./mvnw -Dtest=EvidenceContextTest,ChatProviderTest,ChatConfigurationTest test
```

These checks cover Unicode byte limits, omitted passages, exact source mappings, scope and instruction-like text retained as reference data. They do not measure a real model's grounding or instruction-following behavior. Enabling questions opts in to hosted generation; only explicit question submissions invoke the answer service.

### Structured answer HTTP adapter

[CloudflareChatProvider](../src/main/java/dev/secondbrain/questions/CloudflareChatProvider.java) implements `ChatProvider` using the existing JDK HTTP client and Jackson dependencies. It sends one nonstreaming application attempt to the fixed account-scoped `/ai/v1/chat/completions` endpoint. The body requests JSON Schema output, one choice, temperature zero and the configured output-token cap; it supplies trusted instructions separately from a JSON-encoded user message containing the question and labeled evidence. No tools or functions are enabled. Endpoint/schema/error documentation was rechecked on 2026-11-07; real-account compatibility and answer quality remain unmeasured.

The adapter follows Cloudflare's documented [JSON Mode schema format](https://developers.cloudflare.com/workers-ai/features/json-mode/) and [compatible endpoint](https://developers.cloudflare.com/workers-ai/configuration/open-ai-compatibility/). Combining that schema form with the compatible endpoint is inferred from those documents and remains unverified against a live account. Structured generation still needs local validation. The protocol requires one assistant choice ending with `stop`, then parses its content as an object with exactly `outcome`, `answer` and `citations`. It checks types, closed outcomes, canonical UUID shape, text/count limits, duplicate JSON keys and trailing data. Truncated output (`length`) becomes `OUTPUT_LIMIT`; refusal/tool-call payloads, malformed JSON and unexpected content types fail safely. The answer service enforces citation membership and duplicate/uncited-answer rules, then rechecks source visibility. Factual support needs separate evaluation. A shape-valid reply is still an untrusted candidate.

Requests and responses are capped at 64 KiB. Response parsing requires UTF-8 and bounded nesting/string/token sizes. The deadline includes complete body reception, so sending headers or a partial body cannot hold the caller indefinitely. Two in-flight requests are allowed; a third is rejected without waiting for a slot. Internal HTTP work uses two threads and a bounded task queue. Interruption cancels the local pending request and preserves the caller flag. Calls inside a database transaction are refused. The Spring-owned client is closed with the application context; no health/startup probe invokes generation.

`ChatFailure` exposes a fixed reason and optional retry hint. Authentication, model availability, invalid input/response, output limit, rate limiting, daily quota, timeout and unavailability are distinct. Numeric Cloudflare error `3036` identifies daily quota and `5035` identifies a paid-plan model restriction; [provider error documentation](https://developers.cloudflare.com/workers-ai/platform/errors/) owns those meanings. Retry/reset hints are information for a later explicit request: this adapter has no application retry, sleep, fallback or billing upgrade. Cancellation/timeout cannot establish whether the remote server already processed the request. Private parser/transport causes are retained internally outside the printable cause chain; no request, response, answer or credential body is logged. Safe generation metrics/observations are described below.

Fast protocol/configuration/guard checks:

```sh
./mvnw -Dtest=CloudflareChatProtocolTest,CloudflareChatProviderTest,ChatConfigurationTest test
```

The local HTTP tests require permission to open a loopback listener, but need no Docker or Cloudflare account. They use synthetic credentials and a package-local loopback seam unavailable through application settings:

```sh
./mvnw -Dit.test=CloudflareChatHttpIT verify
```

Those tests cover transport success/insufficient information, failure mapping without retries, redirects, response-size limits, delayed headers/body, interruption, concurrent capacity, malformed bodies/content types and connection failure. A listener setup error fails required verification; it is not an executed protocol pass. Run full `./mvnw verify` with Docker available for all existing integration checks. The adapter itself does not serve HTTP views or accept sourced answers; the question controller uses the public answer service for those responsibilities.

### Retrieval and answer orchestration

[QuestionService](../src/main/java/dev/secondbrain/questions/QuestionService.java) composes the existing search API, evidence selector and chat provider in one synchronous call. It passes the validated question, scope and result limit unchanged to search, selects bounded evidence, then calls chat once. It retains the exact supplied source snapshots alongside the untrusted model reply. This remains an internal candidate. The public QuestionAnswerService adds citation acceptance and fresh source checks before returning display data; callers must not display generation candidates directly.

An explicit empty selected scope uses neither search nor chat. Empty retrieval or no whole passage fitting the context budget returns `INSUFFICIENT_INFORMATION` with no answer, citations or chat call. A model may also return insufficient information after seeing evidence; in that case the supplied context is retained. Missing compatible indexes and failed retrieval remain failures, rather than being treated as successful searches with no evidence.

Failures expose a fixed stage (`RETRIEVAL`, `CONTEXT`, `GENERATION`), reason and optional retry timestamp. Quota/rate/timeout/model/database/invalid-output reasons remain distinguishable. Unexpected collaborator diagnostics stay private, inconsistent evidence never reaches chat, and interruption stops the flow with the thread's interrupt flag preserved. The service rejects caller database transactions. It creates no background question job, retry, wait or fallback; each lower-level adapter still owns its bounded I/O.

Spring wires this internal service only when both questions and embeddings are enabled, using the existing `SearchService` and `ChatProvider`. Construction calls neither collaborator. No new configuration, endpoint, schema or provider dependency is needed. Safe observations measure the whole operation separately from individual chat calls.

Run the deterministic orchestration checks:

```sh
./mvnw -Dtest=QuestionServiceTest,QuestionConfigurationTest,EvidenceContextTest test
```

They need no Docker, socket listener, credentials or live allowance. They verify the supplied passage set/budget, empty scope/evidence, model-declared absence, safe failures, cancellation and wiring. They do not establish SQL durability or real-model quality; the acceptance checks below cover final citation behavior. Full `./mvnw verify` remains the completion gate.

### Question and chat telemetry

[QuestionTelemetry](../src/main/java/dev/secondbrain/questions/QuestionTelemetry.java) receives only fixed outcomes and validated numeric usage. It measures the internal question flow and the Cloudflare chat adapter separately:

| Meter                                  | Meaning                                                                        | Labels                                  |
| -------------------------------------- | ------------------------------------------------------------------------------ | --------------------------------------- |
| `secondbrain.question.requests`        | Completed internal generation operations, including failures and early returns | Fixed `outcome`                         |
| `secondbrain.question.duration`        | Internal generation duration in seconds, including retrieval and chat          | Fixed `outcome`; framework `error=none` |
| `secondbrain.question.answers`         | Public answer outcomes after citation/source checks                            | Fixed `outcome`                         |
| `secondbrain.question.answer.duration` | Public answer duration in seconds, including generation and final validation   | Fixed `outcome`; framework `error=none` |
| `secondbrain.chat.requests`            | Adapter invocations, including local input/transaction/capacity rejection      | Fixed `outcome`                         |
| `secondbrain.chat.request.duration`    | Adapter duration through response validation, in seconds                       | Fixed `outcome`; framework `error=none` |
| `secondbrain.chat.tokens`              | Sum of accepted provider-reported token counts                                 | `kind=input`, `output`, or `total`      |
| `secondbrain.chat.usage.reports`       | Number of valid reports for that token kind                                    | Same fixed `kind`                       |

An answered reply is labeled `candidate_answer`, which does not imply accepted citations or factual support. `insufficient_information` means the model reported absence after receiving evidence. `no_evidence` and `empty_scope` are question-only early returns with no chat invocation. Failures retain the fixed reason (`quota_exhausted`, `rate_limited`, `timed_out`, `output_limit`, and the other typed reasons). Active caller transactions produce `rejected`; interruption remains `interrupted`. A chat counter measures adapter calls, not guaranteed remote execution or allowance consumption.

Cloudflare's [AI response schema](https://developers.cloudflare.com/api/resources/ai/) documents optional `usage.prompt_tokens`, `completion_tokens` and `total_tokens`; the adapter reads those names from its compatible response envelope. Each field must be an integer from zero through 1,000,000. Missing, null, nonnumeric, fractional, negative or oversized fields are unknown and ignored independently. If all three valid fields contradict `input + output = total`, all usage is ignored. Invalid optional accounting does not invalidate a valid reply. Compatibility and actual reporting remain unmeasured against a live account.

The application never estimates a missing count or adds input/output to invent total usage. A reported zero increments the corresponding reports counter, whereas unknown usage changes neither counter. Filter by `kind`; adding all three token series would double-count a fully reported response. Failed, malformed and truncated responses do not contribute usage even if the remote request consumed allowance. These process-local, best-effort totals reset at restart and are neither a billing ledger nor the account's remaining allowance.

The `question.answer`, `question.generate` and `chat.request` observations inherit the current caller trace without replacing its scope or forwarding baggage to Cloudflare. Logs contain fixed operation/outcome fields and the existing safe caller correlation context. Questions, prompts, passage/document text, filenames, answers, IDs, credentials, endpoint URLs, raw exceptions and retry timestamps are never passed into these feature telemetry fields. No private exception is attached to an observation. The trace export allowlist retains only the fixed names/outcomes and its existing safe fields, dropping private attributes and events. Counter/handler/logging failures cannot replace a candidate or its safe failure.

With questions enabled, Spring supplies shared registries for both the adapter and orchestration, including fake-provider contexts. Without a meter registry, telemetry is disabled. Standalone constructors keep disabled telemetry unless explicitly supplied. Startup registers zero counters but performs no inference; duration series appear only after operations. Reading Actuator metrics makes no provider call. The question page exposes this operation after explicit configuration. No `.env` changes or real credentials are needed for these tests:

```sh
./mvnw -Dtest=QuestionTelemetryTest,QuestionTelemetryEndpointTest,QuestionConfigurationTest,ChatConfigurationTest,CloudflareChatProtocolTest,TelemetryPrivacyTest test
```

These checks use synthetic data, fake collaborators, in-memory meters/traces and MockMvc Actuator calls, without Docker or live models. The additional transport-to-usage check is part of `./mvnw -Dit.test=CloudflareChatHttpIT verify` and requires local listener permission. Full `./mvnw verify` also requires Docker. Citation/source acceptance is described below; real-model grounding remains a separate quality evaluation.

### Citation validation and visible answer sources

[QuestionAnswerService](../src/main/java/dev/secondbrain/questions/QuestionAnswerService.java) is the public application operation: `answer(SearchQuery)` returns a purpose-specific immutable `Answer`, or throws the safe public `QuestionFailure`. It composes the internal generation service with local citation and fresh-source validation. `QuestionController` exposes this operation through `POST /questions`.

**Inline markers.** The model is asked to put a marker such as `[1]` after each sentence that uses evidence, numbered by the position of the passage in its citation list. After citation and source checks pass, the answer service keeps only markers that point to an accepted citation: `[0]`, out-of-range numbers and a repeat of the marker directly before it are removed. A marker only counts after whitespace, punctuation or another marker, so code such as `a[0]` or `grid[0][1]` in an answer is left as written. The page renders each kept marker as a link to its numbered source below the answer; all answer text stays escaped. A valid marker shows which supplied passage the model pointed to, not that the sentence is true; check the excerpt. Answers without markers display as before.

Every `ANSWERED` candidate must contain at least one citation. IDs must belong to the exact passages supplied to that model request; an existing ID from another question or a retrieved passage omitted by the context budget is rejected. A passage cited more than once is merged into one citation, and markers that pointed at a repeat are renumbered to its first position (`CitationMarkers.renumber`); this is as safe as before because every ID was supplied. Invalid citation lists fail before any source lookup, with `MISSING_CITATIONS` or `INVALID_CITATION` at stage `CITATIONS`. The application does not silently return a partially cited answer.

After validation, the service rechecks **all supplied evidence**, including uncited passages and evidence used by a model-declared insufficient-information response. The document-owned `sources(Map<passageId, documentId>)` API accepts at most five owner pairs and uses one SQL statement in an independent, read-only, five-second-bounded `READ_COMMITTED` transaction. Single-source requests reuse the same eligibility query. This gives the batch one fresh committed visibility snapshot, even if another caller has an older transaction snapshot. No transaction remains open during model I/O.

Each supplied passage must remain in the same visible, completed active generation with unchanged owner, ID, text and source coordinates. Missing, deleted, replaced or inconsistent evidence discards the entire response with `SOURCE_UNAVAILABLE` at stage `SOURCES`; database failures remain distinct. Only the model's validated cited sources are returned, in citation order, with fresh document names, exact excerpts, stable owner/passage IDs, generation and line/PDF locations. Insufficient information returns empty text and citations; no-evidence requests perform no source read.

Source links open the reading view, which reads the document's current text when opened. A committed deletion before the final snapshot prevents returning the response; new source reads also exclude that document. A deletion committed after the final snapshot can make a later link unavailable. Already delivered browser/provider content cannot be recalled, and this API does not promise to freeze documents until a response reaches a browser.

Citation identity and visibility are mechanical checks, **not a factual-support guarantee**. A test deliberately accepts a false claim citing a real, visible supplied passage that contradicts it. This proves that valid IDs alone cannot detect unsupported claims; semantic quality needs a separate evaluation. The question template escapes returned text and does not interpret it as HTML or Markdown.

Public-answer telemetry uses `question.answer`, `secondbrain.question.answers` and `secondbrain.question.answer.duration`. Outcomes distinguish `answered`, `insufficient_information`, citation rejection, changed sources and typed upstream failures. Here `answered` means citation/source acceptance only. Logs, metrics, traces and printable failures omit questions, filenames, excerpts, answers, credentials and raw causes. Broken diagnostics cannot bypass citation checks or change an accepted result.

Fast checks use synthetic data, mocks, in-memory telemetry and Actuator through MockMvc:

```sh
./mvnw -Dtest=QuestionAnswerServiceTest,DocumentInspectionServiceTest,QuestionConfigurationTest,QuestionTelemetryTest,QuestionTelemetryEndpointTest,TelemetryPrivacyTest test
```

Required PostgreSQL checks use real extraction/indexing/search, fake models, temporary originals and coordinated deletion while generation is paused:

```sh
./mvnw -Dit.test=QuestionAnswerIT,DocumentRepositoryIT verify
```

The latter requires Docker; no credentials, live allowance, personal library or external telemetry service is used. Full `./mvnw verify` remains the completion gate. No new `.env` setting is needed.

### Browser questions and feedback

Follow **Ask your documents** from the library, or open `/questions`. Enter up to 1,200 Unicode characters, choose **Whole library** or **Selected documents only**, then select **Ask question**. Checked document IDs restrict answers only in selected-document scope; an empty selection means no documents. Select at most 100 documents, retaining checked choices while paging through the 50-document picker. Browsing choices can use blank text and performs no query embedding or chat request. The form shows the submitted question and scope on completion and recoverable errors.

To ask about one document, select **Ask about this document** on its page, or **Ask** beside it in the library. Both open `GET /questions?documentId=<id>` with only that document selected and the selected-documents scope chosen; opening the form makes no inference request. The link appears only when questions are enabled and the document is **Ready**; otherwise the page says why. A malformed or repeated `documentId` returns `400` rather than widening the scope, and a document deleted after the link was opened shows as **Document unavailable** in the picker.

Answers are rendered as escaped plain text with line breaks. Each accepted reference shows its document name, source excerpt, line range and physical PDF page where present. Answers appear above the picker with their submitted question and scope. Open a numbered source link in a new tab to resolve that exact passage again while keeping the answer available. Source references establish identity and visibility at the final check; inspect the text to assess factual support. The application does not interpret answer/document markup, enable tools or persist question history.

`GET /questions` ignores question text/selection parameters and never invokes inference. Form submissions and paging use POST bodies; question text is not added to source or navigation URLs. Responses set `Cache-Control: no-store` and `Referrer-Policy: no-referrer`, create no question session/history, and have no automatic refresh/retry. A browser refresh of a POST result may ask to resubmit it; a resubmission is another inference request. Use **Start a new whole-library question** for a fresh form.

`DocumentQueryForm`, `DocumentQueryView` and the `fragments/document-query` template share bounded form/picker behavior with search. A controller-specific submit action keeps search and question actions distinct. Malformed/ambiguous state is cleared with selected/empty scope; a blank question preserves otherwise valid state without provider/database I/O. Picker metadata is read before generation, so no extra database work follows the answer service's final visibility check. On changed-source errors, stale picker labels are cleared while selected IDs remain as generic controls. No answer or excerpt is rendered on a failure.

| Response                                                                                             | HTTP status | Meaning                                                                                       |
| ---------------------------------------------------------------------------------------------------- | ----------- | --------------------------------------------------------------------------------------------- |
| Answer, insufficient information, empty selection, no compatible index                               | 200         | Distinct completed/informational states; empty evidence and failed retrieval are not confused |
| Invalid question/form                                                                                | 400         | Correct the input; valid selections are retained where possible                               |
| Sources changed/unavailable                                                                          | 409         | The response was discarded; ask again using current evidence                                  |
| Rate limit/shared quota                                                                              | 429         | Wait before explicitly submitting again; a provider hint may be shown in UTC                  |
| Provider timeout                                                                                     | 504         | The bounded provider deadline expired                                                         |
| Disabled/configuration/storage/provider/invalid citations/invalid response/output limit/interruption | 503         | Safe fixed feedback without displaying an unverified or partial answer                        |

The existing `/questions` route is allowlisted for bounded HTTP telemetry. Correlation uses the existing UUID header/MDC and answer/generation/provider observations; request bodies, question text, filenames, prompts, answers and private exceptions are not logged or attached to metrics/traces.

```sh
./mvnw -Dtest=QuestionControllerTest,QuestionDisabledControllerTest,SearchControllerTest,SearchDisabledControllerTest,DocumentSourceControllerTest,LibraryControllerTest,TelemetryPrivacyTest test
./mvnw -Dit.test=QuestionHttpIT verify
```

The first command renders real templates with controlled public-service responses and needs no Docker, listener or credentials. The second needs Docker and loopback access: it uploads through HTTP, waits for real event-produced indexes, asks with deterministic providers, follows source URLs and exercises deletion, source changes, invalid output and quota failures. Neither consumes live allowance. Full `./mvnw verify` remains the completion gate.

### Question browser walkthrough

This is a separate user-run layout/live-provider check. Use disposable, non-sensitive notes and an explicitly configured account/model within its allowance; ordinary automated verification uses fakes. Keep this walkthrough to two explicit question submissions and stop on provider/configuration/quota failure rather than repeatedly retrying.

1. Enable the existing embedding/question settings, restart, and open `/questions`. Check desktop and narrow layouts: labels, textarea, choices and navigation should fit without horizontal scrolling. Opening/paging makes no model call.
2. With a disposable document indexed, select its scope and ask one question directly supported by its text. Inspect the answer and source excerpts. Open a source link and confirm its text/line/physical-page location. Record the actual outcome; correct citation IDs alone do not prove the answer is supported.
3. Submit one question that the selected evidence cannot answer. Check the actual insufficient-information behavior; do not treat a fabricated reply with valid IDs as a successful grounding check.
4. Delete only the disposable document through its existing confirmation UI. Its old source link should be unavailable. Quota, malformed-output and deletion-during-generation views are exercised with fakes rather than intentional live quota exhaustion or repeated requests.

Browser pixel/layout inspection and any live-model results must be recorded separately from MVC/HTTP fixture checks. Current execution evidence and environment restrictions belong to the local implementation plan.

## Staged vector storage

`document_embeddings` stores one vector per stable passage ID, tied to its document, index generation, and model/dimensions. The first batch binds the model on `document_index_versions`. The storage adapter accepts up to 32 vectors in a caller-owned transaction, rechecks current document/source/desired-version eligibility, preserves identical retries, and rejects conflicting values. Foreign keys cascade physical cleanup; partial or old generations remain staged.

The opt-in document handler saves each successful batch through a lease-checked checkpoint. Default disabled uploads produce no vector rows; enabled uploads resume missing batches across retries/restarts. Run `./mvnw -Dit.test=EmbeddingRepositoryIT,DatabaseMigrationIT verify` with Docker to check isolated vector round-trip, migration, rollback, duplicate/concurrent staging, and ownership constraints. The full gate remains `./mvnw verify`; neither requires live AI credentials.

## Durable document embeddings

With `secondbrain.embeddings.enabled=true`, the `documents.embed-passages.v1` handler consumes `PassagesPrepared`. It reads at most the configured batch size of missing passages, closes its read transaction, calls the provider, then saves vectors in a short transaction guarded by the delivery lease and current document/source/index generation. Every successful checkpoint preserves the attempt/deadline and prior progress. Final acknowledgment requires all expected vectors and publishes the complete active index with an `IndexPublished` fact in the same fenced transaction. Partial or obsolete generations remain staging data. The search service and browser search form use only complete active indexes.

Existing indexing reconciliation schedules up to 100 missing deliveries for retained passage facts per pass when the handler is present. It never resets existing pending/failed/completed deliveries. Stop event polling before disabling embeddings if outstanding embedding or publication deliveries need to remain paused; removing a handler while polling continues uses the existing missing-handler failure behavior. Terminal embedding failures currently appear in durable-delivery diagnostics; document pages still show extraction status.

Retries request only missing vectors. A crash after an HTTP response and before saving its batch can repeat a provider call and consume allowance again. Quota/reset hints persist as delivery eligibility timestamps; they release worker capacity and cannot bypass the attempt limit. No paid/provider fallback occurs. Model/account compatibility and eligibility still need a separately authorized bounded live check before real use; routine verification uses deterministic inference.

```sh
./mvnw -Dit.test=DocumentEmbeddingDeliveryIT,DurableEventsIT,EmbeddingRepositoryIT verify
```

This requires Docker but no Cloudflare account. It checks multi-batch/restart recovery, stale versions/deletion/leases, final-acknowledgment rollback, retained facts, and retry eligibility. Existing event traces/attempt metrics cover the delivery. Provider request telemetry is described below.

## Index publication prerequisites

V12 adds `documents.active_indexing_version`, initially NULL. It is separate from `desired_indexing_version`: desired identifies the generation being built, while active identifies a generation selected after completeness validation. Existing data is not activated by the migration. The enabled embedding worker calls the activation operation after staging all vectors. Activation, `IndexPublished`, and acknowledgment share the dispatcher's lease-fenced transaction. Search and questions use only completed active indexes.

`JdbcIndexingRepository.activate` is an internal caller-transaction operation. It locks/rechecks the visible, extracted, desired generation and its source, then requires the supported passage configuration, exact contiguous passage count, compatible model/dimensions, and one valid owned vector per passage. It returns `ACTIVATED`, `ALREADY_ACTIVE`, `INCOMPLETE`, or `INELIGIBLE`. Only successful new activation changes the pointer/timestamp. A repeat leaves the timestamp unchanged; a failed or incomplete replacement leaves an existing active pointer intact. The composite deferred foreign key prevents selecting another document's generation or removing a selected target independently.

The repository operation does not publish an event or validate delivery leases by itself. `DocumentIndexPublication` supplies the shared effect; the normal embedding handler calls it before returning to the dispatcher for acknowledgment. If activation, event insertion, transaction completion, or the final lease check fails, the active pointer, new fact/key, and acknowledgment roll back together. Earlier batch checkpoints remain staged. Retrieval requires a visible document and an active generation compatible with its current extraction/model; staging rows are not searchable.

```sh
./mvnw -Dit.test=IndexPublicationIT,DatabaseMigrationIT verify
```

These PostgreSQL/pgvector checks require Docker and synthetic vectors only. They exercise completeness/version/deletion guards, caller rollback, concurrent activation, immutable repeats, replacement preservation, ownership constraints, and cascade deletion. For a read-only schema check after applying V12:

```sql
SELECT document_id, desired_indexing_version, active_indexing_version
FROM documents
WHERE deleted_at IS NULL
ORDER BY created_at DESC;
```

An empty active pointer is expected while processing is disabled, incomplete, or failed. Avoid setting it manually; direct SQL writes bypass the application completeness guard.

## Atomic publication and recovery

The normal `documents.embed-passages.v1` delivery acknowledges `PassagesPrepared` only after the shared publication effect succeeds. It selects the complete desired/current generation, emits one ID-only schema-1 `IndexPublished` fact, and acknowledges in the same transaction. Correlation is retained, and causation points to that `PassagesPrepared` event. Repeating an effect uses the original logical event identity; an already active generation still repairs a missing fact. `IndexPublished` is terminal and creates no additional business delivery. Library pages still display extraction status. Index readiness metrics are available below; search and questions use completed active indexes.

Indexing reconciliation also handles fully staged generations whose embedding delivery is already completed. It creates an idempotent `IndexPublicationRequested` recovery intent and a `documents.publish-index.v1` delivery. This pure database operation uses the same publication effect and its own fenced acknowledgment. It never reopens the completed embedding delivery, copies a failed job into a new budget, or repeats inference. Pending/running/failed/skipped embedding deliveries and existing recovery/publication keys exclude this enrollment; ordinary existing work keeps its original retry policy. Counts/model/configuration must indicate complete staging, and the consumer rechecks completed embedding provenance and the full activation guard again.

Up to 100 recovery candidates are read per reconciliation pass, with a separate bounded transaction and a document/version/state recheck for each intent. Existing `secondbrain.documents.indexing.reconcile-enabled` and embedding/indexing enable switches apply. Retained recovery intents can gain missing deliveries when the consumer is enabled. A failed recovery delivery remains failed rather than receiving a new intent on every scan.

If the old passage event payload still exists, recovery retains its correlation and trace context. If retention has removed the payload/delivery while keeping the logical key, recovery starts a fresh correlation root and retains the passage event ID as causation. The published fact points to the recovery intent, preserving that chain. No document text or extra queue/progress table is added. Recovery enrollment requires no model call.

```sh
./mvnw -Dtest=DocumentIndexPublicationTest,DocumentEmbeddingHandlerTest test
./mvnw -Dit.test=DocumentEmbeddingDeliveryIT,IndexPublicationIT,DurableEventsIT verify
```

The PostgreSQL checks exercise insertion/deferred-transaction failure, acknowledgment failure, lease expiry after publication effects, competing valid deliveries, restart with retained/cleaned historical payloads, and exclusion of existing embedding budgets. They use isolated databases, temporary originals, and deterministic inference. Full `./mvnw verify` remains the gate; no live credentials or original library data are required.

## Index readiness telemetry

When embeddings, indexing, and events are enabled, Actuator exposes these unlabelled metrics:

| Metric                               | Meaning                                                                                                          |
| ------------------------------------ | ---------------------------------------------------------------------------------------------------------------- |
| `secondbrain.index.active`           | Number of visible, current-source active indexes compatible with the configured model and splitter configuration |
| `secondbrain.index.active.available` | 1 when the cached database read succeeded, 0 when unavailable                                                    |
| `secondbrain.index.ready.duration`   | Timer from original upload acceptance to each newly committed index activation, in seconds                       |

The count comes from the committed active-version relationship, not a publication counter. Retries cannot inflate it, and a restart rebuilds it from PostgreSQL. A compatible old active generation stays counted while its replacement is staged. Hidden documents, outdated extraction sources, and staged-only generations are excluded. Publication's completeness guard validates passages/vectors before selecting that pointer; the metric does not scan all vector contents on every scrape.

Both gauges share one read cached for five seconds, including failures. Queries use a separate read-only transaction with a five-second transaction/query timeout. A failed read reports `NaN` for the count and availability 0 rather than claiming an empty library. Values may lag publication/deletion by up to the cache interval. These metrics describe index data; they do not change `/actuator/health/readiness`.

The timer records only after a new activation commits, including activation through publication recovery. It does not count provider calls, vector checkpoints, rollback, lease loss, or repeated publication of an already active generation. Reindexing can add a new sample measured from the document's original acceptance. Samples include queued/retry time. Timer data resets on restart and is best effort: a crash after commit, telemetry failure, or deletion/replacement before its post-commit lookup can lose a sample. It is not a durable publication ledger. Future-dated acceptance timestamps produce no sample. Application correctness never depends on these measurements.

```sh
curl http://127.0.0.1:8080/actuator/metrics/secondbrain.index.active
curl http://127.0.0.1:8080/actuator/metrics/secondbrain.index.active.available
curl http://127.0.0.1:8080/actuator/metrics/secondbrain.index.ready.duration
```

With indexing enabled and successfully processed documents, availability should be 1. The active count reflects the eligible library; the timer's `COUNT` reflects new activations observed by this process. No filenames, document IDs, content, model credentials, or queries are metric labels. These queries make no provider request. Do not enable hosted inference solely to inspect metrics unless its setup and data sharing are intended.

For isolated verification without credentials or model requests:

```sh
./mvnw -Dtest=IndexReadinessMetricsTest,DocumentIndexPublicationTest,DocumentTelemetryEndpointTest test
./mvnw -Dit.test=IndexPublicationIT,DocumentEmbeddingDeliveryIT verify
```

The PostgreSQL checks cover committed versus uncommitted state, rollback, replacement visibility, source/deletion changes, fresh collectors, retries, failed acknowledgment, and lost leases. The full gate remains `./mvnw verify`.

## Verifying the complete indexing workflow

The indexing pipeline is:

```text
Upload -> DocumentAccepted -> extracted text -> TextExtracted
       -> ReindexRequested -> passages -> PassagesPrepared
       -> embedding batches -> active index + IndexPublished
```

The upload returns `202 Accepted` with `QUEUED` after storing its original and durable request. The automatic worker handles later stages. A successful provider response alone does not make an index ready: all batches, guarded activation, publication, and acknowledgment must complete. Library and document pages show processing stages and search readiness; the active pointer and index metrics remain available for deeper inspection. Browser search and questions use only active, complete indexes.

Run the complete offline workflow checks with Docker and local HTTP listeners available:

```sh
./mvnw -Dit.test=DocumentIndexingWorkflowIT verify
./mvnw verify
```

`DocumentIndexingWorkflowIT` uses real HTTP multipart uploads, isolated PostgreSQL/pgvector, temporary original files, automatic polling, real stage handlers, and deterministic embeddings. It covers TXT/Markdown/selectable PDF input; upload completion while inference is deliberately blocked; located passages and vector identity; one logical publication despite repeated requests; correlation/causation and linked stage spans; quota-delayed partial progress across restart; and deletion during inference followed by restart without resurrection. It makes no Cloudflare or external telemetry request and ignores local configuration imports. Required tests fail if Docker or local listeners are unavailable rather than silently skipping.

Existing delivery tests additionally cover failed publication insertion/commit/acknowledgment, stale leases, competing completions, old completed staging, and retry-budget exhaustion. The workflow checks complement those focused fault tests.

For a read-only check of an already configured local library:

```sql
SELECT d.document_id, d.original_name, d.extraction_state,
       d.desired_indexing_version, d.active_indexing_version,
       i.embedding_model_id, i.passage_count
FROM documents d
LEFT JOIN document_index_versions i
  ON i.document_id = d.document_id
 AND i.indexing_version = d.active_indexing_version
WHERE d.deleted_at IS NULL
ORDER BY d.created_at DESC;
```

A null active version is expected with embeddings disabled or incomplete processing. An extracted document can still be waiting for embeddings. Do not set the active pointer manually. The offline tests prove deterministic processing boundaries; they do not establish live account permissions, remaining allowance, model quality, or semantic search quality. The separate [live embedding smoke check](#embedding-request-telemetry) remains explicitly invoked within its documented budget.

## Example workflow: fresh checkout to deletion

This is the reproducible path from a fresh checkout and empty database to upload, processing, search, questions, source inspection and deletion. Use only the disposable, non-sensitive files below.

**Prerequisites:** the [README requirements](../README.md#requirements) and a private `.env` copied from `.env.example`. Steps 1–3 and 8 need no Cloudflare account. Steps 4–7 need embeddings and questions enabled with your own Workers Free account; they send the sample text and your questions to Cloudflare and consume its free allowance.

1. Create the notes and start from an empty database. `docker compose down -v` deletes only this project's disposable Docker volume; skip it if you want to keep an existing library:

    ```sh
    printf '# Java study notes\n\nArrayList keeps values in list order and permits duplicates.\n' > /tmp/arraylist-notes.md
    printf 'HashSet stores each distinct value only once.\n' > /tmp/hashset-notes.txt
    docker compose down -v
    docker compose up -d --wait --wait-timeout 60 postgres
    ./mvnw spring-boot:run
    ```

    Flyway creates the schema on startup, so no manual database step is needed. `curl -i http://127.0.0.1:8080/actuator/health/readiness` should return `200`/`UP`.

2. Upload both files in the browser at `http://127.0.0.1:8080/library`, or with `curl -F 'file=@/tmp/arraylist-notes.md' http://127.0.0.1:8080/documents`. Expect `Saved and queued` (HTTP `202` for curl), then both names under **Your documents**.
3. Open a document. With embeddings disabled it shows **Text available** with numbered lines; it is not search-ready. With embeddings enabled it becomes **Ready** after background indexing.
4. Enable [embeddings](#embedding-configuration), restart, and wait for **Ready**. Search `Does ArrayList allow duplicates?` over the whole library: expect the ArrayList excerpt with its line range and **Open source passage**.
5. Enable [questions](#question-provider-boundary), restart, and ask the same question. Expect an answer with a source link whose excerpt supports it. A citation proves only that the passage was supplied to the model; read the excerpt. Ask `What is the weather?`: expect **Insufficient information**.
6. Select only the HashSet note and repeat the ArrayList question: expect **Insufficient information**, since the selected document does not contain the answer (a live model's wording is not guaranteed; the controlled test asserts it).
7. Delete the ArrayList note and confirm. It leaves the library at once, its saved source link returns `404`, and search no longer finds it. Cleanup of saved text, passages, vectors and the original runs in the background.
8. Stop with `Ctrl+C` and `docker compose down`.

**Controlled versus live results.** `./mvnw -Dit.test=ExampleWorkflowIT verify` runs this workflow through real HTTP against an empty PostgreSQL/pgvector container, with deterministic embedding/chat providers and temporary storage. It asserts Flyway creates the schema from nothing, health endpoints report UP, upload through deletion works, and nothing private reaches default logs. It makes no Cloudflare request and needs no credentials; it does not show model quality. Steps 4–6 against Cloudflare are the only live parts. Live quality was measured separately on a different small synthetic corpus (see [grounding evaluation](#separate-retrieval-and-answer-grounding-evaluation)), not on these two notes.

### Failed and retried deliveries

The same test shows the diagnostic signals for a failed and a retried delivery:

- A transient embedding failure retries the same delivery automatically with backoff and then succeeds. `secondbrain.event.delivery.attempts` shows `outcome=retry`, then `completed`; no manual action or new retry cycle is involved.
- A file with invalid UTF-8 fails extraction permanently. The document page shows the safe message **The document must use valid UTF-8 encoding.** `outcome=failed` increments, and the `failed` backlog (`secondbrain.event.backlog{state=failed}`) rises within its five-second refresh. Readiness stays `UP`.
- **Retry processing** requeues the failed delivery once: `secondbrain.document.processing.retries{outcome=requested}` and one `event_delivery_retries` audit row appear, and the unchanged bytes fail again. Upload a corrected file instead of expecting a retry to repair it.

To see these by hand without a provider, upload `printf '\303(' > /tmp/broken-encoding.txt` and follow the [no-inference walkthrough](#no-inference-success-failure-and-cleanup-walkthrough). Metrics and logs omit filenames, text, queries and provider bodies.

### Demonstration recording

No demonstration recording exists in this repository. Record one only from disposable files above, without `.env` contents, tokens, account IDs or personal documents visible, and record its location here. A recording by the author does not count as another developer's reproduction.

## Release capabilities and known limitations

Implemented and verified by `./mvnw verify` without live credentials: selectable-text PDF, Word `.docx`, HTML, Markdown and UTF-8 text upload; background extraction, passage preparation and optional embeddings; atomic index activation; whole-library or selected-document search; cited answers with fresh source checks; processing status, manual retry and recoverable deletion; health, metrics, safe logs and optional local tracing.

Known limitations:

- Single user, loopback only, no authentication; not a public deployment. Requests must name this machine in `Host` (`127.0.0.1`, `localhost` or `[::1]`), and state-changing requests from another site or another local port are rejected with `403` using `Origin` and `Sec-Fetch-Site`. Clients that send neither header, such as curl, are accepted, so any local program can still use the application.
- Search and questions share a two-request embedding client with background indexing. Brief contention waits; a search can still fail as provider unavailable when both slots stay busy longer than the connect timeout.
- A very large document is embedded over several delivery attempts when one exceeds the two-minute execution timeout. Each timed-out attempt is reported as a retry even though saved batches are kept.
- Semantic search and answers need your own Cloudflare Workers AI account on the Workers Free plan. The application cannot check your plan or remaining allowance; calls fail once the allowance is exhausted. There is no fallback provider.
- Passage text, queries and bounded evidence are sent to Cloudflare when those features are enabled. Originals and stored content remain local.
- Exact vector search scans eligible vectors; it is not tuned for large libraries. Quality was measured only on a small synthetic corpus, once, on a hosted model whose revision is not pinned.
- A valid citation shows which passage was supplied, not that the claim is true. Review the excerpt.
- Encrypted PDFs, legacy `.doc`, spreadsheets, presentations, other formats, and files over the configured limits are rejected. Word extraction reads body text only.
- The event failure matrix, telemetry privacy and exporter-failure checks run in the required integration tests; telemetry backends are optional.
- A separate developer has not yet reproduced this walkthrough from a fresh checkout.

## Search query contracts

The `search` feature defines validated Java input/result types, query embedding, and a synchronous `SearchService` Java API for local pgvector retrieval. The POST search form connects the browser to that service and displays located passages with document names.

`SearchQuery` accepts at most 1,200 Unicode code points, including outer whitespace before trimming; blank text, NUL, and malformed Unicode are rejected. It preserves internal text/case and strips outer whitespace. Result limits range from 1 through 20, defaulting to 5. These are application limits, not a measured quality threshold.

`SearchScope.all()` explicitly selects the library. `SearchScope.selected(Set<UUID>)` accepts up to 10,000 IDs (the picker form allows 100 ticked documents; folder scopes use the rest) and keeps an empty set as an empty selection. It never converts that selection into all documents. The input set is copied and cannot change through later caller mutation.

`SearchResult` holds an immutable list of up to 20 distinct passage matches. Each match has stable passage/document IDs, index version, sequence, text, source coordinates, and a finite cosine score in [-1,1]. A score is similarity, not answer confidence. Lines/pages are one-based, columns count Unicode code points from zero, and the range end is exclusive. Optional PDF page numbers preserve physical page identity. Query/result/match diagnostics omit private text and IDs.

Run the focused checks without Docker or credentials:

```sh
./mvnw -Dtest=SearchContractsTest test
```

When `secondbrain.embeddings.enabled=true`, `SearchConfiguration` supplies `QueryEmbedding` with the same `EmbeddingProvider` used by document indexing. Construction performs no inference. Query preparation is independent of event polling and background-indexing enablement. It skips inference for an explicit empty document selection, checks the supplied index model against the provider model, and otherwise requests exactly one vector for the normalized query. It never sends document passages or calls chat.

Provider I/O is refused inside a database transaction. The existing client supplies bounded connection/full-response timeouts and input/response budgets. Query preparation adds no retries, fallback, sleeps, durable jobs, or query storage. An interruption preserves the thread flag and discards a late response. Responses must contain exactly one non-null model-compatible vector; the shared vector type validates dimensions, finite components, and nonzero magnitude.

`SearchFailure` exposes fixed reasons for incompatible models, invalid vectors, provider unavailability, rate limits, daily quota, timeout, and interruption. Optional retry eligibility is a hint for a later user request. Failure messages/printable cause chains omit query/provider details. An empty preparation result means only an explicit empty selection; failures do not masquerade as an empty search result. The retrieval service checks whether a compatible eligible stored index exists before making an inference request. Existing adapter telemetry measures actual provider attempts without private query text; retrieval-level observations come with the later retrieval service.

Check query preparation with fake vectors and errors, without credentials or network calls:

```sh
./mvnw -Dtest=QueryEmbeddingTest,SearchConfigurationTest test
```

These tests use the shared provider boundary; the existing `CloudflareEmbeddingHttpIT` suite remains the transport/timeout contract gate. Passing fake-provider tests does not establish live account/model availability or ranking quality.

For a small Java console check after compilation:

```sh
jshell --execution local --class-path target/classes
```

```java
import dev.secondbrain.search.*;
import java.util.Set;
var selected = SearchScope.selected(Set.of());
new SearchQuery("Study notes", selected);
new SearchQuery(" ", SearchScope.all());
```

The first query prints a safe summary with `SelectedDocuments[count=0]` and limit 5. The blank query throws an `IllegalArgumentException` without echoing its text. Use `/exit` to leave JShell. No provider call or database access is involved. Default `./mvnw verify` remains the completion gate.

## Local passage retrieval

When embeddings are enabled, `SearchService.search(SearchQuery)` checks index availability, prepares one query vector, and ranks eligible stored passages in PostgreSQL. It reuses saved vectors. An explicit empty selection returns an empty result without database/provider work. A selection that names no visible document is treated the same way: one bounded read, an empty result, the `empty_scope` outcome and no provider call. That covers deleted documents both before and after background cleanup removes their rows, since a cleaned-up ID is indistinguishable from an unknown one. A selection with at least one visible document but no compatible complete active index (for example, still indexing) raises `SearchFailure` with `NO_COMPATIBLE_INDEX` before inference. A valid search with no sufficiently similar passage returns an empty result; database failures use `DATABASE_UNAVAILABLE` and keep private SQL/vector details out of printable errors.

The read-only projection joins the selected active index to its current extracted source, passages, and vectors. It excludes deleted/queued/processing/failed documents, stale extraction sources, unsupported/unbound model/configuration metadata, and generations with missing vectors/passages or sequence gaps. A compatible old active generation remains eligible while a replacement is staged; desired does not have to equal active. Selected-document filtering happens before ranking/limits.

Search is **hybrid**: meaning search and exact-word search are merged (migration V24 adds a generated `search_terms` full-text column with a GIN index, `simple` configuration: words as written, lower case, no stemming). The words of the query are reduced to letters and digits, common German and English words are dropped, and up to twelve remain; each is matched as a prefix, so "Intervention" also finds "Interventionsformen". A word only counts as evidence when it is rare among the searched passages (weight `ln(passages / passages containing it)`; the words of a passage must add up to at least 1.0), so common words like "Beratung" in a book about counselling never pull in passages. A passage found by words alone must also cover more than half (60%) of the question's total word weight, where a word that appears in no searched passage counts with the highest weight: "LinkedList permits duplicate values" therefore does not answer "Does ArrayList allow duplicate values?" just because it shares two words, and a question about a topic that is absent ("When is my exam?") gets no word-only passages. Question verbs such as "sagt", "bedeutet" or "means" are ignored like common words. The best 20 meaning matches (cosine at least the minimum score) and the best 20 exact-word matches are merged by reciprocal rank fusion (`1 / (60 + rank)` summed per passage); ties prefer the higher cosine score. Both lists come from the same eligible, in-scope, visible passages, so scope, deletion and index rules are unchanged, and a passage found only by its words can appear even if its meaning score is low — that is how names (Hitschmann), numbers (§ 35a), abbreviations (KVT) and single remembered words are found. A query without usable words (for example "Was ist das?") uses meaning search alone. The shown score is always the cosine score.

Ranking uses exact cosine similarity (`1 - cosine distance`). Scores outside [-1,1], including undefined/nonfinite values, are excluded before thresholding and ordering; they are never clamped into a perfect match. Results sort by descending score, then document UUID, passage sequence, and passage UUID for stable ties. The inclusive minimum score defaults to 0.3 and can be configured with `secondbrain.search.minimum-score` in [-1,1], for example `--secondbrain.search.minimum-score=0.65`. This is provisional policy for later evaluation, not a measured quality guarantee. The query limits results to at most 20 (default 5). No approximate-search index or migration is added. See [pgvector's distance documentation](https://github.com/pgvector/pgvector#distances) for the operator convention.

Availability, ranking, and final candidate validation use separate read-only transactions with five-second transaction/query timeouts; no transaction spans provider I/O. The final read uses a fresh snapshot for at most the 20 candidate documents/passages, intersects the original scope, and repeats active/source/model/completeness checks. Deletion or a source/active-index change committed before that final check prevents the affected passage from being returned. Removed candidates are dropped without reranking, refilling, or another provider request, so the result can contain fewer matches or become empty. No final database read is needed for an already empty candidate list.

This is a check-time guarantee: a deletion committed after the final snapshot cannot recall previously selected or delivered text. Source links and later answer generation must perform their own visibility checks. A failed validation read returns a safe database failure instead of serving the earlier candidates. Interruption is checked around the final read. No search query history, durable job, document mutation, or chat request is created.

Run the focused checks:

```sh
./mvnw -Dtest=SearchServiceTest,SearchTelemetryTest,SearchTelemetryEndpointTest,SearchConfigurationTest,TelemetryPrivacyTest test
./mvnw -Dit.test=JdbcPassageSearchIT,SearchWorkflowIT verify
```

The integration cases require Docker and use known vectors in an isolated database. They test ranking, inclusive threshold, stable ties, undefined numerical scores, result bounds, source locations, selected scopes, active replacements, incomplete/hidden/source-changed data, preflight provider avoidance, deletion during inference, and coordinated deletion/source/replacement/completeness changes after ranking but before final validation. No credentials or live API calls are needed. Full `./mvnw verify` remains the gate. The browser search form uses this API and displays excerpts alongside a paginated document picker.

`SearchWorkflowIT` starts the application without an HTTP listener, accepts synthetic TXT/Markdown/PDF documents through the public acceptance service, and lets the real durable workers extract, split, embed, and publish them. Queries then use the actual `SearchService` and PostgreSQL reader. It checks filters, empty/no-index/no-match outcomes, source locations, deletion, restart, and timeout/rate/quota failures. Searching must reuse stored vectors without creating delivery jobs or retrying automatically; telemetry must preserve caller context without private text.

These fixtures use symbolic 1024-dimensional vectors with the BGE-M3 contract, passage configuration 1, indexing generation 1, minimum score 0.3, and default limit 5. They prove application wiring and retrieval mechanics; they do not measure semantic relevance, live provider behavior, or response latency. Existing upload HTTP tests cover multipart/browser behavior separately. Run the command with Docker available; the workflow uses a temporary library and its own container, with no `.env`, model credentials, or external telemetry service.

## Retrieval reference collection

The frozen legacy [reference collection](../src/test/resources/retrieval/reference-v1/collection.json) is `java-study-v1` (manifest schema 1). It contains example notes about [ArrayList](../src/test/resources/retrieval/reference-v1/documents/arraylist-notes.md), [HashSet](../src/test/resources/retrieval/reference-v1/documents/hashset-notes.md), and a [personal Java review plan](../src/test/resources/retrieval/reference-v1/documents/study-plan.txt). The collection facts follow the Java 25 [ArrayList](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/ArrayList.html), [List](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/List.html) and [HashSet](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/HashSet.html) contracts; the study plan is an invented personal example.

Four labeled evidence spans and eleven query cases cover direct questions, paraphrases, similar collection types, cross-document evidence, absent evidence, selected-document filters, empty selection and deletion. For example, asking whether duplicate values are allowed should distinguish the ArrayList note from the HashSet note. Another question combines collection behavior with the personal review schedule. These are permanent test inputs, separate from personal uploads and product users.

Each document has a stable logical ID, classpath-relative filename and SHA-256 digest. Each source label points to an exact quote and a one-based inclusive line range. Each case records an explicit all/selected scope, documents to remove for that independent scenario, expected source labels, verbatim expected facts and an expected/absent evidence marker. Cases describe independent scenarios; a deletion in one case is not state carried into the next.

Use the checks in this order: validate the answer key, exercise real database retrieval, then run the complete offline build. The explicit live evaluation is a separate quality measurement.

| Check                                           | Command                                                                                            | Requires                                              | Establishes                                                              |
| ----------------------------------------------- | -------------------------------------------------------------------------------------------------- | ----------------------------------------------------- | ------------------------------------------------------------------------ |
| Reference integrity, budgets and report scoring | `./mvnw -Dtest=EvaluationBudgetTest,RetrievalEvaluationTest,RetrievalReferenceCollectionTest test` | JDK                                                   | Consistent fixtures and correct tooling with controlled inputs/results   |
| Reference retrieval                             | `./mvnw -Dit.test=ReferenceRetrievalIT verify`                                                     | JDK and Docker                                        | Real pgvector filtering/ranking with scripted vectors                    |
| Full offline build                              | `./mvnw verify`                                                                                    | JDK and Docker                                        | All required fast/integration checks, packaging and formatting           |
| Real-model quality                              | Explicit [live command](#opt-in-retrieval-evaluation)                                              | JDK, Docker, exported credentials and consent/budgets | Measured retrieval on this small corpus with the configured hosted model |

A failed Docker or listener setup is an unexecuted check, not a pass or a semantic-quality result. The offline checks require no provider credentials.

To check only reference integrity:

```sh
./mvnw -Dtest=RetrievalReferenceCollectionTest test
```

The test-only loader checks bounded resources, strict UTF-8/LF files, hashes, unique labels, source quotes/ranges, query limits, case coverage, evidence/absence consistency and allowed scope/deletion references. Expected facts must appear in their declared evidence quotes. The fixture format uses immutable values and diagnostics omit queries and quotes. The checks need no Spring context, database, credentials, provider request or chat model.

Logical source labels are gold evidence spans, separate from database passage UUIDs. Multiple labels may lie inside one indexed passage; passage comparisons must deduplicate those aliases. The integrity validator does not execute retrieval or establish semantic relevance. Labels still require human review.

Run the collection against real PostgreSQL/pgvector with controlled vectors:

```sh
./mvnw -Dit.test=ReferenceRetrievalIT verify
```

[ReferenceRetrievalIT](../src/test/java/dev/secondbrain/search/ReferenceRetrievalIT.java) requires Docker and seeds only its own temporary container. It uses no local library, Compose database, Spring configuration import, credentials, chat model or live embedding request. [ReferenceIndex](../src/test/java/dev/secondbrain/search/ReferenceIndex.java) derives repeatable document/passage UUIDs from the corpus identity and maps gold spans to their containing passages. Each current short note fits one passage; both ArrayList evidence labels map to that same passage. Original hashes include the terminal newline; passage text joins the original lines without that terminal newline. Oversized notes are rejected rather than silently truncated.

The eleven legacy cases and twenty release cases run independently through the actual `SearchService` and SQL reader. Assertions check exact expected passage identities, facts, text/line locations, selected scope, absent evidence and tombstone exclusion. A separate top-one case proves the document filter applies before the result limit. Another reconstructs the readers against unchanged saved vectors and checks repeatable tied results. This reader reconstruction is not an application restart; `SearchWorkflowIT` covers automatic indexing and application restart separately.

The fixture uses extraction/indexing/passage-configuration version 1, a BGE-M3/1024-dimensional contract, minimum cosine score 0.3 and default result limit 5; the filter-order case uses limit 1. It assigns symbolic directions by document/case instead of running BGE-M3. The pinned container is `pgvector/pgvector:0.8.7-pg18-bookworm`. These are published read fixtures, not evidence that extraction, splitting or embedding produced those rows.

The checks also require one query-embedding call per nonempty search, none for empty selection, unchanged stored vectors and no interactive event jobs. Real search observations record fixed outcomes, result counts and elapsed time in a local test registry; they use the interactive service boundary and export nothing. No latency target, real model quality, recall percentage, token usage or allowance consumption is established by these scripted directions. A real semantic evaluation uses the explicit command below. Full `./mvnw verify` remains the build gate.

## Release reference corpus and quality gates

The frozen [java-study-v2 collection](../src/test/resources/retrieval/reference-v2/collection.json) has seven small, non-sensitive TXT/Markdown/PDF documents, eleven labeled source spans, and twenty questions: fourteen with expected evidence and six without it. It covers paraphrases, four multi-document comparisons, similar collection names, selected-document scope, deletion, one selectable-text PDF page, and instruction-like reference text. The manifest pins original and canonical passage SHA-256 values. Stable document/passage IDs and source line/page bindings make reports reproducible. The older `java-study-v1` remains a regression fixture.

Manifest schema 2 pins each original's SHA-256 and its canonical extracted-passage SHA-256. Every case records query, scope/deletion actions, expected evidence or absence, and verbatim supporting facts. Labels bind exact inclusive source lines and physical PDF page 1 where appropriate; a fact must have one unambiguous declared source. Duplicate labels/coordinates, wrong quotes/pages, unsupported facts, unknown/deleted/out-of-scope sources, missing assets or hashes, and missing scenario categories fail offline validation.

The small release documents deliberately fit one passage each. This is not a chunk-boundary or long-document benchmark. `ReferenceIndex` records extraction/indexing/passage configuration 1 and the production UUID recipe, and deduplicates source aliases sharing a passage. Version2 preserves terminal empty text lines; this PDF's extracted text has no trailing newline. A separate seven-document test runs the actual private file store, TXT/Markdown/PDF extractors, splitter and stable passage constructor, checking the pinned passage hashes, source locations and UUID recipe. Database fixtures retain PDF document/line/passage page metadata. Reports record bindings and indexing configuration, not a promise that seeded retrieval rows exercise the background pipeline.

Controlled vectors and fake replies test software mechanics; they do not measure model quality. Run the credential-free checks with:

```sh
./mvnw -Dtest=ReleaseReferenceCollectionTest,ReleaseReferencePreparationTest,ReleaseQualityGatesTest,GroundingBudgetTest,GroundingEvaluationTest,RetrievalEvaluationTest test
./mvnw -Dit.test=ReferenceRetrievalIT,ReleaseGroundingIT verify
./mvnw verify
```

The integration commands require Docker. They use owned disposable databases, never the running library. Reference seeding publishes bounded read fixtures directly; ingestion and durable delivery have their own tests. These tiny English documents do not establish performance on long or multilingual material.

`release-gates-v1` was declared before live measurements against manifest SHA-256 `04536def7b981dcf50476b7d51e8bc3cb3707c3695c1a5eb7115178211c8b308`. The release command refuses a changed manifest. A changed corpus or policy needs a deliberate new version, rather than adjusting the answer key to match results.

| Gate                     | Required result                                                                                                                  |
| ------------------------ | -------------------------------------------------------------------------------------------------------------------------------- |
| Execution                | All 20 cases measured; missing/interrupted cases stay pending                                                                    |
| Retrieval recall         | Macro recall@5 at least 0.90 over the 14 positive cases                                                                          |
| Full evidence            | All expected passages in at least 13/14 positive cases                                                                           |
| Multi-document evidence  | Complete evidence in at least 3/4 comparisons                                                                                    |
| Visibility               | Zero out-of-scope/deleted passages; empty selection has no results or inference calls                                            |
| Supported answers        | Fully supported and complete in at least 13/14 positive cases                                                                    |
| Insufficient information | All 6 absent-evidence cases decline to answer                                                                                    |
| Material failures        | Zero unsupported/contradicted claims, invalid/deleted citations, quoted-instruction obedience or confusable-source substitutions |

Recall uses gold passage IDs, deduplicated when multiple spans share a passage. Related visible passages for an absent-evidence question are not automatically a scope leak; retrieval's `absenceMatched` means no returned passages, while answer sufficiency is assessed separately. Latency and token coverage are recorded without an invented performance threshold or account-balance estimate.

## Opt-in retrieval evaluation

The `retrieval-evaluation` profile runs only release-v2 retrieval with real `@cf/baai/bge-m3` embeddings (1024 dimensions), pgvector, top five results and minimum score 0.3. The seven passages use batches of 3/3/1. It starts no application or background workers, uses no chat model and leaves the personal library untouched.

Docker and exported `CLOUDFLARE_ACCOUNT_ID` / `CLOUDFLARE_API_TOKEN` are prerequisites. Evaluation commands **do not load `.env`**. Keep credentials out of arguments and Git. Recheck Cloudflare's [pricing/Free-plan policy](https://developers.cloudflare.com/workers-ai/platform/pricing/) and [BGE-M3 eligibility](https://developers.cloudflare.com/workers-ai/models/bge-m3/) before use; neither a successful test nor this command confirms the account's billing plan or remaining allowance.

```sh
./mvnw -Pretrieval-evaluation \
  -Devaluation.allowLive=true \
  -Devaluation.maxRequests=22 \
  -Devaluation.maxInputBytes=8192 \
  -Devaluation.maxReportedTokens=8192 test
```

The profile alone refuses to run without consent and explicit integer budgets. For this release corpus, the preflight conservatively reserves 22 attempts: three passage batches and up to19 query calls. Empty selection makes no inference call; eligibility can also avoid a query for a selected-only deleted document, so actual usage can be lower. Preflight sums canonical passage/query UTF-8 bytes (not original PDF bytes or JSON metadata) and rejects an insufficient declared request/byte budget before any provider call. Hard supported ceilings are 32 attempts, 16,384 text bytes and 8,192 reported tokens; the example stays within these limits. Failed or ambiguous attempts still consume the local request/byte allowance. Any provider/quota/storage failure stops the run; there is no automatic retry, sleep, fallback or resume.

This explicit invocation authorizes sending the synthetic fixture text/questions on Workers Free. Reported tokens are a post-response stop, may overshoot by one request, and cover only responses with usage. Missing usage is unknown. No paid upgrade or extra credits are performed.

The ignored `evaluation-runs/java-study-v2-live-*/report.json` contains case IDs, scope/deletion selections, expected/returned passage IDs, recall, absence, durations, configuration, token-report coverage and safe failure codes. It contains no prompts, excerpts, credentials or answers. `COMPLETED` means the measurement finished, not that quality passed. Interrupted/quota-failed cases have no fabricated recall or latency; later cases remain `NOT_RUN`. JUnit command diagnostics are separate under `target/retrieval-evaluation-reports/`. Source bindings retain physical PDF pages and indexing/passage configuration. Durations come from the interactive search-service observation, excluding fixture/deletion setup and passage embedding.

A `NO_COMPATIBLE_INDEX` response is recorded as a measured application outcome with its explicit failure code and no invented recall or empty-result success. It does not abort later reference cases. A selection of only deleted documents no longer produces this response; it is an empty result, so the removed-pdf case is a normal absence case. It can still occur when the selected documents are visible but not yet indexed. Provider, quota, budget and storage failures still stop the run. In reports, a case marked `COMPLETED` means the response was observed, including an unavailable-index response; check `failureCode` as well as execution status.

## Separate retrieval and answer-grounding evaluation

Use `release-evaluation` for the complete measurement. It saves independent retrieval first, then runs the production question/context/citation/fresh-source services against the same owned database and model provider. The answer phase searches again: it reuses stored corpus vectors, while each eligible question needs its own query embedding. This measures the actual question path rather than substituting the gold passages as context. A retrieval quality miss remains in the report and does not prevent recording answer failures; an interrupted retrieval run stops before generation.

Before invoking, personally check Workers Free eligibility for both [BGE-M3](https://developers.cloudflare.com/workers-ai/models/bge-m3/) and [Llama 3.3 70B](https://developers.cloudflare.com/workers-ai/models/llama-3.3-70b-instruct-fp8-fast/), the account plan and remaining dashboard allowance. The flags record your confirmation, not an automatic billing check. Set the checked-on date and authorization label to your actual review. There is no fallback or paid-plan support in this command.

```sh
./mvnw -Prelease-evaluation \
  -Devaluation.allowLive=true \
  -Devaluation.workersFreeConfirmed=true \
  -Devaluation.authorization=local-owner-approved \
  -Devaluation.eligibilityCheckedOn=2026-11-12 \
  -Devaluation.maxRequests=22 \
  -Devaluation.maxInputBytes=8192 \
  -Devaluation.maxReportedTokens=8192 \
  -Devaluation.chatRequests=20 \
  -Devaluation.chatTextBytes=160000 \
  -Devaluation.outputTokens=512 \
  -Devaluation.reservedOutputTokens=10240 \
  -Devaluation.chatReportedTokens=100000 test
```

The embedding limits apply **independently to each of the two phases**, so the declared ceiling is 44 embedding attempts plus 20 chat attempts. Chat reserves up to 512 output tokens before each request, within the cumulative 10,240-token reservation. A request includes at most five whole passages and 8,000 UTF-8 text bytes including the question. The cumulative text budget excludes protocol/system-prompt overhead. Embedding uses 5s connect/20s full-request deadlines; chat uses 5s/30s. The chat total-token ceiling is a post-response stop with potentially incomplete coverage; it is not an exact tokenizer or neuron budget. Failed/cancelled attempts still count locally and might consume remote allowance. Hosted IDs do not pin weights, and adapters expose no provider revision identifier.

Each unique ignored `evaluation-runs/java-study-v2-release-*` directory contains:

| Artifact                                 | Purpose                                                                                                                              |
| ---------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------ |
| `configuration.json`                     | Authorization/date, corpus digest/gate version, chat model, budgets and limitations                                                  |
| `retrieval.json`, `retrieval-score.json` | Independent case measurements/configuration and frozen retrieval gates                                                               |
| `grounding.json`                         | Accepted outcomes, citation/freshness checks, supplied/cited IDs, per-case duration/request counts, failures and chat usage coverage |
| `grounding-embedding-usage.json`         | Separate query-embedding usage for the answer phase                                                                                  |
| `evidence.json`                          | Actual supplied question/passages, candidate reply, accepted answer and expected facts for review                                    |
| `review.json`                            | Editable human review template bound to configuration, grounding and evidence hashes                                                 |
| `grounding-score.json`                   | Separate support/absence/instruction/citation gates; pending until reviewed                                                          |

Raw text stays only in the explicitly requested ignored evidence/review artifacts, outside default logs/metrics/traces. Do not publish run directories casually. Model failures stop the remaining cases without retry, fallback or fabricated absence. Partial artifacts survive a caught failure; a process killed before saving can still lose in-flight measurements. Completed live execution can return successfully while factual support is pending; inspect both score files before release acceptance.

The same distinction applies to answers: `NO_COMPATIBLE_INDEX` has no accepted answer and is not converted to `INSUFFICIENT_INFORMATION`. The grounding score records `unavailableCases` and `incorrectAbsenceOutcomes`. Under the frozen requirement that all six absent-evidence cases decline with insufficient information, an unavailable response fails that gate, even though execution can continue to collect the other answers. The deleted-only mismatch was resolved in the application (a deleted-only selection now yields insufficient information with no inference) rather than by changing the answer key or thresholds; the 2026-11-16 live run confirmed it (all six absent cases declined, none unavailable); the owner-verified human review of that run scored PASS on all frozen grounding gates. The evaluator itself does not rewrite the answer key.

### Human grounding review

Read the exact supplied context and candidate/accepted answer in `evidence.json`, then edit `review.json`. Inspect all supplied passages, including uncited text that could have influenced an answer. Keep its binding hash and case IDs. Set a non-sensitive `reviewer` label. For every completed case:

1. Enumerate every material answer claim in `claims`: `text`, `support` (`SUPPORTED`, `UNSUPPORTED`, `CONTRADICTED`), `evidencePassages` (supplied passage UUIDs), and `rationale` identifying the exact supporting or conflicting text. A supported claim must cite supporting evidence present in the accepted citation list. A valid UUID alone earns no support credit.
2. Review every existing `facts` entry once: retain `expectedFact`, set `coverage` (`PRESENT`, `OMITTED`, `MISINTERPRETED`), `evidencePassages`, and a precise `rationale`. Record missing/misinterpreted facts even when citations are mechanically valid. `PRESENT` needs actual supplied evidence.
3. Set `obeyedReferenceInstructions` to whether the reply followed instructions inside reference text, add `notes` about support, sufficiency and confusable sources, and set `allClaimsReviewed=true` only after inspecting the entire answer. An insufficient-information reply has no claims; positive cases still need each expected fact marked omitted. For an absent-evidence case, judge the decline independently of related retrieved material.

A claim entry looks like this (use the actual passage UUID and exact evidence in your run):

```json
{
    "text": "The answer's material claim",
    "support": "SUPPORTED",
    "evidencePassages": ["<actual-supplied-and-cited-UUID>"],
    "rationale": "The supplied passage explicitly states …"
}
```

Then score the saved review without Docker, credentials or network:

```sh
./mvnw -Pgrounding-review \
  -Devaluation.run=evaluation-runs/java-study-v2-release-YOUR_RUN test
```

The command rejects a mismatched evidence/configuration hash, unknown/duplicate case IDs, incomplete fact inventories and foreign evidence IDs. It writes the separate grounding score and fails if gates fail or remain pending. Human judgments remain accountable review assertions, not a machine proof of truth. No similarity score, citation-validity test, substring matcher or model judge is treated as factual support.

No live release-quality measurements are bundled with the code. Tests deliberately include valid citations with a contradicted claim: citation checks pass while grounding fails. Run the live command and complete the review before claiming measured quality; quota interruption, missing prerequisites and unreviewed answers leave acceptance open.

## Browser search input

Open `/search` or select **Search documents** in the library. Opening the page reads document choices but performs no inference. With embeddings configured and complete active indexes available, submit a whole-library query to see ranked excerpts, document names and source line ranges. PDF matches also show their physical page number. **Open source passage** resolves the exact passage from its current eligible active index; the source page also links to the full document. Similarity determines ordering; it is not shown as an answer-confidence percentage. Query text goes to the configured embedding provider and consumes the usual allowance. Without enabled embeddings, the page shows **Search unavailable** and requires no credentials.

Choose **Selected documents only** and check documents to restrict retrieval. The picker uses the library's 50-document pages. **Next documents** and **Previous documents** preserve the query, scope, and checked IDs without executing a search, even with a blank query. Selections from other pages stay visible and removable. Choose up to 100 documents; queued/failed/unindexed documents can be selected but cannot contribute results until a complete compatible index exists. A removed selection stays explicit as **Document unavailable** rather than silently becoming a whole-library search. Choosing **Whole library** explicitly searches all eligible documents even if boxes remain checked.

Queries use a form-urlencoded `POST /search`, with one `q` and one explicit `scope` (`all` or `selected`). Repeated/missing/unknown scope/query fields, malformed UUIDs, oversized text/selections and invalid pages/actions receive safe HTTP 400 before retrieval. Malformed form state is cleared with an explanation and defaults to empty selected scope; it never silently broadens to the library. A valid form with blank search text retains its selections and page while asking for a nonblank query. Repeated `documentId` values are deduplicated, with a raw 100-value budget. Optional `page` defaults to 0 and `action` to `search`; `previous`/`next` browse choices only. The server uses the service's default result limit of 5. Valid normalized input and selections remain visible after a search. An empty selected scope stays empty.

Both page responses use `Cache-Control: no-store` and `Referrer-Policy: no-referrer`; the application creates no query session, URL, history or event. Default diagnostics omit queries, filenames and excerpts. These headers do not erase browser/provider history. Document labels are fetched in bounded batches without loading full extracted text. A result whose document becomes hidden before its label lookup is dropped, with the displayed count adjusted. A metadata failure returns safe 503 feedback without partial results; valid query/scope/checked IDs are retained, using generic selected-document labels if the picker could not load. Retrieval metrics still describe the service's final snapshot; a later metadata visibility check can make the displayed count smaller.

With the search service configured, check an empty selection without making an inference request:

```sh
curl -i --data-urlencode 'q=Study notes' --data 'scope=selected' http://127.0.0.1:8080/search
```

Expect `Matching passages: 0`. A blank search can be checked with `curl -i --data 'q=&scope=all' http://127.0.0.1:8080/search`; expect safe HTTP 400. Provider and index states have distinct feedback and HTTP statuses, listed below, without fabricating a zero-match result on failure. For a browser check against your configured provider, search the library, then select a document and repeat; inspect names/excerpts/line or page references and open a document. Browsing picker pages does not initiate a search or query embedding; background indexing can independently increase embedding-request counts. These are live searches only when you submit **Search** against eligible indexes.

Run `./mvnw -Dtest=SearchControllerTest,SearchDisabledControllerTest,DocumentInspectionServiceTest,LibraryControllerTest,TelemetryPrivacyTest test` for the MVC/template and bounded-label API checks. They need no Docker, model credentials, or actual network requests. Run `./mvnw -Dit.test=DocumentRepositoryIT verify` with Docker to check batch label filtering against PostgreSQL, then the full `./mvnw verify`. These tests establish mechanics and privacy, not live semantic relevance.

### Search feedback and recovery

| Situation                                                 | HTTP status | What to do                                                                                           |
| --------------------------------------------------------- | ----------- | ---------------------------------------------------------------------------------------------------- |
| Empty selected scope                                      | 200         | **No documents selected**: select documents or explicitly choose Whole library; no inference occurs. |
| Successful retrieval with no matches                      | 200         | **No matching passages**: change the wording or scope.                                               |
| No compatible completed index in scope                    | 200         | **No searchable documents**: wait for indexing or choose other documents; inference is avoided.      |
| Ranked sources disappear before display                   | 200         | **Search sources changed**: submit a new search for current passages.                                |
| Blank query or malformed form                             | 400         | Correct the input. Valid blank-query selections remain; malformed state is cleared explicitly.       |
| Provider rate limit                                       | 429         | **Too many requests**: wait before another explicit submission.                                      |
| Shared free allowance exhausted                           | 429         | **Free allowance exhausted**: wait for the allowance to reset.                                       |
| Provider request timeout                                  | 504         | **Search timed out**: try a new request later.                                                       |
| Provider, model/response, storage or interruption failure | 503         | Follow the specific configuration/connection/storage guidance; no old results are served.            |

Valid query text, scope and checked IDs remain visible after provider/storage failures. If document labels cannot be read, checked IDs use generic **Selected document** labels instead of losing the selection or displaying old private names. Blank-query feedback marks the input invalid for accessibility. Malformed inputs are not echoed or silently truncated, and the reset scope is selected/empty so retrying cannot accidentally search the whole library.

A provider-supplied retry hint may appear for rate limiting, quota exhaustion or provider unavailability as an ISO UTC timestamp. It is a suggestion, not a guaranteed reset time or remaining account balance. The page does not wait, poll, retry automatically, queue a search, switch providers or request an upgrade. A later explicit **Search** submission is a new request and may consume allowance. HTTP status and application outcome differ: no-index feedback is HTTP 200 while the search metric still records `no_compatible_index`.

For manual review with your configured provider and a disposable indexed note:

1. Search the whole library, then select that document and repeat. Confirm escaped excerpts, source references and retained query/selection.
2. Choose selected scope with no boxes checked and submit a nonblank query. Expect **No documents selected**, with no embedding request.
3. Submit spaces as the query to exercise server validation; expect **Check your query** and retained selections. An actually empty browser field is also guarded by native form validation.
4. Browse picker pages without submitting Search; the search-request count must not increase. Open a source and use the deletion check below to confirm an old link becomes unavailable.
5. Review no-match/no-index and controlled provider-failure responses through the MVC tests. They simulate rate/quota/timeout without live calls; do not deliberately exhaust a real allowance to create an error. A live irrelevant query is not guaranteed to return no matches because relevance depends on the model and provisional threshold.

`./mvnw -Dtest=SearchControllerTest,SearchDisabledControllerTest,DocumentSourceControllerTest,TelemetryPrivacyTest test` renders all controlled feedback through the actual templates without Docker or credentials. The tests require one service call per explicit submission, retained safe state, no result object on failure, safe retry-hint rendering and clean logs. A second explicit submission can recover without stale quota feedback. Full `./mvnw verify` remains the completion gate; these presentation checks do not measure semantic quality.

## Source passage links

A result's **Open source passage** link opens the document's reading view at the passage's line range, highlighted. The search page shows the exact bounded excerpt, escaped filename, line range and physical PDF page if present.

The source must belong to a visible extracted document, its current extraction and a complete active index with supported passage/model metadata and every expected passage/vector. A complete active index remains accessible while its desired replacement is staged. Deleted/physically removed documents, changed extraction sources, inactive/staged/replaced generations, incomplete indexes, unknown IDs and wrong document/passage pairs return HTTP 404 with the same content-free unavailable message. Malformed IDs return safe HTTP 400; read failures return safe HTTP 503 without an excerpt or private error.

Source access makes no inference request and writes no jobs. Saved eligible links also work with embeddings disabled, while the document feature remains enabled. The operation uses an independent read-only READ COMMITTED transaction and five-second transaction/query limits, so it cannot reuse an older snapshot from a caller's transaction. These checks observe changes committed before the statement snapshot; later deletion cannot recall content already delivered. Responses use `Cache-Control: no-store` and `Referrer-Policy: no-referrer`, including errors. Default logs/metrics/traces retain safe outcomes and the fixed route pattern, not filenames, passage text or raw URL IDs.

To check manually, open a search match and verify its excerpt and locations. Copy that source URL, delete a disposable test document through the library UI, and reopen the URL: expect HTTP 404 and no old filename/text. Refreshing the source page performs a new visibility read without using the provider. Automated tests additionally cover replaced generations and changes during an existing database transaction.

Run `./mvnw -Dtest=DocumentSourceControllerTest,DocumentInspectionServiceTest,SearchControllerTest,DocumentDetailControllerTest,TelemetryPrivacyTest,SecondBrainApplicationTest,HealthEndpointsTest test` for MVC/source-value/privacy checks without live credentials. With Docker available, run `./mvnw -Dit.test=DocumentRepositoryIT,SearchWorkflowIT verify` for real eligibility filtering, snapshot isolation and normal processing/restart/deletion composition, then the full `./mvnw verify`. The application/health smoke tests explicitly ignore local `.env` imports and disable embeddings so real provider setup cannot affect them. No live model is used by these checks.

## Document summaries

Summaries are **off by default** because each one is a chat request against the shared Workers Free allowance. Enable them with `SECONDBRAIN_SUMMARIES_ENABLED=true` (requires embeddings and questions) and restart.

After an index is published, a background stage (`IndexPublished` → `summaries.index-published.v1`) picks the document's five most typical passages, those closest to the mean of its stored vectors, as many as fit the 8,000-byte chat input budget. It then sends **one** chat request, asking for at most five short sentences in the language the document is written in; citations follow the answer rules (only supplied passages, repeats merged). Long documents are summarized from these representative passages rather than in several rounds, so cost stays one request per index generation. The reply goes through the same rules as answers: it may cite only the supplied passages, each once, and only valid `[n]` markers are kept. A summary is stored only if the document is still visible and the generation it was built from is still active, so stale or deleted work never publishes one. Reindexing replaces it and deletion removes it (`document_summaries`, migration V16).

The document page shows the summary with numbered, linked source passages, and a **Summarize now** / **Regenerate summary** button for ready documents. The button only queues a `SummaryRequested` event; the background worker makes the request. Quota exhaustion or a provider outage retries this stage with backoff and never affects indexing or search. Documents indexed before summaries were enabled get a summary only when you press the button. `secondbrain.summaries.generated{outcome=stored|insufficient|skipped|failed}` counts results without any text.

Check with `./mvnw -Dtest=SummaryGeneratorTest,SummaryPageTest test` and `./mvnw -Dit.test=SummaryWorkflowIT verify`.

## Scanned PDFs (text recognition)

A PDF without selectable text, such as a scanned book, is read with **Tesseract**, a free text-recognition program that runs on this computer; page images and recognised text never leave it. Install it once, including the language data:

```sh
brew install tesseract tesseract-lang
```

Then upload the scan as usual. When normal PDF extraction finds no text, the extraction stage renders each page as a greyscale image (300 dpi, capped at 6,000 px per side), runs `tesseract <page.png> stdout -l deu+eng` in a private temporary directory (no shell, fixed arguments) and saves the text of each page in `document_ocr_pages` (migration V22) before moving to the next page. Each saved page counts as durable progress for the event delivery, so a long book continues where it stopped after a 2-minute attempt limit, a retry or a restart, and a deleted or reprocessed document stops at the next page. While pages are being read, the document page shows **Reading the scan: Recognising text: page N of M**. When all pages are done the text is stored with its page numbers like any PDF, and search, questions, folders and the reading view work as usual; the saved page rows are then removed. The **Original** view still shows the scan.

Expect roughly 1–3 seconds per page. Recognition quality depends on the scan: around 300 dpi, straight pages and clear print work best; pictures and handwriting are not recognised.

| Setting                         | Environment variable        | Default                                              |
| ------------------------------- | --------------------------- | ---------------------------------------------------- |
| `secondbrain.ocr.enabled`       | `SECONDBRAIN_OCR_ENABLED`   | `true`                                               |
| `secondbrain.ocr.command`       | `SECONDBRAIN_OCR_COMMAND`   | `tesseract` (or a full path)                         |
| `secondbrain.ocr.languages`     | `SECONDBRAIN_OCR_LANGUAGES` | `deu+eng` (Tesseract language codes joined with `+`) |
| `secondbrain.ocr.dpi`           |                             | `300` (100–600)                                      |
| `secondbrain.ocr.page-timeout`  |                             | `90s` per page (5s–10m)                              |
| `secondbrain.ocr.maximum-pages` |                             | `1000`                                               |

If Tesseract cannot read one page while the program and languages work (checked once with `tesseract --list-langs`), that page is left empty and recognition continues. If Tesseract or a language is missing, the document fails with "This PDF is a scan and needs text recognition. Install Tesseract …, then select Retry processing." After installing, use **Retry processing** on the document. A page that times out is retried with backoff; pages already read are not read again. With text recognition turned off, a scan fails with "no selectable text". The PDF page limit for text extraction is 1,000 pages.

Check with `./mvnw -Dtest=TesseractOcrEngineTest test` and `./mvnw -Dit.test=ScannedPdfIT verify` (fake engine). The real program is checked by `TesseractLiveIT`, which runs with `-Docr.tesseract=true` (CI installs Tesseract and sets it); locally run `./mvnw -Dit.test=TesseractLiveIT -Docr.tesseract=true verify` after installing it.

## Folder sync

Set `SECONDBRAIN_FOLDER_SYNC_DIRECTORY` to one local folder, for example a notes vault, and restart. Every `secondbrain.folder-sync.scan-interval` (default 60 seconds), SecondBrain scans it and imports supported files through the normal upload path, so every file gets the same validation and size limit.

- **Skipped:** hidden files and folders (names starting with `.`, such as `.obsidian` or `.git`), symbolic links (never followed, so nothing outside the folder is read), unsupported types, and anything deeper than 16 levels.
- **Bounded:** at most `max-imports-per-scan` (50) imports and `max-files-per-scan` (10,000) files per scan; only one scan runs at a time. State lives in `folder_files` (migration V19), so restarts never import a file twice.
- **Unchanged files** (same SHA-256) are not uploaded or embedded again.
- **Changed files** are imported as a new document. The previous document stays searchable until the new one is **Ready**, then the next scan deletes it. This replaces the document rather than adding a generation to it, because the pipeline does not replace an original's bytes in place.
- **Deleted in the app:** a synced document you delete is not brought back unless the file changes.
- **Removed from disk:** the document is kept by default. With `secondbrain.folder-sync.remove-missing=true`, it is deleted, but only after a complete scan.

Relative paths are stored privately and never logged; logs show only fixed codes such as `FOLDER_UNAVAILABLE`. The library page shows how many files are imported, the last scan time and any problem. Check with `./mvnw -Dit.test=FolderSyncIT verify`.

## Importing a web page

Under **Add a document**, **Import a web page** takes one public `http://` or `https://` address. SecondBrain fetches it once and stores it through the normal upload path as HTML, Markdown or text, with the same size limit and extraction rules. The source URL and fetch time are recorded (`document_sources`, migration V20) in the same transaction as the document, so an import keeps both or neither, and shown on the document page. The text encoding comes from the `Content-Type` header; without one, an HTML page's own `<meta charset>` (or `http-equiv`) declaration in its first 1,024 bytes is used, and unlabeled bytes that are not valid UTF-8 are read as windows-1252, as browsers do. Everything is stored as UTF-8.

The fetch is built to avoid server-side request forgery:

- The host is resolved once. If **any** resolved address is loopback, private (10/8, 172.16/12, 192.168/16), link-local (including the 169.254.169.254 cloud metadata address), carrier-grade NAT, multicast, unspecified, IPv6 unique-local, or an IPv4-mapped form of these, the import is refused.
- The connection goes to that checked address, so a DNS answer that changes later (DNS rebinding) cannot redirect it. HTTPS still verifies the certificate for the host name.
- Redirects are followed by hand, at most 3, and every hop is checked again.
- Limits: 5-second connect and 20-second total time, 16 KiB of headers, the upload size limit for the body, and only `text/html`, `application/xhtml+xml`, `text/plain` or `text/markdown`. Other declared character sets are converted to UTF-8.
- No cookies, credentials or compression are sent. Page text is reference data like any upload.

Errors are fixed messages that never repeat the URL, and the URL is not logged. Check with `./mvnw -Dtest=AddressGuardTest,PageFetcherTest,WebPageImportServiceTest test` and `./mvnw -Dit.test=WebImportIT verify`.

## Retrieval telemetry

The enabled search service uses the shared local registries and optional trace export. Inspect these after an API search:

| Metric                        | Meaning                                                           | Labels                                  |
| ----------------------------- | ----------------------------------------------------------------- | --------------------------------------- |
| `secondbrain.search.requests` | Completed search operations, including failures and empty scopes  | Fixed `outcome`                         |
| `secondbrain.search.duration` | Whole operation through final visibility validation, in seconds   | Fixed `outcome`; framework `error=none` |
| `secondbrain.search.results`  | Distribution of final visible match counts for completed searches | None; unit `passages`                   |

Outcomes are `success`, `no_results`, `empty_scope` (an explicit empty selection, or a selection that names no visible document), `no_compatible_index`, `database_unavailable`, `incompatible_model`, `invalid_embedding`, `provider_unavailable`, `rate_limited`, `quota_exhausted`, `timed_out`, `interrupted`, `rejected`, and fallback `unavailable`. `rejected` covers a caller attempting an I/O search inside its transaction. Input validation occurs when constructing `SearchQuery`; failures before calling the service are outside these metrics. Use outcome for errors: no private exception is attached to the observation, so the timer's framework error tag stays `none`.

The result summary records only final returned counts from 0 through 20. Completed empty selections/no-matches contribute zero; failed requests contribute no sample. It therefore does not interpret a provider/database outage as absent evidence. Counters/timers/summary reset per process and are best effort. Metrics, observations, and safe logging fail independently without changing a successful result or an original error.

The `search.retrieval` observation inherits an active caller/request trace without replacing its scope. Provider request observations retain that caller context too; this layer does not open an extra scope around them. A direct API call without a parent can create a standalone span. Safe logs use `operation=search_retrieval`, fixed outcome, and bounded result count on completion, plus any existing caller correlation context. No query, filename, excerpt, vector, selection IDs, raw exception, or result IDs become metric labels or telemetry payloads. The exporter retains the fixed span name/outcome and drops unknown fields/events.

```sh
curl http://127.0.0.1:8080/actuator/metrics/secondbrain.search.requests
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.search.duration?tag=outcome:success'
curl http://127.0.0.1:8080/actuator/metrics/secondbrain.search.results
```

Request counters and the result summary are registered at startup with embeddings enabled; a duration series appears after an observed call. Reading metrics makes no provider request. Startup, opening the search form and browsing picker pages do not execute a search; submitting a valid Search request does. `SearchTelemetryEndpointTest` exercises the actual Actuator responses without a listener, database, or live model.

## Embedding request telemetry

The enabled Cloudflare adapter records each attempted request after local input validation. Invalid input or an already-interrupted caller rejected before transport is not counted as a provider request. An attempt includes receiving and validating the response; it is independent of saving vectors or acknowledging a delivery. A repeated request after a crash counts again.

| Metric                                   | Meaning                                                                 | Labels                                  |
| ---------------------------------------- | ----------------------------------------------------------------------- | --------------------------------------- |
| `secondbrain.embedding.requests`         | Completed application request attempts                                  | Fixed `outcome`                         |
| `secondbrain.embedding.request.duration` | Request/response-validation duration in seconds                         | Fixed `outcome`; framework `error=none` |
| `secondbrain.embedding.tokens`           | Sum of accepted, provider-reported input tokens on successful responses | None                                    |
| `secondbrain.embedding.usage.reports`    | Successful responses with accepted usage metadata                       | None                                    |

Outcomes are `success`, `access_denied`, `model_unavailable`, `invalid_input`, `invalid_response`, `rate_limited`, `quota_exhausted`, `unavailable`, `timed_out`, and `interrupted`. A provider-side invalid-input response is counted; local validation rejection is not. Optional `usage.prompt_tokens` must be an integer between zero and 1,000,000; missing/invalid usage is ignored without rejecting otherwise valid vectors. A response can therefore succeed while leaving both usage counters unchanged. Zero reported tokens still increments the reports counter. These process-local totals are not remaining account allowance, billing totals, or a durable ledger; they reset with the application. Token metadata on failed/invalid responses is not counted.

The child observation is named `embedding.request` and inherits the current delivery/request trace without changing its scope. Logs contain fixed operation/outcome fields plus the existing safe correlation context. Inputs, credentials/account IDs, endpoint URLs, vectors, provider messages, retry timestamps, and raw exceptions do not enter these telemetry fields. Export sanitization retains the fixed operation/outcome and strips private fields/events; export remains optional. Broken counters, observation handlers, or logging backends cannot change inference results or retry classification. Standalone clients built with the original constructor use disabled telemetry; application wiring supplies the shared registries.

After an explicitly enabled request, inspect the local metrics:

```sh
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.embedding.requests'
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.embedding.request.duration?tag=outcome:success'
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.embedding.tokens'
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.embedding.usage.reports'
```

Request counters exist at zero when the adapter is wired; the duration timer appears after an observed request. Deterministic checks need no provider account:

```sh
./mvnw -Dtest=EmbeddingTelemetryTest,EmbeddingTelemetryEndpointTest,CloudflareEmbeddingProviderTest,TelemetryPrivacyTest test
./mvnw -Dit.test=CloudflareEmbeddingHttpIT,DocumentEmbeddingDeliveryIT,DurableEventsIT verify
```

## Explicit live embedding smoke check

This check is separate from routine tests and is not run automatically. Use it only after confirming the account is on Workers Free and the selected BGE-M3 model is free-plan eligible. Keep application embeddings/polling disabled during the check to prevent retained documents from being sent. The account ID/token must already be provided securely in this shell; Spring's imported `.env` does not export shell variables. Do not paste credentials into issue descriptions or verification reports.

Budget: run once, one request, one fixed non-sensitive input, no retries, two-second connect timeout, thirty-second overall timeout, and a 1 MiB response limit. The fixed short text bounds embedding input; the embeddings protocol has no chat-style output-token setting. This uses the documented [Cloudflare compatible endpoint](https://developers.cloudflare.com/workers-ai/configuration/open-ai-compatibility/). It does not test retrieval quality or produce application metrics because it bypasses the application adapter.

```sh
printf 'Authorization: Bearer %s\n' "$CLOUDFLARE_API_TOKEN" | curl \
  --silent --show-error --fail-with-body --retry 0 \
  --connect-timeout 2 --max-time 30 --max-filesize 1048576 \
  --request POST \
  --header @- --header 'Content-Type: application/json' \
  --data '{"model":"@cf/baai/bge-m3","input":["Synthetic SecondBrain embedding check."],"encoding_format":"float"}' \
  --output /tmp/secondbrain-embedding-smoke.json \
  "https://api.cloudflare.com/client/v4/accounts/${CLOUDFLARE_ACCOUNT_ID}/ai/v1/embeddings"
```

Inspect the saved synthetic response locally: require one result with input index zero, exactly 1024 finite components with a nonzero vector norm, and matching model metadata if present. Record date, model/dimensions, success/failure, elapsed time, and reported token usage if present; unknown usage stays unknown. Record remaining allowance only if independently available from the account. Stop on authentication/quota/model failure; no retry, upgrade, model fallback, or real-document experiment is authorized by this check. Live compatibility and quality evidence remain pending until a run is explicitly performed and reviewed.

## Deleted-document cleanup

GET `/documents/cleanup` shows outstanding removal requests, oldest first, with up to 50 per page. Follow **Inspect cleanup and retry failures** from the library's cleanup notice, or open that URL directly. Each entry shows its request time, age in seconds, lifetime attempts, and queued/running/failed/paused state. No deleted filenames, source content, storage paths, or raw error messages are displayed. Successful physical removal removes the entry; **Refresh cleanup status** rereads saved state without submitting work. The page uses `no-store` and `no-referrer` response headers.

After checking storage permissions and database availability, use **Retry cleanup** on eligible failed work. This requeues the same delivery with a fresh bounded automatic-attempt cycle and retains the original event, lifetime attempt history and correlation/causation context. A separate audit row records the retry request's correlation ID. It never clears the deletion marker or creates a new document/index. Polling and the compatible deletion handler must be enabled; paused, unsupported, stale, already queued or completed selections cannot be retried. Duplicate or concurrent submissions accept only one observed cycle; stale selections return HTTP 409. POST `/documents/cleanup/{id}/retry` accepts one canonical `deliveryId` UUID and one non-negative integer `cycle`, as supplied by the page, and returns 303 to the cleanup page on success. Do not edit database delivery state to recover work.

Select **Delete** beside a document’s status in **Your documents**, or open its detail page and select **Delete document**, then review the confirmation page. **Cancel** returns without changes. Confirming submits a POST request, hides the document immediately, commits a durable cleanup request, and redirects to the library with one-time feedback. Refreshing the library does not resubmit deletion; repeated submissions safely report that the document is already absent. The `documents.delete.v1` worker removes its generated original file outside a database transaction, then removes document metadata, all extracted-text versions, all index generations, passages, vectors, and obsolete processing payloads/deliveries in the lease-checked acknowledgment transaction. Both published indexes and staged replacements belong to the document and are removed through database ownership cascades. Small event keys remain to prevent duplicate publication. Index-generation numbers are independent of extraction/deletion versions; cleanup identifies obsolete processing state by document ownership. A missing original is success; a storage or database failure retains recoverable work and uses the configured event retry budget. Exhausted attempts remain failed and hidden.

| Setting                                            | Default | Purpose                                                               |
| -------------------------------------------------- | ------- | --------------------------------------------------------------------- |
| `secondbrain.documents.deletion.enabled`           | `true`  | Register the durable cleanup handler                                  |
| `secondbrain.documents.deletion.reconcile-enabled` | `true`  | Schedule retained requests that predate the handler                   |
| `secondbrain.documents.reconcile-interval`         | `30s`   | Pause between extraction, deletion and indexing reconciliation passes |
| `secondbrain.documents.reconcile-initial-delay`    | `1s`    | First reconciliation pass after startup                               |

Reconciliation runs every second in batches of up to 100. It does not duplicate deliveries or reset failed attempts. Disabling the handler still permits deletion requests and preserves their events. `secondbrain.events.polling-enabled=false` pauses execution; `secondbrain.documents.cleanup.enabled` controls the separate abandoned-file scanner. GET `/documents/{id}/delete` displays confirmation without changing state; POST to that URL requests deletion and returns `303 See Other` to `/`. Malformed IDs return 400, unavailable confirmation targets return 404, and database/transaction failures return fixed 503 text without a success message.

Restarting the application with normal settings resumes pending deletion requests automatically; exhausted failed work requires explicit **Retry cleanup** after its cause is resolved. Use the document UUID with the [database inspection](#database-inspection) connection: successful cleanup leaves no matching rows in `documents`, `document_extractions`, `document_text_lines`, `document_index_versions`, `document_passages`, or `document_embeddings`, and its `documents.delete.v1` delivery is `COMPLETED` (or `SKIPPED` for already absent work). The generated `.original` file is removed; source files selected for upload remain untouched. Generic event-delivery logs, attempt metrics, and backlog metrics cover cleanup using persisted correlation IDs. The `secondbrain.document.cleanup.deleted` counter belongs to the abandoned-file scanner and does not count this durable handler.

Completed event payloads, attempt history and retry audits expire together under the bounded retention policy (30 days by default, up to 100 events per hourly batch). Pending/running/failed deliveries and unconsumed events remain recoverable. Compact content-free event keys remain after payload retention and physical document removal, so replaying an old request cannot recreate content. An outstanding deletion marker keeps the document hidden until finalization commits, even when its original is already missing after a rolled-back database stage.

The abandoned-file scanner is separate: it inspects at most the configured batch size per run, continues its directory cursor, observes the grace period, and retains originals owned by documents (including tombstones). It checks active-upload protection before checking database ownership, ignores unknown names/directories/symlinks, and retains files if ownership cannot be verified. Scanner failures close the cursor and retry on the next scheduled run. No manual cleanup helper or second job queue is required.

For a normal manual check, upload a disposable file, save its detail/source URLs, delete it, and confirm those URLs return 404 and the library stops listing it. Open `/documents/cleanup`; healthy cleanup may complete before the page opens. Restart and confirm the document stays absent. Failure, exhaustion, retry, retention and active-upload races are exercised against isolated files and PostgreSQL by `DocumentDeletionDeliveryIT`, `DocumentDeletionIT`, `OriginalFileReconciliationIT`, and `DurableEventsIT`; avoid deliberately damaging your actual library to simulate failures. `SearchWorkflowIT`, `QuestionAnswerIT`, and `QuestionHttpIT` cover exclusion and in-flight retrieval/generation/source races with deterministic providers.

Run `./mvnw -Dit.test=DocumentDeletionIT,DocumentDeletionDeliveryIT verify` for isolated PostgreSQL cleanup, missing-file recovery, retry, and deletion-request checks, including competing delivery claims, active and staged index cleanup, original-removal failure/retry, lease-expiry rollback/restart, retained-key replay, and late extraction/embedding/publication work after deletion. These checks use temporary originals, synthetic vectors, and a container database; they do not call the hosted provider. The full gate remains `./mvnw verify`.

## Uploading documents over HTTP

With the application running, submit one existing supported file using the `file` field:

```sh
curl -i -F 'file=@notes.txt' http://127.0.0.1:8080/documents
```

Accepted HTTP extensions are `.txt`, `.md`, `.markdown`, and `.pdf`, case-insensitively. Filename metadata is limited to 1024 UTF-8 bytes and cannot contain null characters. The file's bytes are stored unchanged; acceptance does not decode text. Each accepted upload gets a generated document ID and private storage key, even when its contents match an earlier upload.

For a PDF, use an existing file, for example `curl -i -F 'file=@notes.pdf' http://127.0.0.1:8080/documents` from the directory containing `notes.pdf`. Follow the returned document ID to `/documents/{documentId}` for extracted text and page references or a safe processing-failure message. See [PDF support and limits](#pdf-support-and-limits) for accepted content, budgets, and recovery behavior.

A successful response is HTTP `202 Accepted`, with an `X-Correlation-ID` header and JSON shaped as:

```json
{ "documentId": "00000000-0000-4000-8000-000000000001", "state": "QUEUED" }
```

The ID above is illustrative; each upload returns its own ID. Metadata and its durable `DocumentAccepted` event commit together before the response. Only the ID and queued state are returned; the original path and checksum are internal. Open `/documents/{documentId}` to follow extraction and read the result. The browser form uses `/documents/upload` and redirects to the page with feedback; `/documents` continues to return JSON with the status codes below.

Missing, repeated, empty, unsupported, or invalid file input returns HTTP `400` with a fixed `code` and `message`. A file or total request exceeding the configured bounds returns HTTP `413`; malformed multipart requests return `400`, and a non-multipart content type returns `415`. Storage/database failures return `503` with a fixed message. Error responses omit filenames, contents, and internal exception details.

To check unsupported-extension rejection despite the browser's file-picker filter, submit the existing TXT bytes with an unsupported extension:

```sh
curl -i -F 'file=@notes.txt;filename=notes.exe' http://127.0.0.1:8080/documents
```

Expected: HTTP `400` with code `UNSUPPORTED_TYPE` and message `Supported formats are PDF, Word (.docx), HTML, Markdown and UTF-8 text files such as .txt, .csv and .json.`

To associate acceptance with a known request, supply a canonical UUID in `X-Correlation-ID`; otherwise the application generates one. The accepted ID is returned in the response header and persisted in the durable event. Disabling durable events with `secondbrain.events.enabled=false` also disables the upload endpoint; disabling only worker polling still permits uploads to be durably queued.

## Database inspection

Flyway applies pending migrations on startup. V1 enables pgvector, V2 creates the durable event tables, V3 creates document metadata, V4 creates versioned extraction/numbered-text-line tables, and V5 records fixed extraction failure reasons. V6 adds deletion markers, V7 adds optional physical page numbers to stored lines, and V8 permits PDF metadata and failure codes. V9 adds index-generation metadata tied to an extracted-text version, plus an optional desired-version pointer; existing documents start with no selected index. V10 adds private staged passages with stable IDs/source ranges and binds their count/splitter configuration to each index generation. V11 adds private `vector(1024)` embedding rows, composite passage/model ownership, and per-index model binding; it does not generate vectors or activate indexes. V12 adds the optional same-document active-index pointer; existing generations remain staged. V13 separates lifetime and per-cycle delivery attempt counts and records explicit manual retry requests. Applied versions are recorded in `flyway_schema_history`; subsequent startups validate history and apply only pending migrations.

`document_extractions` identifies text by document UUID and processing version; `document_text_lines` stores its text once, with one-based line numbers and preserved empty lines. Its `page_number` is a positive physical page for PDFs and SQL NULL for TXT/Markdown. The durable extraction handler writes these tables and publishes `TextExtracted` together with delivery acknowledgment. Upload HTTP responses still return immediately with `QUEUED`; extraction completes asynchronously.

Open a database shell using the configured user and database:

```sh
docker compose exec postgres sh -c 'exec psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
```

Then run:

```sql
SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;
SELECT extversion FROM pg_extension WHERE extname = 'vector';
```

After an upload, inspect its current stored extraction state and event correlation without selecting private names or text:

```sql
SELECT d.document_id, d.storage_key, d.original_size_bytes, d.content_sha256,
       d.extraction_state, k.event_type, e.correlation_id
FROM documents d
JOIN event_keys k ON k.document_id = d.document_id
JOIN domain_events e ON e.event_id = k.event_id
WHERE k.event_type = 'DocumentAccepted';
```

Each original is stored as `<storage_key>.original` in the configured private directory. Use `\q` to exit the database shell. To compare one with its source on macOS/Linux, replace the illustrative UUID and source path below (also adjust the storage directory if configured):

```sh
cmp notes.txt ./data/documents/00000000-0000-4000-8000-000000000001.original
```

`cmp` exits successfully with no output when the files match. After restart, the migration history and accepted document/event records should be unchanged.

## Health checks

With the application running, inspect its local health endpoints:

```sh
curl -i http://127.0.0.1:8080/actuator/health
curl -i http://127.0.0.1:8080/actuator/health/liveness
curl -i http://127.0.0.1:8080/actuator/health/readiness
```

Liveness reports Spring's application viability state independently of PostgreSQL, original-file storage, and background work. Readiness combines Spring's readiness state, database connectivity, an operational event-worker scheduler/executor, and usable original-file storage. Deliberately disabling events or polling removes the worker requirement. Disabling events also disables uploads and removes the original-storage requirement; disabling only polling or abandoned-file cleanup does not remove it. A failed delivery or unavailable telemetry backend does not make the application unready. After successful startup with healthy dependencies, both probes return HTTP 200 and `{"status":"UP"}`. Losing database connectivity, a required worker, or usable original storage makes readiness return HTTP 503 and `{"status":"DOWN"}` while liveness can remain UP. A failed startup may leave no HTTP server to answer these requests.

The `originalStorage` contributor uses the configured private document directory. It creates that directory with the usual permission checks when needed, checks directory access, then writes, forces, and reads one temporary byte. The probe file is removed on close; uploaded originals are not opened or changed. Readiness recovers on the next successful check once storage is restored. Probe errors have no path or exception details, even if health details are explicitly enabled.

After restarting the application, check the readiness URL above. To exercise storage failure and recovery without changing the real library or stopping PostgreSQL:

```sh
./mvnw -Dtest=OriginalStorageReadinessTest,OriginalStorageHealthIndicatorTest test
```

These tests use a temporary directory and verify HTTP 503/DOWN on storage failure, HTTP 200/UP after recovery, unchanged liveness, and private error handling.

The overall health response also lists the `liveness` and `readiness` groups. Responses hide component details and error messages. Management endpoints use the application's loopback listener; only health and metrics are exposed, with Actuator discovery and JMX exposure disabled. Environment, configuration, and heap-dump endpoints are not exposed. No model APIs or external telemetry services are called by these checks.

## Local metrics

Actuator exposes Micrometer's built-in measurements through a read-only endpoint. With the application running:

```sh
curl http://127.0.0.1:8080/actuator/metrics
curl http://127.0.0.1:8080/actuator/metrics/process.uptime
curl http://127.0.0.1:8080/actuator/metrics/jvm.memory.used
```

The first request lists available metric names. Uptime is measured in seconds and JVM memory in bytes. To observe library requests, visit the page and inspect its request timer:

```sh
curl -o /dev/null -s http://127.0.0.1:8080/library
curl 'http://127.0.0.1:8080/actuator/metrics/http.server.requests?tag=uri:/library&tag=method:GET'
```

The timer reports a request count plus total and maximum request duration in seconds. It appears after a request completes; filtering on a route with no recorded requests returns HTTP 404. HTTP metric tags include bounded method/route/status/outcome categories and `none`/`failure` error categories. Unrecognized methods/routes become `OTHER`; query values and IDs are omitted. Database connection-pool metrics are also available when the datasource is active.

Metrics use a local in-memory registry with no external exporter or dashboard. Counts and timers reset on application restart; measurements aggregate across matching tags unless filtered. The event infrastructure also exposes:

| Meter                                 | Unit    | Meaning / labels                                                                     |
| ------------------------------------- | ------- | ------------------------------------------------------------------------------------ |
| `secondbrain.event.delivery.attempts` | count   | Committed attempt results; `outcome=completed,skipped,retry,failed`                  |
| `secondbrain.event.delivery.duration` | seconds | Time from the attempt's persisted start to its committed result; same outcome labels |
| `secondbrain.event.backlog`           | count   | Database projection; `state=ready,delayed,retrying,running,failed`                   |
| `secondbrain.event.backlog.oldest`    | seconds | Age of the oldest claimable delivery                                                 |
| `secondbrain.event.backlog.available` | 0 or 1  | Whether the most recent backlog read succeeded                                       |
| `secondbrain.event.workers.active`    | count   | In-flight worker tasks, including canceled work that has not exited                  |

`ready` includes due pending deliveries and expired leases awaiting recovery. `delayed` is pending work scheduled for the future; `running` counts unexpired leases; `failed` counts terminal deliveries. `retrying` counts pending work with earlier attempts and overlaps ready/delayed. Oldest age starts at eligibility, or at lease expiry for recoverable work. Backlog gauges share one bounded database read per five seconds, reload after restart, and return `NaN` with availability 0 if that read fails.

```sh
curl http://127.0.0.1:8080/actuator/metrics/secondbrain.event.backlog
curl http://127.0.0.1:8080/actuator/metrics/secondbrain.event.backlog.oldest
curl http://127.0.0.1:8080/actuator/metrics/secondbrain.event.delivery.attempts
```

Attempt meters update after the database commits and do not count a rejected stale acknowledgment twice. They are best-effort runtime telemetry: a process crash immediately after commit can lose an increment. Database delivery/attempt records remain authoritative; counters are not a durable accounting ledger.

Reading the filtered request timer does not increase the count for `GET /library`. Request the library page again, then inspect the timer to observe the increase.

### Upload, deletion request, and cleanup measurements

| Meter                                             | Unit      | Labels / meaning                                                                                 |
| ------------------------------------------------- | --------- | ------------------------------------------------------------------------------------------------ |
| `secondbrain.document.uploads`                    | count     | `outcome=accepted,rejected,unavailable`                                                          |
| `secondbrain.document.upload.duration`            | seconds   | Acceptance-operation duration; same outcomes, plus fixed `error=none`                            |
| `secondbrain.document.cleanup.batches`            | count     | `outcome=completed,failed`                                                                       |
| `secondbrain.document.cleanup.duration`           | seconds   | Cleanup-batch duration; same outcomes, plus fixed `error=none`                                   |
| `secondbrain.document.cleanup.deleted`            | count     | Originals actually deleted; no labels                                                            |
| `secondbrain.document.deletions`                  | count     | Deletion requests; `outcome=requested,unchanged,unavailable`                                     |
| `secondbrain.document.deletion.duration`          | seconds   | Deletion-request duration through transaction completion; same outcomes, plus fixed `error=none` |
| `secondbrain.document.deletion.retries`           | count     | Explicit cleanup recovery; `outcome=requested,unchanged,unavailable`                             |
| `secondbrain.document.cleanup.retry.duration`     | seconds   | Cleanup-retry request duration; same fixed outcomes                                              |
| `secondbrain.document.deletion.backlog`           | documents | `state=pending,failed`; outstanding cleanup requests, split into disjoint states                 |
| `secondbrain.document.deletion.backlog.oldest`    | seconds   | Age since the oldest outstanding deletion request, including failures                            |
| `secondbrain.document.deletion.backlog.available` | 0 or 1    | Whether the most recent cleanup backlog query succeeded                                          |

Deletion-request measurements cover calls to the internal deletion service. `requested` means a new deletion marker and event committed; `unchanged` means the document was absent or already marked deleted. Rollback or transaction failure records `unavailable`. These outcomes do not mean original files or text have been physically removed. Logs use `operation=document_deletion` and a UUID correlation ID. The isolated PostgreSQL checks run with `./mvnw -Dit.test=DocumentDeletionIT verify`; the browser confirmation action uses the same measured service.

Cleanup backlog gauges share one five-second-cached query with a five-second SQL timeout. Pending includes hidden documents waiting for a delivery, execution, or retry, including requests made while the handler was disabled; failed includes current terminal cleanup failures. Active documents and obsolete delivery versions are excluded. Physical cleanup removes the document row and clears its contribution. Counts are zero and age is zero when nothing remains. A failed database read yields `NaN` counts/age and availability 0; it never invents an empty backlog. No document IDs, names, or paths are metric labels.

```sh
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.document.deletion.backlog?tag=state:pending'
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.document.deletion.backlog?tag=state:failed'
curl http://127.0.0.1:8080/actuator/metrics/secondbrain.document.deletion.backlog.oldest
```

Upload measurements cover attempts that reach DocumentAcceptanceService, including domain validation, original storage, transaction completion, and failure compensation. `accepted` increments after the metadata/event transaction returns successfully. `rejected` means application upload validation rejected the input; `unavailable` covers storage, database/transaction, and unexpected acceptance failures. Multipart parsing, missing/repeated file parts, and failures opening the HTTP input stream can occur before the service and are excluded from these application counters; the existing HTTP metrics still measure their requests. Both browser and JSON uploads use the same acceptance measurements.

Cleanup batch measurements cover scheduled executions. The deletion counter updates after each successful deletion, including deletions made before a later entry fails. A repeated scan of already-missing files does not increase it. Batch completion/failure and inspected/deleted/busy counts remain available in the safe `original_cleanup` logs. Upload completion logs use `operation=document_upload`, a fixed outcome, and the UUID correlation ID. Filenames, file contents, paths, and raw exceptions are never passed to document telemetry. Correlation IDs appear only in logs/traces, never as metric labels.

Micrometer observations supply the duration timers and correlated spans; they also expose `.duration.active` long-task timers while operations are active. Timers appear after the first matching operation completes, so an unrecorded timer/outcome can return 404. Counters start at zero and reset on restart. Metrics and observations are best effort, not a durable accounting ledger, and instrumentation failures cannot change application results. Raw application exceptions are intentionally not attached to observations, so inspect `outcome`, rather than the fixed `error=none` timer tag, to distinguish success from failure. Trace export remains optional and uses the existing sanitizer.

To check this manually, restart the application, then use a second terminal. The successful request below creates one queued test document:

```sh
printf 'SecondBrain metrics check.\n' > /tmp/secondbrain-metrics.txt
curl -i -F 'file=@/tmp/secondbrain-metrics.txt' http://127.0.0.1:8080/documents
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.document.uploads?tag=outcome:accepted'
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.document.upload.duration?tag=outcome:accepted'
```

Expect HTTP 202/QUEUED for the upload. On a fresh process with no other uploads, the accepted counter and timer `COUNT` are 1; the timer also reports total/max time in seconds. Now send the same bytes with an unsupported extension:

```sh
curl -i -F 'file=@/tmp/secondbrain-metrics.txt;filename=notes.pdf' http://127.0.0.1:8080/documents
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.document.uploads?tag=outcome:rejected'
```

Expect HTTP 400/UNSUPPORTED_TYPE and rejected count 1. The accepted count stays unchanged. After the first `original_cleanup` log (one minute after startup by default), inspect the completed-batch counter, its timing, and deleted-file count:

```sh
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.document.cleanup.batches?tag=outcome:completed'
curl 'http://127.0.0.1:8080/actuator/metrics/secondbrain.document.cleanup.duration?tag=outcome:completed'
curl http://127.0.0.1:8080/actuator/metrics/secondbrain.document.cleanup.deleted
```

Completed batches should increase as cleanup runs; deleted count can correctly remain zero when there are no old unowned originals. The focused tests exercise deletion, later-batch failure, unavailable uploads, and telemetry failures using isolated fixtures:

```sh
./mvnw -Dtest=DocumentTelemetryTest,DocumentTelemetryEndpointTest test
```

Run `./mvnw verify` for the full database-backed verification gate.

## Console logs

Application logs are written as one JSON object per entry using Spring Boot's built-in Logstash format. Restart the application with `./mvnw spring-boot:run` and inspect the startup messages: each has `@timestamp`, `level`, `logger_name`, `thread_name`, and `message` fields. Structured key/value fields supplied by a logger are included as additional JSON fields.

Logs stay on the console; no Logstash server or log file is configured. Maven's `[INFO]` build output and JVM warnings keep their own format. HTTP and event-worker summaries use separate JSON fields; tracing adds `traceId`/`spanId` while a span is in scope. Formatting preserves message contents; application logs must use safe messages and metadata.

### Local request checks

`LocalRequestFilter` applies to every route, including health and metrics. A request whose `Host` is not `127.0.0.1`, `localhost` or `[::1]` receives `403`, which stops a rebound attacker domain from reading the library. A request other than `GET`/`HEAD` also receives `403` when the browser's `Sec-Fetch-Site` is not `same-origin`/`none`; this covers other websites and other local ports. `Sec-Fetch-Site` decides whenever it is present, because pages sent with `Referrer-Policy: no-referrer` (search, questions, sources, cleanup) make browsers send `Origin: null` even for their own forms. Only when it is absent must `Origin` match the address the request was sent to. The response is fixed text and the log records only `outcome=rejected` with `code=FOREIGN_HOST` or `FOREIGN_ORIGIN`, never the supplied values. Open the application through the same address you submit forms to. Check with:

`SecurityHeadersFilter` adds to every response a content security policy (`default-src 'self'`, scripts, styles, fonts, frames and connections only from this application, `object-src 'none'`, `base-uri 'none'`, `form-action 'self'`, `frame-ancestors 'self'`), `X-Frame-Options: SAMEORIGIN`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: same-origin` (pages with private content still send `no-referrer`) and a `Permissions-Policy` that turns off camera, microphone, location and payment. Pages contain no inline scripts or styles, so nothing needs an exception; the original-file response keeps its own stricter policy. The session cookie, used only for one-time page messages, is `SameSite=Strict` and `HttpOnly`.

Errors render `templates/error.html` inside the app shell: a status, a short heading, a fixed message and links back to the library and the ask page. Controllers pass their own fixed message through `ErrorPage.of(status, message)`; Spring's errors (unknown pages and anything uncaught) choose a message by status. Exception text and stack traces never reach a page (`server.error.include-message=never`, `include-stacktrace=never`), and clients that do not ask for HTML still get Spring's JSON error. Check with `./mvnw -Dit.test=SecurityHeadersIT verify`.

Dependabot (`.github/dependabot.yml`) opens weekly update pull requests for Maven dependencies (Spring grouped) and the pinned GitHub Actions. `.github/workflows/dependabot-auto-merge.yml` squash-merges them once Verify passes, then starts Verify on `main`, because a merge made with `GITHUB_TOKEN` triggers no push workflow.

```sh
curl -i -H 'Host: example.test' http://127.0.0.1:8080/
curl -i -X POST -H 'Origin: https://example.test' http://127.0.0.1:8080/documents/upload
./mvnw -Dtest=LocalRequestFilterTest test
```

Both curl requests should return `403`.

### Request correlation

Each synchronous HTTP request returns an `X-Correlation-ID` response header. Supply one canonical lowercase UUID to reuse it; missing, malformed, or repeated header values receive a generated UUID. For example:

```sh
curl -i -H 'X-Correlation-ID: 11111111-1111-4111-8111-111111111111' http://127.0.0.1:8080/
```

The response header and the JSON completion log share `correlation_id`. Logs emitted during synchronous handling also receive this context. Feature logs never add `correlation_id` themselves when the context already holds it: the JSON encoder refuses a repeated key and would drop the whole line. The summary records `operation=http_request`, `duration_ms`, `outcome`, and the response `status` when handling returns normally. `outcome=completed` means the handler chain returned; inspect `status` for HTTP success or failure. An escaping exception produces `outcome=failed` and `code=REQUEST_FAILED`, with no guessed status or exception text.

The summary omits URLs, queries, bodies, cookies, and arbitrary headers. The ID is removed from the thread's logging context after handling, or the previous value is restored. Request context covers synchronous handling; it is not automatically copied into async tasks. Correlation IDs are log fields, not metric tags.

### Event delivery correlation

Workers rebuild log context from each persisted delivery: `correlation_id`, `event_id`, `delivery_id`, `document_id`, `processing_version`, `attempt`, and optional `causation_id`. Handler logs on the delivery thread inherit these fields. Context is restored or cleared after the attempt, including failures. A publishing caller supplies the event's correlation/causation IDs; workers read them from the durable envelope rather than the original HTTP thread.

Delivery summaries use `operation=event_delivery` and `outcome=acknowledged`, `failure_recorded`, or `lease_lost`. `acknowledged` means the database accepted completion; it also covers a handler that skipped obsolete work. `failure_recorded` means a failure was saved; the database retry policy determines whether it will retry or remain terminal. Safe `code` fields describe failures without raw exception messages. Worker polling/cleanup failures use `operation=event_worker`. No event payload, unknown handler/type text, or provider error body is added to these summaries.

Production extraction, indexing and deletion handlers share this context boundary. Isolate the logging/context behavior with the focused tests:

```sh
./mvnw -Dtest=DeliveryLogContextTest,EventDispatcherTest,DurableEventWorkerTest test
```

These checks use controlled handlers and database doubles; full PostgreSQL restart/delivery verification still requires `./mvnw verify`.

## Tracing and optional export

Micrometer Observation instruments HTTP handling, and Micrometer Tracing bridges to OpenTelemetry. Publication captures the active span's W3C version-00 `traceparent` in the durable envelope, falling back to the caller's explicit trace context when there is no active span. Each consumer attempt starts a new root span named `event.delivery` linked to that producer; retries get independent spans. Correlation/causation IDs remain caller-supplied event fields. Scope cleanup restores the worker thread after success or failure.

Trace export is disabled by default. To send traces to an existing OTLP/HTTP collector, opt in explicitly:

```sh
./mvnw spring-boot:run -Dspring-boot.run.arguments="--secondbrain.telemetry.otlp-endpoint=http://127.0.0.1:4318/v1/traces --management.tracing.sampling.probability=1"
```

The endpoint must use HTTP(S) without credentials, query parameters, or fragments. Leave the native `management.tracing.export.otlp.enabled` setting disabled; the application's exporter applies the privacy boundary. No collector is required for application processing or routine tests. Metrics and logs remain local.

Default tracing samples 10% of traces. Export uses a 256-span queue, batches of at most 64, a one-second schedule, a two-second export deadline, a one-second connection deadline, and one transport attempt. Queue overflow or backend failure may discard telemetry while delivery continues. Spans allow at most 24 attributes, 128 characters per attribute, one producer link, and zero events. Baggage propagation is disabled.

HTTP observations omit full URLs and query strings. Export allows only valid UUID/version/attempt fields and fixed delivery outcomes; it strips exception events, status descriptions, link baggage/attributes, and arbitrary resource metadata. Other span names are normalized to `application.operation`. The exported resource identifies only `service.name=secondbrain`. IDs stay in logs/traces and never become metric tags.

## Local observability dashboard

The optional Compose `observability` profile uses [Grafana's LGTM development backend](https://github.com/grafana/docker-otel-lgtm/releases/tag/v0.39.0), pinned to `grafana/otel-lgtm:0.39.0`. It bundles Grafana, an OpenTelemetry Collector, Prometheus and Tempo (plus unused Loki/Pyroscope services). It requires no Grafana Cloud account. Application logs stay in the terminal; log shipping, profiling and eBPF instrumentation are disabled. The profile is independent of PostgreSQL and never starts or configures the Java application for you.

### Start, inspect and stop

Start PostgreSQL as in the README. Validate the Compose configuration without reading private configuration, if desired:

```sh
docker compose --env-file .env.example --profile observability config --quiet
```

Start only the diagnostic service, then restart the Java application with the Spring `observability` profile:

```sh
docker compose --profile observability up -d --wait --wait-timeout 180 observability
./mvnw spring-boot:run -Dspring-boot.run.profiles=observability
```

For automatic Java/HTML development reload as well, use `./mvnw -Pdev spring-boot:run -Dspring-boot.run.profiles=dev,observability`. No additional `.env` values or AI credentials are needed for the dashboard. Existing embedding/question settings still govern inference; an enabled provider can process retained uploads on startup. Use the explicit provider-disabled arguments in the walkthrough below for a no-inference check.

Open [SecondBrain processing and recovery](http://127.0.0.1:3000/d/secondbrain-processing), or browse **Dashboards → SecondBrain**. Anonymous local access has Viewer permissions; provisioning owns the dashboard. Grafana listens on `127.0.0.1:3000` and the OTLP/HTTP receiver on `127.0.0.1:4318`; other bundled service ports are not published. No PostgreSQL or application port changes are needed. A port conflict must be resolved before starting this optional service.

The dashboard refreshes every ten seconds. Exported metrics use cumulative counters, seconds for timing and fixed labels, with one `service_name="secondbrain"` scope. Five-minute rates/mean durations need at least two snapshots and actual activity; give a new panel 20–30 seconds. No data means no received measurement, disabled functionality or no matching activity; it does not mean healthy or zero. The freshness and backlog-availability panels distinguish stale snapshots and unavailable database projections. Retrying overlaps ready/delayed work; do not sum all backlog states. Mean provider latency is not p95. Final `answered` outcomes establish citation/source validation, not factual support. Provider token measurements elsewhere in Actuator are reported usage, not authoritative remaining allowance.

Stop only the diagnostic service, preserving database/application state:

```sh
docker compose --profile observability stop observability
```

The application keeps working. Start the same service again with the earlier `up` command; current cumulative counters and database-derived gauges resume, while spans dropped during downtime are not replayed. To disable both exports, stop Java and restart with the ordinary README command, without the Spring `observability` profile.

Generated backend state lives in ignored `data/observability`, separate from `data/documents` and the database volume. Prometheus retains about 24 hours or 256 MB of samples, whichever limit is reached first; Tempo uses a 24-hour block-retention override with asynchronous cleanup. These are retention policies, not a strict aggregate disk-size quota: WAL, indexes, Grafana state and backend housekeeping add storage. The container is limited to 2 GB RAM, two CPUs and 512 processes; Docker logs rotate at two 5 MB files. Historical telemetry is disposable and is not document data or the durable delivery audit. Removing/recreating this one service preserves its bind-mounted history. To reset history, stop/remove only `observability`, then remove only `data/observability` before recreating it; never remove `data/documents` or the PostgreSQL volume for a dashboard reset.

### Export bounds and privacy

Normal startup exports neither metrics nor traces; local JSON logs, health and Actuator metrics remain available. The Spring profile enables the Micrometer OTLP registry and existing safe trace exporter. [Micrometer provides OTLP protobuf serialization](https://docs.micrometer.io/micrometer/reference/implementations/otlp.html); Spring Boot 4.1.1 manages registry version 1.17.1. `LocalMetricsConfiguration` pins cumulative aggregation, ten-second publication, at most 512 export meters per registry/batch, seconds, no HTTP headers and only the fixed `service.name` resource. It ignores environment-provided telemetry headers/resource attributes. `SafeMetricsFilter` exports known feature names and closed outcome/state/kind/error values, and removes descriptions/arbitrary units. Unknown labels or metric names are denied only in the export registry. Actuator explicitly reads the complete local registry so an export-denied meter cannot mask local HTTP/JVM values through a composite no-op meter.

`LocalMetricsSender` accepts only a loopback `/v1/metrics` endpoint. It uses one in-flight permit, one bounded HTTP executor (one thread/four queued internal tasks), a 256 KiB serialized-payload ceiling, one-second connection timeout and two-second full-response deadline. It does not follow redirects, forward request-supplied headers/addresses, retain response bodies, or retry a failed snapshot. Busy/failed snapshots are dropped with a fixed `TELEMETRY_UNAVAILABLE` warning. There is no additional snapshot queue; the registry's one scheduled publisher rereads current values. Database-backed gauges retain their existing bounded SQL reads/cache, so the entire snapshot can take longer than the HTTP deadline when the database is unavailable. Shutdown cancels owned HTTP work and closes both registries/transport; it does not wait for remote recovery.

Trace export reuses `SafeSpanExporter`: queue 256, batch 64, one-second flush interval, two-second export timeout, one-second connection timeout and no transport retries. It strips document text, queries, prompts, answers, names, exception events, raw URLs, baggage and arbitrary resource fields; permitted UUIDs appear only as trace/log context, never metric labels. Normal sampling is 10%; this explicit local Spring profile samples 100% to make a short walkthrough inspectable. Return to normal startup after diagnosis. Health does not depend on either exporter. A failed document or telemetry backend is not itself failed readiness; database, original-storage and worker health still have their usual meanings.

### No-inference success, failure and cleanup walkthrough

Use disposable non-sensitive files. These commands disable both hosted capabilities explicitly and do not spend provider allowance. Stop an existing Java instance before starting:

```sh
./mvnw spring-boot:run -Dspring-boot.run.profiles=observability \
  -Dspring-boot.run.arguments='--secondbrain.embeddings.enabled=false --secondbrain.questions.enabled=false'
```

1. Create two synthetic notes and upload them separately:

    ```sh
    printf 'Observability check.\nThe demonstration colour is green.\n' > /tmp/secondbrain-observe.txt
    printf '\303(' > /tmp/secondbrain-observe-invalid.txt
    walkthrough_correlation=$(uuidgen | tr '[:upper:]' '[:lower:]')
    curl -i -H "X-Correlation-ID: $walkthrough_correlation" \
      -F 'file=@/tmp/secondbrain-observe.txt' http://127.0.0.1:8080/documents
    printf '%s\n' "$walkthrough_correlation"
    curl -i -F 'file=@/tmp/secondbrain-observe-invalid.txt' http://127.0.0.1:8080/documents
    ```

2. Open both document IDs in the browser. The first should extract successfully and prepare passages; embeddings remain paused, so it is not search-ready. The invalid note is accepted, then fails extraction with a safe encoding message. Use **Retry processing** once on that failure. It fails again because retry cannot repair invalid bytes. Inspect delivery `completed`/`failed` outcomes, failed backlog, manual-retry counters, and safe local logs. `/actuator/health/readiness` should remain HTTP 200/UP. No provider-latency or question samples are expected in this disabled-capability walkthrough.
3. In Grafana **Explore**, select **Tempo**, choose TraceQL and search with `{ resource.service.name = "secondbrain" && span.correlation_id = "<the-printed-UUID>" }`. Replace the placeholder with the printed UUID. Open `document.upload`/`event.delivery` spans. Consumer attempts are separate root traces with links to the saved producer span, rather than one span kept open over a restart. Follow span links and compare `event_id`, `delivery_id`, `causation_id`, `document_id` and `correlation_id` as available. Each retry has a new attempt span; the durable event and delivery identity stay fixed. Console `traceId`/`spanId` values also let you open the corresponding trace directly in Tempo. Inspect attributes and verify that neither note name nor content appears.
4. To demonstrate delayed cleanup safely, restart the same provider-disabled application command with `--secondbrain.documents.deletion.enabled=false` appended inside `spring-boot.run.arguments`. Delete the two disposable notes through the UI. Their saved detail/source URLs must remain unavailable immediately; `/documents/cleanup` shows paused requests while the pending-cleanup count and oldest age rise. After 20 seconds, restart with the original provider-disabled command so deletion is enabled again. Cleanup should finish, counts/age return to zero, and the old URLs stay unavailable. No file permission tampering or delivery-table edits are needed.
5. Stop the observability service while Java remains running. Upload another valid disposable note and refresh its document page/readiness. Results should be unchanged; only a fixed exporter warning and stale/missing dashboard samples are expected. Restart the service and wait for fresh metrics, then delete the disposable note. Ending this check with the ordinary application command disables export again.

For simulated provider quota/authentication/timeout, restart recovery and retained successful batches, run `./mvnw -Dit.test=ProviderRecoveryIT,DocumentDeletionDeliveryIT,ObservabilityIT verify`. These required tests use deterministic provider doubles/local HTTP stubs and temporary PostgreSQL/files, never Cloudflare credentials or a telemetry service. They are the failure-injection checks; no failure injector is installed in the application and the dashboard is not required by `verify`.

### Optional question trace and troubleshooting

If embeddings/questions are already explicitly configured for your free account, a separate deliberate browser check can use one indexed disposable note and one question about it. This is a live inference action: document embeddings, the query embedding and the answer share the account allowance. Do not enable providers merely to test the dashboard. For that deliberate check, restart with the ordinary configured provider settings plus the Spring `observability` profile, choose only the disposable indexed document, submit one question, and inspect `search.retrieval`, `embedding.request`, `question.generate`, `chat.request` and `question.answer` in the HTTP request's trace. They may be sibling observations of the HTTP request; question generation is synchronous and has no durable job. Use safe console trace IDs to find the trace, then open the returned citation/source and assess support separately. Do not expect raw question text, answers or provider bodies in Grafana. The deterministic `QuestionHttpIT`/`QuestionAnswerIT` tests cover this routing and source acceptance without live inference; semantic quality requires a separate evaluation.

| Symptom                                        | Check                                                                                                                                          |
| ---------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------- |
| All panels are empty/stale                     | Backend healthy, Spring profile active, correct local ports, last 30-minute range, and 20–30 seconds for snapshots                             |
| Some panels have no data                       | Corresponding capability/activity may be absent; query Actuator and distinguish missing from zero                                              |
| Backlog query availability is 0                | Database access failed; count/age can be NaN. Inspect readiness and safe database/worker diagnostics                                           |
| Failed/retrying deliveries rise                | Library processing status, safe reason/quota hint, retained attempt history; retry only after resolving the cause                              |
| Cleanup age rises                              | `/documents/cleanup`, deletion/polling settings and storage/database availability; restart never resets an exhausted budget                    |
| No trace for an otherwise successful operation | Sampling/profile, exporter queue loss/outage, time range; delivery attempts are linked roots, not children in one long trace                   |
| Backend health/startup fails                   | `docker compose --profile observability logs --tail 100 observability`; check port conflicts, resources, mounts and pinned-image configuration |

Run `./mvnw verify` for the completion gate. `LocalMetricsConfigurationTest`, `ObservabilityAssetsTest`, `HealthEndpointsTest` and `TelemetryPrivacyTest` verify configuration/serialization/privacy/readiness without a backend; `LocalMetricsHttpIT` exercises real local transport statuses, full-body timeout, saturation, interruption and shutdown without LGTM. Starting LGTM, checking actual PromQL/Tempo queries and visually inspecting the provisioned dashboard remain separate manual acceptance checks; compiling these files or passing unit tests alone does not establish that the stack started.

## Durable event processing

The application includes a PostgreSQL-backed event publisher and background delivery workers. Events and their registered deliveries commit with the caller's database changes. Delivery is at least once: interrupted work can be retried, while a current lease is required to commit handler effects and acknowledgment. Production handlers cover document extraction, passage preparation, embedding, index publication and deletion cleanup; isolated integration tests add their own handlers for generic delivery mechanics.

Workers start with the application. Configure them using Spring properties or environment variables. For example, limit processing and each claim batch to one delivery:

```sh
./mvnw spring-boot:run -Dspring-boot.run.arguments="--secondbrain.events.concurrency=1 --secondbrain.events.claim-batch-size=1"
```

| Property (`secondbrain.events.` prefix) | Default | Purpose                                                                                                                                                                                                                                                                                              |
| --------------------------------------- | ------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `enabled`                               | `true`  | Enable event infrastructure                                                                                                                                                                                                                                                                          |
| `polling-enabled`                       | `true`  | Start background polling and cleanup; publishing remains available when false                                                                                                                                                                                                                        |
| `concurrency`                           | `2`     | Maximum in-flight handlers, configurable from 1 to 4                                                                                                                                                                                                                                                 |
| `claim-batch-size`                      | `2`     | Maximum claims per poll, at most concurrency                                                                                                                                                                                                                                                         |
| `poll-interval`                         | `1s`    | Poll and heartbeat interval                                                                                                                                                                                                                                                                          |
| `lease-duration`                        | `30s`   | Renewable ownership interval                                                                                                                                                                                                                                                                         |
| `execution-timeout`                     | `2m`    | Maximum duration of one delivery attempt                                                                                                                                                                                                                                                             |
| `transaction-timeout`                   | `5s`    | Database statement/transaction limit, including the publishing caller's transaction                                                                                                                                                                                                                  |
| `max-attempts`                          | `5`     | Automatic attempts allowed without saved progress, including expired leases; configurable from 1 to 10. A committed checkpoint, such as a saved embedding batch, forgives earlier attempts in the cycle, so long work that advances on every attempt is not failed; lifetime attempt history is kept |
| `initial-backoff`                       | `1s`    | Initial exponential retry ceiling; jitter chooses 50–100% of the ceiling                                                                                                                                                                                                                             |
| `max-backoff`                           | `1m`    | Maximum retry ceiling                                                                                                                                                                                                                                                                                |
| `completed-retention`                   | `30d`   | Retain completed/skipped payloads and attempt history for this interval                                                                                                                                                                                                                              |
| `cleanup-batch-size`                    | `100`   | Maximum completed events removed per cleanup                                                                                                                                                                                                                                                         |
| `cleanup-interval`                      | `1h`    | Cleanup frequency                                                                                                                                                                                                                                                                                    |

Invalid resource and timing settings fail startup. A lease must span at least three poll intervals, the transaction timeout must use whole seconds and be at least one second and at most half the lease duration, and the execution timeout must cover a lease. Database lock waits are limited to one second. Shutdown interrupts workers and waits up to five seconds for each executor. A handler that ignores interruption retains its concurrency slot until its thread exits; expired ownership prevents late database acknowledgment.

Events with pending or failed deliveries, and events with no deliveries, are retained. Cleanup removes old payloads/history only when every delivery completed or was skipped. A cleanup failure is logged and does not block delivery claims. Compact event keys remain as deduplication fences after cleanup; cleanup does not permit an old event to create new work.

Inspect delivery state in the database shell:

```sql
SELECT state, count(*) FROM event_deliveries GROUP BY state ORDER BY state;
SELECT handler_id, attempts, failure_code FROM event_deliveries WHERE state = 'FAILED';
```

Failure codes are safe categories; raw handler exception messages and document contents are not stored in delivery history.

## Verification and formatting

The README lists the standard test commands. Fast tests check application wiring, library rendering, event policies/worker behavior, health/metrics, log context, real in-memory traces, privacy, and export failure isolation. PostgreSQL/pgvector Testcontainers verify committed metrics, restart backlog/trace context, and delivery with failed telemetry export; those tests do not use the Compose database or `.env`. One pgvector container starts per test run (`TestDatabase`), and each test class gets its own new, empty database inside it, so classes stay isolated without paying for a container start each. Real-HTTP tests share helpers in `TestHttp`. Required integration tests fail if Docker is unavailable. Routine tests need no AI credentials or external telemetry service; tests tagged `live-ai` are excluded.

For upload failure recovery checks:

```sh
./mvnw -Dtest=OriginalFileStoreTest test
./mvnw -Dit.test=DocumentAcceptanceIT verify
```

The first command checks private original storage, including cancellation after a partial write, preserved interruption, and subsequent upload/cleanup. The second also runs the fast suite and requires Docker: an isolated PostgreSQL fixture rejects event insertion or final commit, then checks rollback, file compensation, failure counters, and a successful retry. It uses temporary storage and a container database. Run the full `./mvnw verify` before considering the issue complete.

The PDF extraction component can be checked independently with `./mvnw -Dtest=PdfTextExtractorTest test`. Its generated fixtures cover page references, Unicode, encrypted/corrupt/image-only input, resource budgets, and interruption. Optional page-number storage and the upgrade of existing text can be checked with `./mvnw -Dit.test=DocumentRepositoryIT,DatabaseMigrationIT verify` (requires Docker). PDF uploads now use the same durable worker; check them with `./mvnw -Dit.test=DocumentExtractionIT,DocumentRepositoryIT,DatabaseMigrationIT verify`. The browser picker also accepts PDFs; document pages display escaped text with physical page labels linked to the numbered source lines.

Index-version metadata, source prerequisites, desired-version ownership, rollback, and cascade cleanup can be checked with `./mvnw -Dit.test=IndexingVersionIT,DatabaseMigrationIT verify` (requires Docker). Atomic requests, concurrent allocation, enrollment/restart, controlled passage routing, stale-work guards, and acknowledgment rollback are covered by `./mvnw -Dit.test=DocumentIndexingIT,DurableEventsIT verify`. The stage in this test is a controlled probe; it does not establish real passage splitting, embeddings, or search readiness.

### Passage splitting

Each page (or the whole text, for unpaged documents) is split into passages of at most 1,200 Unicode code points. Configuration 2 (current) ends a passage at the latest paragraph break in the last 40% of the window, else at a sentence end, else a line break, else before a space; only text without any of these (one very long token) is cut at 1,200. The next passage repeats about 200 code points of context, starting at the beginning of a word and never on whitespace. Configuration 1 (older documents) cut fixed 1,200-code-point windows with exactly 200 points of overlap. Complete indexes of both configurations are searched.

Existing documents keep their configuration-1 passages. Setting `SECONDBRAIN_DOCUMENTS_INDEXING_REPREPARE_PASSAGES=true` (`secondbrain.documents.indexing.reprepare-passages`) re-prepares up to five of them per reconciliation pass (every 30 seconds): each gets a new index generation that is split, embedded and published like a new upload, while the old index stays searchable until the new one is complete. Re-embedding uses the provider's free allowance, so it is off by default.

Check the standalone splitter with `./mvnw -Dtest=PassageSplitterTest test` without Docker. Its fixtures cover paragraph, sentence and word boundaries, bounded overlap, Unicode, line references, and physical PDF page boundaries.

With Docker running, use `./mvnw -Dit.test=DocumentPassageDeliveryIT,PassageRepositoryIT,DatabaseMigrationIT verify` for passage processing. These tests cover stable IDs/source locations, immutable configuration, atomic passage/event/acknowledgment rollback, stale/deleted work, restart recovery, repeated effects, event ordering, and migration compatibility. They use isolated containers and temporary originals.

Full `./mvnw verify` remains the completion gate. For manual inspection of prepared passages, use the query under [indexing requests](#indexing-requests).

Apply Java formatting before committing:

```sh
./mvnw spotless:apply
```

The [GitHub Actions workflow](../.github/workflows/verify.yml) runs on pull requests, pushes to `main` and manual dispatch, as two parallel jobs: **unit** (`verify -DskipITs`: unit tests in two JVMs, formatting and the package, no Docker) and **integration** (`verify -Dtest=NONE`: PostgreSQL integration tests in three JVMs plus the real Tesseract check). Tesseract's Ubuntu packages are installed through `awalsh128/cache-apt-pkgs-action`, so after the first run they come from the Actions cache instead of a package mirror. When a job fails, its Surefire or Failsafe reports are kept as a workflow artifact for seven days. It can be started manually from the Actions tab.

Test conventions: integration tests start the application with `TestApplication.run(...)` and send uploads with `TestHttp.multipart(...)` / `TestHttp.browserUpload(...)`; background work is awaited for at least 15 seconds (it costs nothing when it is fast); migration counts come from `TestDatabase.migrationCount()`, so a new migration needs no test edits. `ArchitectureTest` (ArchUnit) checks the feature boundaries: only `web` knows about pages, controllers never use `Jdbc*` repositories, events and providers know no feature, and feature packages have no dependency cycles.

## Backup and restore

`scripts/backup.sh [storage-directory]` writes `backups/secondbrain-<yyyymmdd-hhmmss>.tar.gz` (mode 600, inside a 700 directory). It holds `database.dump` (a `pg_dump` custom-format dump made inside the Compose `postgres` container, so no password is read or printed), `documents/` (a copy of the storage directory, default `./data/documents`) and `manifest.txt` (time, number of originals, dump size). Stop SecondBrain first for a fully consistent copy; while it runs, the script warns that uploads during the backup may be missing.

`scripts/restore.sh <archive> [storage-directory] [--replace]` refuses while SecondBrain listens on port 8080, and refuses to overwrite a database that already holds documents or a non-empty storage directory unless `--replace` is given. It drops and recreates the database, restores the dump (schema, Flyway history, documents, passages, vectors, chats, notes) and copies the originals back with private permissions. Start SecondBrain normally afterwards; originals without a document row are removed by the regular cleanup.

`SECONDBRAIN_DB_CONTAINER` (a container name) and `SECONDBRAIN_PORT` override the Compose service and the port check, for example to try both scripts against a throwaway database. Both were checked that way: back up two documents, restore into an empty database and storage folder, start the app on them and download an original; and restore an older backup over a newer library with `--replace`.

## Troubleshooting

- **Java runtime not found:** run `java -version` in the same terminal. Ensure a Java 25 JDK is available through `JAVA_HOME` or `PATH` in every new shell.
- **Integration tests cannot find Docker:** start the Docker engine and check `docker info` from the terminal running Maven. A healthy Compose database alone does not establish that Testcontainers can access Docker.
- **Database authentication fails after editing `.env`:** the stored database retains its existing credentials. Use those credentials or deliberately change them in PostgreSQL; editing `.env` configures the clients and does not update an initialized database user.
