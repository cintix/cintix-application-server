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

`RestHttpServer` (abstract, single-threaded NIO `Selector`/`SocketChannel` loop) → `RequestAccumulator` buffers a full request per connection → worker `ThreadPoolExecutor` runs `handleRequestMapping` + `RestActionService.process()` → `Response` written back non-blockingly. `InternalClientSession` is the `SelectionKey` attachment and the event-loop/worker bridge; workers must not touch `SocketChannel` directly. `RestHttpServer` delegates parsing, routing, static serving, compression and health probes to package-private helpers (`HttpRequestParser`, `EndpointRouter`, `StaticContentHandler`, `ResponseCompressor`, `HealthCheckService`); `InternalClientSession` holds typed fields (no free-form state map).

Request flow: exact path match first, then regex patterns (longest first; `{param}` → `([^/]+)`). Endpoints registered with `server.addEndpoint(path, object)` using `@Action(path = "/...")` + `@GET`/`@POST`/`@PUT`/`@DELETE`, plus `@Cache`/`@Static`/`@CacheByStatus`.

Endpoints take priority over static files; unmatched paths fall through to static serving (`DOCUMENT_ROOT`, default `web`). Static paths are resolved canonically once and compared with a separator boundary before the canonical file is read. `RequestFilter`s run for **every** request with `EndpointInfo == null` when nothing matched.

### Request parsing contract

- Query strings and form fields are URL-decoded as UTF-8; `+` means space. Invalid percent-encoding is returned unchanged (never throws). `!RAW` is not decoded.
- A valueless query or form key (e.g. `?jsd`, `flag`) is present in the map with an empty-string value.
- Form fields are only mined when `Content-Type` is `application/x-www-form-urlencoded` or absent.
- Multi-value accessors: `getQueryStringValues(name)` / `getPostValues(name)`; single-value maps are last-wins.
- Body framing lives in `RequestAccumulator`: `Content-Length` or incremental chunked de-chunking (so all downstream code sees a normal body). Malformed chunk framing → 400 and close. Non-chunked `Transfer-Encoding` completes at headers. `toByteArray()` stops at the declared `Content-Length` so bytes from a pipelined follow-up never join the body.
- A malformed request line → 400 and close; an unknown HTTP method → 405 `Method Not Allowed`.
- `Response.build()` strips CR/LF from header names/values (no header injection), includes reason phrases (e.g. 405), encodes headers and body as UTF-8, and writes a byte-accurate `Content-Length`. Default `Server`/`Content-Type`/`Connection` headers are omitted when the caller supplied that header under any casing; the default connection token is `Connection: close`.
- A `Host` header is required for HTTP/1.1 (400 otherwise) but optional for HTTP/1.0.
- `@Action(consume=...)` matching is case-insensitive, ignores media-type parameters (e.g. `; charset=utf-8`), matches whole media types (`text/plain` does not match `text/plainx`), and supports comma-separated lists, `type/*` and the full wildcard.
- Connections are persistent by default: HTTP/1.1 keep-alive unless either side sends `Connection: close`; HTTP/1.0 requires explicit `Connection: keep-alive`. The server adds `Connection: Keep-Alive` when the response has no `Connection` header.
- `Expect: 100-continue` is answered once headers are complete and a body is outstanding.
- Body limit is `setMaxRequestBytes()` (default 5 MB, min 1 KB) → 413 over limit. Request bytes decoded as UTF-8.
- Request timeout (`setDefaultRequestTimeoutMs()`, default 30 s; `@Timeout(ms=...)` per endpoint, 0 disables) is measured from worker dispatch: expired requests get 408 before the handler runs, and a result from a handler that finishes past the deadline is replaced with 408. Running handlers are not forcibly interrupted.
- HTTP pipelining is deliberately unsupported: only the first request per read is parsed.
- `RestHttpRequest.getHeader()` is case-insensitive; `addHeader()` uppercases the key.
- Never decode path segments (`+` and `%` are literal there).
- Response model generators live in a `ConcurrentHashMap`; `Response.getContextGenerators()` is an unmodifiable view and registration goes through `registerModelGenerator()`. Body deserialization selects the generator from the request `Content-Type`, then the endpoint's `consume`, then the default.
- `Response.templateProperties(request, variables)` merges form fields, then query strings, then variables (with `@name` also exposed as `name`); HTML rendering and static HTML serving share it.

### Parameter injection

