# CLAUDE.md

Lightweight, annotation-driven Java 8 REST server on `java.nio` (no servlet container, no framework).

## Build & test

Apache Ant from repo root: `ant clean`, `ant compile`, `ant jar` (`dist/cintix-application-server.jar`), `ant jar-with-dependencies` (default), `ant compile-test`. `ant test` prints "No tests executed." — the suite is **not** JUnit, so it runs nothing.

```bash
# all tests
ant compile-test && java -cp 'build/classes:build/test/classes:lib/*' dk.cintix.application.server.AllTests
# single class
ant compile-test && java -cp 'build/classes:build/test/classes:lib/*' dk.cintix.application.server.rest.http.RestHttpServerPathTest
```

Tests use the custom `TestSupport` assertion framework; each class has `runAll()`. AAA with `// Arrange` / `// Act` / `// Assert`. **Adding a test class requires two edits:** create `test/.../FooTest.java` with `runAll()` *and* add `new FooTest().runAll();` to `AllTests.main()`.

**Java 8 target.** `build.xml` compiles with `--release 8` (portable bytecode on Java 8–25+). It also passes **`-parameters`**, which is load-bearing: GraphQL/MCP/REST argument binding uses `Parameter.getName()`. Building with `javac` by hand breaks this silently.

## Release

```bash
./release.sh                                        # interactive: bump type + short title + description
./release.sh minor "Short title" "Longer description"   # non-interactive
```

Bumps `.releases`, builds fat jar, git tags, pushes, creates GitHub release via `gh`. Version history and past change descriptions live in `.releases` and git log — not here.

**GitHub release format (enforced by `release.sh`):**
- Title is short and scannable: `vX.Y.Z — <short title>` (max 60 chars), e.g. `v3.0.0 — Now with OpenAPI and MCP`.
- Details belong in the release body under `### Description`, not in the title.
- `### Recent releases` lists only the previous 3 releases, one line each.
- No manual `### Assets` section — GitHub lists attached files itself.
- `.releases` entry format is `VERSION | DATE | TYPE | TITLE | DESCRIPTION`; legacy 4-field entries are still read.

## Architecture

`RestHttpServer` (abstract, single-threaded NIO `Selector`/`SocketChannel` loop) → `RequestAccumulator` buffers a full request per connection → worker `ThreadPoolExecutor` runs `handleRequestMapping` + `RestActionService.process()` → `Response` written back non-blockingly. `InternalClientSession` is the `SelectionKey` attachment and the event-loop/worker bridge; workers must not touch `SocketChannel` directly.

Request flow: exact path match first, then regex patterns (longest first; `:param` → `([^/]+)`). Endpoints registered with `server.addEndpoint(path, object)` using `@Action(path = "/...")` + `@GET`/`@POST`/`@PUT`/`@DELETE`, plus `@Cache`/`@Static`/`@CacheByStatus`.

Endpoints take priority over static files; unmatched paths fall through to static serving (`DOCUMENT_ROOT`, default `web`). `RequestFilter`s run for **every** request with `EndpointInfo == null` when nothing matched.

### Request parsing contract

- Query strings and form fields are URL-decoded as UTF-8; `+` means space. Invalid percent-encoding is returned unchanged (never throws). `!RAW` is not decoded.
- Form fields are only mined when `Content-Type` is `application/x-www-form-urlencoded` or absent.
- Multi-value accessors: `getQueryStringValues(name)` / `getPostValues(name)`; single-value maps are last-wins.
- Body framing lives in `RequestAccumulator`: `Content-Length` or incremental chunked de-chunking (so all downstream code sees a normal body). Malformed chunk framing → 400 and close. Non-chunked `Transfer-Encoding` completes at headers.
- `Expect: 100-continue` is answered once headers are complete and a body is outstanding.
- Body limit is `setMaxRequestBytes()` (default 5 MB, min 1 KB) → 413 over limit. Request bytes decoded as UTF-8.
- HTTP pipelining is deliberately unsupported: only the first request per read is parsed.
- `RestHttpRequest.getHeader()` is case-insensitive; `addHeader()` uppercases the key.
- Never decode path segments (`+` and `%` are literal there).

### Parameter injection

- Single param, no path args, POST/PUT → raw body deserialized into the param.
- Path args present → first N params take URL args, remaining take `request.getRawPost()` (e.g. `createItem(String spaceId, String body)`).
- A `RestHttpRequest` method parameter is injected directly and skipped when mapping path args/raw post (e.g. `update(String id, RestHttpRequest request, String body)`); a POST/PUT with only `RestHttpRequest` is not body-deserialized.
- Endpoints that read the request (method parameter or `@Inject` field) bypass `@Cache`/`@Static`; request-dependent responses must never be shared across clients.
- `@Inject` supports **only** `RestHttpRequest`; the field holds a thread-scoped `RequestContext` proxy bound around `invoke()` on the worker thread. Only use it synchronously inside the handler — off-thread/after-return access throws `IllegalStateException`. Never store per-request state in fields; use `request.addCustom()/getCustom()`.
- Static-file jail in `isRequestADocument()` must compare canonical paths with a separator boundary (`RestHttpServerDocumentJailTest` covers `..`, sibling prefix, symlinks).