- Single param, no path args, POST/PUT → raw body deserialized into the param.
- Path args present → first N params take URL args, remaining take `request.getRawPost()` (e.g. `createItem(String spaceId, String body)`).
- A `RestHttpRequest` method parameter is injected directly and skipped when mapping path args/raw post (e.g. `update(String id, RestHttpRequest request, String body)`); a POST/PUT with only `RestHttpRequest` is not body-deserialized.
- Endpoints that read the request (method parameter or `@Inject` field, including fields declared in a parent class) bypass `@Cache`/`@Static`; as defense-in-depth the proxy also records runtime access so any indirect request read skips caching. Request-dependent responses must never be shared across clients.
- Cached responses are stored as snapshots and copied per hit, so each client gets fresh header/Date output and cannot mutate another client's cached entry. Cache keys are built from raw path arguments and the raw request body, not from deserialized POJO `toString()` values.
- Automatic request injection (`@Inject RestHttpRequest` fields, class hierarchy) installs a thread-scoped proxy bound around `invoke()` on the worker thread. `@Inject` has a second, manual path: `RestEndpoint.addInjection(obj)` sets non-`RestHttpRequest` `@Inject` fields by assignable type and never overwrites the request proxy. `RequestContext` is package-private (not public API); `RequestInjection` is the public facade and `McpRegistry` installs the proxy on MCP tool handlers at registration, relying on them running synchronously inside the HTTP request scope. Only use the proxy synchronously inside the handler — off-thread/after-return access throws `IllegalStateException`. Never store per-request state in fields; use `request.addCustom()/getCustom()`.
- Unhandled endpoint exceptions return 500 with fixed `text/plain` body `Internal server error`; the unwrapped cause is logged, never sent to clients.
- Static-file jail lives in `StaticFileResolver` (shared by static serving and `Response.document()`); it resolves the root and candidate canonically and requires a separator boundary (`RestHttpServerDocumentJailTest` covers `..`, sibling prefix, symlinks).

### Static files & WebSocket

HTML (`.htm`/`.html`) is rendered via `cintix-html-engine` with request parameters as template properties. WebSocket handlers register via `webSocketService.register(path, handler)` with `@OnOpen`/`@OnMessage`/`@OnBinary`/`@OnClose`/`@OnError`; upgrade query strings are exposed as session attributes prefixed `qs.` (e.g. `qs.token`). Handler methods are collected across the class hierarchy.

WebSocket frames follow RFC 6455: client frames must be masked, RSV bits zero, valid opcodes, control frames final and ≤125 bytes, payload ≤5 MB. Fragmented messages are reassembled with a total cap; malformed or oversized input closes with status 1002 and disconnects. Keepalive pings every 30s; an unanswered ping after 10s disconnects. Pong and close frames go through the session write queue (never written directly from the frame handler); the 101 upgrade handshake and the unknown-path 404 are queued through the selector write path too, so partial writes resume instead of truncating. Teardown waits until the close frame is flushed and then routes through `RestHttpServer.handleDisconnect` via `WebSocketService.DisconnectHandler`, keeping `clientSessions` and `disconnectedEvent` in sync. Frames may be enqueued from any thread; `WebSocketSessionImpl.WriteSignal` hands write-interest registration to the selector thread via `WebSocketService.processPendingWrites()` rather than mutating `SelectionKey.interestOps` off-thread.

### GraphQL plugin

`@GraphQLModule.Query("field")` / `.Mutation("field")` on service methods; wired via `ModuleRegistry.initialize(httpModule, new GraphQLModuleService())` → `GraphQLModule.addEndpoint(path, services...)`. Do not reintroduce `HttpModule.addGraphQLEndpoint`. Service methods are discovered across the class hierarchy.

**Error contract:** `GraphQLException` is the client-safe 400 channel (message echoed verbatim), including when thrown by a service method. Any other exception is a 500 with fixed body `Internal server error`. Never throw `GraphQLException` for server-side failures. Errors: `{"errors":[{"message":"..."}]}`; success is the bare result map (no `data` envelope). Limits: depth 10 (selection depth and object-value nesting), 100 selections cumulative. Subset: no variables, directives, fragments, aliases, introspection, negative/fractional literals. String literals decode JSON escapes (`\" \\ \/ \b \f \n \r \t \uXXXX`); invalid escapes are a 400. Projection only applies with sub-selections — `{ user(id: "1") }` returns the whole POJO. Projection and object arguments read only public, non-static, non-synthetic fields.

### Plugins

`Plugin` (`getName()`, `register(PluginContext)`) loaded via `ServiceLoader` (`META-INF/services/dk.cintix.application.server.infrastructure.modules.Plugin`) or passed to `ModuleRegistry.initialize`. Plugin modules: `graphql`, `ratelimit` (`@RateLimitModule.RateLimit`), `scheduler`. A plugin whose `register()` throws is logged (SEVERE) and skipped; healthy plugins still register. **OpenAPI and MCP are not plugins** — plain handlers attached with `addEndpoint("/api", ...)`.

Rate limiting keys on the socket remote address by default; `@RateLimit.keyHeader` (or `setDefaultKeyHeader`) opts into keying by a header. Windows are bounded (10,000); when full, expired windows are swept (each window expires after its own configured `perSeconds`) and new keys get 429 until space frees.

### OpenAPI & MCP

- `server.enableOpenApi(title, version[, scheme, schemaClasses...])` → `GET /api/openapi.json`, `GET /api/docs`. Scheme `"cookie"` (default) or `"bearer"`; tag = `@ApiDoc.tag` > `@ApiTag.name` > class name minus `Endpoint`. Spec `paths` use the full registered path (`addEndpoint` base + `@Action` path). Body params are the params after path `{placeholders}`, POST/PUT only; `requestBody.required` is true when body params exist. Endpoint error bodies are JSON-escaped via Gson. JSD (`?jsd`) documents method arguments but excludes `RestHttpRequest` parameters; it is generated from the same hierarchy-discovered method list that routing registered, so inherited (including non-public) actions are documented.
- `server.enableMcp(handlers...)` → `POST /api/mcp`, JSON-RPC 2.0, protocol `2024-11-05`. Methods: `initialize`, `tools/list`, `tools/call`, `resources/list` (always empty). Tools come from explicit handlers plus `@McpTool` methods on registered endpoints (walking the class hierarchy); arg names from `@McpParam(name=...)` else `Parameter.getName()`. Non-string `method`, non-object `params`/`arguments`, or non-string tool name return JSON-RPC/tool errors rather than throwing — except notifications (no `id`), which always get 202 empty body even when malformed. No SSE/streaming.
- Both are wired by `ServiceLoader` through SPIs in `modules.http.server.endpoint` (`OpenApiInstaller`, `McpInstaller`; implementations live in `modules.openapi` / `modules.mcp` and are listed under `src/META-INF/services/`). A missing implementation throws `IllegalStateException`. Keep the HTTP core free of imports from those modules.

### Database

`PooledDataSource` (sized 5/20, borrow timeout, validation, eviction, leak diagnostics; borrow stacks are captured only while `leakDetectionThresholdMs > 0`, and the exhaustion report always names the borrowing thread and age) hands out logical `Proxy` handles — `close()` returns the connection to the pool and a stale handle throws. `getConnection(username, password)` rejects credentials that differ from the pool's configured user/password. Creation/validation runs outside the pool lock while `pendingConnections` preserves the max size; eviction uses per-connection creation/idle timestamps for real max-lifetime/max-idle enforcement, and expired connections are also discarded on borrow and release. No credential getters are exposed. `DataSourceManager` is a `ConcurrentHashMap` with synchronized double-checked JNDI lookup. `TransactionableConnection` uses the JDBC transaction API (`setAutoCommit(false)`, `commit()`, `rollback()`, `setSavepoint()`); `commit()`/`rollback()` restore auto-commit and surface a failure to do so as `SQLException` instead of silently reporting success (`rollback()` does not close the physical connection, while `close()` rolls back an open transaction and always closes it, no finalizer). `EntityManager` is the annotation ORM; `@InjectConnection` scanning walks the class hierarchy. `modules/security/` is TLS only (certificate default validity 3 years).

### Outbound HTTP

`HTTPRestClient` uses UTF-8 for request bodies and response/error streams, per-connection redirects, null-safe error streams, disconnects on failures, and handles gzip responses/downloads.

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
- `pathMapping` is read-only after `startServer()` except `addEndpoint()` (synchronized; refreshes the frozen routing snapshot).
- `/health` must run inline on the event loop (bypass worker pool); pluggable probes via `addHealthCheck()`.
- Known limits: single-threaded selector, no built-in TLS termination (use reverse proxy), chunked responses are fully buffered, HTTP/1.1 only, no WebSocket permessage-deflate. WebSocket handler callbacks run on the event loop; keep them short.
- WebSocket keepalive work (ping enqueue, stale close) is decided on the `ws-keepalive` thread but executed on the selector thread via `processPendingKeepalive()`; idle connections are swept by read interest (`OP_READ`), not readiness.
- Thread-safety tests must run under load (multiple threads, many iterations).