### Static files & WebSocket

HTML (`.htm`/`.html`) is rendered via `cintix-html-engine` with request parameters as template properties. WebSocket handlers register via `webSocketService.register(path, handler)` with `@OnOpen`/`@OnMessage`/`@OnBinary`/`@OnClose`/`@OnError`; upgrade query strings are exposed as session attributes prefixed `qs.` (e.g. `qs.token`).

### GraphQL plugin

`@GraphQLModule.Query("field")` / `.Mutation("field")` on service methods; wired via `ModuleRegistry.initialize(httpModule, new GraphQLModuleService())` → `GraphQLModule.addEndpoint(path, services...)`. Do not reintroduce `HttpModule.addGraphQLEndpoint`.

**Error contract:** `GraphQLException` is the client-safe 400 channel (message echoed verbatim). Any other exception is a 500 with fixed body `Internal server error`. Never throw `GraphQLException` for server-side failures. Errors: `{"errors":[{"message":"..."}]}`; success is the bare result map (no `data` envelope). Limits: depth 10, 100 selections cumulative. Subset: no variables, directives, fragments, aliases, introspection, negative/fractional literals. Projection only applies with sub-selections — `{ user(id: "1") }` returns the whole POJO.

### Plugins

`Plugin` (`getName()`, `register(PluginContext)`) loaded via `ServiceLoader` (`META-INF/services/dk.cintix.application.server.infrastructure.modules.Plugin`) or passed to `ModuleRegistry.initialize`. Plugin modules: `graphql`, `ratelimit` (`@RateLimitModule.RateLimit`), `scheduler`. **OpenAPI and MCP are not plugins** — plain handlers attached with `addEndpoint("/api", ...)`.

### OpenAPI & MCP

- `server.enableOpenApi(title, version[, scheme, schemaClasses...])` → `GET /api/openapi.json`, `GET /api/docs`. Scheme `"cookie"` (default) or `"bearer"`; tag = `@ApiDoc.tag` > `@ApiTag.name` > class name minus `Endpoint`. Body params are the params after path `{placeholders}`, POST/PUT only.
- `server.enableMcp(handlers...)` → `POST /api/mcp`, JSON-RPC 2.0, protocol `2024-11-05`. Methods: `initialize`, `tools/list`, `tools/call`, `resources/list` (always empty). Tools come from explicit handlers plus `@McpTool` methods on registered endpoints; arg names from `@McpParam(name=...)` else `Parameter.getName()`. Notifications (no `id`) → 202 empty body. No SSE/streaming.

### Database

`PooledDataSource` (sized 5/20, borrow timeout, validation, eviction, leak diagnostics with borrow stack) hands out logical `Proxy` handles — `close()` returns the connection to the pool and a stale handle throws. `DataSourceManager` does JNDI lookup. `EntityManager` is the annotation ORM. `modules/security/` is TLS only.

### Authentication

None exists anywhere in the repo (no JWT/tokens/HMAC/principals). `OpenApiService` only *documents* a bearer scheme. `lib/` has just `gson-2.8.6`, `postgresql-42.2.8`, `cintix-html-engine`. No config/env loading exists (`Application.getConfigFolder()` is unused).

### Key packages

- `modules/http/server/` — `HttpModule`, NIO loop, parsing (`RestHttpRequest`, `HttpUtil`, `RequestAccumulator`), endpoints, static files, WebSocket
- `modules/http/server/services/` — `RestActionService`, `Response`, `WebSocketService`
- `modules/openapi/`, `modules/mcp/`, `modules/graphql/`, `modules/ratelimit/`, `modules/scheduler/`, `modules/database/`, `modules/security/`
- `infrastructure/` — `ReflectionUtil`, `Cache`, annotations, plugin contracts, `ModuleRegistry`

## Production constraints

- Project serves paying customers — evaluate suggestions through a production lens.
- Keep the NIO event loop single-threaded; offload only processing to workers.
- `pathMapping` is read-only after `startServer()`.
- `/health` must run inline on the event loop (bypass worker pool); pluggable probes via `addHealthCheck()`.
- Known limits: single-threaded selector, no built-in TLS termination (use reverse proxy), chunked responses are fully buffered, HTTP/1.1 only, no WebSocket permessage-deflate.
- Thread-safety tests must run under load (multiple threads, many iterations).
