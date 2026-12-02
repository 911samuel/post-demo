# GTP-27971: Ktor mock responses for demo mode (technical research)

| | |
|---|---|
| Ticket | GTP-27971, "IA: [Android] Add Ktor mock-response support for demo mode" (Epic, status Funnel) |
| Parent | GTP-27635, "IA: [Android] Demo Mode" |
| Target app | Employee App (`app-android`, Android/KMP, Ktor 3.5.1, Ktorfit 2.7.5, Koin) |
| Playground | `post-demo` (this repo) |
| Status | Research complete, awaiting a decision (2026-12-01). **No POC yet.** |

Notation used throughout:
- **[Fact]**: verified in code or in official docs (with a reference).
- **[Assumption]**: believed true but not verified.
- **[Recommendation]**: an opinion.

---

## 1. Executive summary

**Problem.**
The Employee App can only run its flows against live backend services.
GTP-27971 asks for a demo mode in which configured Ktor requests get recorded responses bundled with the app, never reach the backend, and leave normal behaviour unchanged.

**What was done.**
- `post-demo` was migrated from Retrofit/Moshi to Ktor/Ktorfit, mirroring the Employee App (section 4).
- The Employee App was analysed read-only (section 3).
- Five approaches and five third-party libraries were evaluated (section 5).
- Four approaches were built as isolated experiments, each tested against the acceptance criteria and against stand-ins for the Employee App's crypto and auth layers. That is 43 tests plus a device run (section 7).
- A second round (2026-12-02) tested the recommended option B against write requests, uploads, redirects, `HttpCache`, auth and the app's error contract. That raised the total to 67 tests (section 7.7).

**Answer.**
- **[Recommendation] Use a demo routing `HttpClientEngine` (option B).** It wraps the real engine, answers configured requests from bundled recordings, fails closed for everything else in demo mode, and is switched per request by a feature flag.
- It meets all three acceptance criteria.
- It works in KMP common code (the target stack).
- It needs no new dependencies.
- It skips today's OkHttp-level RFC 8188, OAuth and signing steps for demo requests, so no key or token is needed.

**Main caveats.**
- B uses Ktor's `@InternalAPI` engine contract (one opt-in).
- Request-side Ktor plugins still run, so once auth and signing move into Ktor plugins (`EmilHttpClient`) those need a demo guard. Without one, an expired token is refreshed at the identity provider even in demo mode (S9).
- **Recorded error responses do not reproduce the app's typed errors today** (S12, S13). Most Ktorfit APIs get `InvalidTokenException`, `ServerErrorException` and so on from an OkHttp interceptor that B's answers bypass. A recorded 401 arrives as a JSON conversion error instead. Success recordings are unaffected. A team decision is needed (Q10, section 9).
- With Ktor `HttpCache`, switching demo mode at runtime can serve a cached live response instead of the recording (S7). A demo response could also leak into live mode, which B now prevents (S5, S6).
- Data protection, which build types get demo mode, and how demo mode is entered are open (section 12).

**Next step.** Decide on the open questions, then run the POC defined in section 11. It is not started.

---

## 2. Requirements analysis

### 2.1 Source
The ticket is the only source of truth. The ticket text:

> The Android EmployeeApp currently depends on live backend services when loading app data.
> Add a demo-mode path in Ktor that can return recorded responses bundled with the app.
> As an Android developer or QA engineer, I want Ktor requests to use recorded responses in demo mode, so that app flows can run without live backend services.

Acceptance criteria (verbatim):
1. In demo mode, configured requests return their bundled recorded responses through Ktor.
2. The configured demo requests do not reach live backend services.
3. Requests outside demo mode continue to use the existing network behaviour.

### 2.2 Problem being addressed
App flows cannot run without live backend services.
That blocks developers and QA whenever the backend is unavailable, needs an account, or returns data that cannot be reproduced.

### 2.3 Requirements extracted

| ID | Type | Requirement | Source |
|---|---|---|---|
| R1 | Functional | A demo mode exists in which configured requests are answered from recorded responses. | Description, AC1 |
| R2 | Functional | Recorded responses are **bundled with the app**, not downloaded. | Description |
| R3 | Functional | The demo path is implemented **in Ktor**. | Title, description, AC1 |
| R4 | Functional | Configured demo requests **never reach** live backend services. | AC2 |
| R5 | Functional | Outside demo mode, network behaviour is **unchanged**. | AC3 |
| R6 | Functional | Only **configured** requests are covered, so there is a configuration that lists them. | AC1, AC2 |
| N1 | Non-functional | The target users are Android developers and QA engineers. | User story |
| N2 | Non-functional | Must fit the existing Employee App architecture (Ktor/Ktorfit, Koin, feature flags). | Implied by "in Ktor" and this research brief |

### 2.4 Business requirements
- Let app flows run for development and QA without live backend services (user story).
- The parent epic GTP-27635 ("Demo Mode") suggests a wider demo-mode feature, probably including how a user enters demo mode. **[Assumption]** The parent epic content was not available to this research.

### 2.5 Expected behaviour
- Demo mode on, configured request → the app receives the recorded status, headers and body as if they came from the server. Ktor plugins and Ktorfit converters deserialize it normally.
- Demo mode on, configured request → no TCP connection or DNS lookup to the backend.
- Demo mode off → byte-for-byte the current behaviour (same engine, interceptors, plugins and auth).

### 2.6 Technical constraints
- The Employee App uses Ktor 3.5.1 with the OkHttp engine, Ktorfit 2.7.5, kotlinx.serialization and Koin. Networking is moving into KMP modules (`:emil`, `:shared`).
- **[Fact]** Today the cross-cutting stack (RFC 8188 payload encryption, OAuth header, RFC 9421 signatures, standard headers) lives in **OkHttp interceptors** under the Ktor engine. A Ktor-plugin re-implementation exists in `EmilHttpClient` (`:emil`) but has no consumers yet. See section 3.
- The legacy Retrofit APIs are being migrated to Ktor and are **out of scope** (team decision).

### 2.7 Security and privacy considerations
- Recorded responses ship inside the APK, and anyone can extract an APK. **Recordings must not contain real employee data, tokens, keys or internal URLs that are not already public in the app.**
- A demo switch in a production build is an attack surface. If it can be enabled at runtime in release builds, it must not bypass anything that protects real data. Real tokens and keys must never be sent in demo mode.
- The ticket's works-council and data-protection fields (Betriebsrat / Datenschutz) are **unanswered**. Using real recorded payloads would require answering them.
- In demo mode the app must not hold or use real credentials. The demo path must not trigger token refresh or key exchange against the live backend.

### 2.8 Edge cases to cover
- Request **not configured** for demo, made while demo mode is on: pass through to the backend, or fail closed? This conflicts with "can run without live backend services". See open questions.
- The same path with different **query parameters** (paging, filters) or **POST bodies**.
- **Error recordings**: 4xx/5xx, empty bodies, 204.
- **Endpoints that are encrypted** today (RFC 8188): the recording must be plaintext, which means the demo path must short-circuit *before* decryption.
- **Auth**: 401 handling and token refresh must not run in demo mode.
- **Non-JSON traffic**: images (Coil), file uploads, WebSocket (ZeTaP), Dynatrace metrics.
- **Toggling** demo mode at runtime vs. at app start. Ktor clients and Ktorfit instances in the Employee App are Koin singletons.
- **Simulated latency**, so loading states are visible.
- **Drift**: a recording no longer matches the current API contract.
- A recording file is missing or malformed.

### 2.9 Unclear requirements (need clarification)
1. Which requests are "configured", and who maintains the list and the recordings?
2. Behaviour for **unconfigured** requests in demo mode: pass through or block?
3. Which **build types** may contain demo mode and the recordings? Only debug/qa, or also alpha/beta/release?
4. How is demo mode **entered**: developer menu, feature-flag profile, login screen, launch argument? Probably part of GTP-27635.
5. Does demo mode **bypass login**? Without a token, today's OAuth interceptor throws before any request is sent.
6. Is "through Ktor" meant literally (implemented as Ktor engine or plugin), or loosely ("for requests made with Ktor")?
7. Must recordings be **anonymised or synthetic**? The data-protection questionnaire is empty.

---

## 3. Existing Employee App architecture

All facts below are read-only findings from `app-android`, branch `dev`, commit `dbf69b060`.
Paths are relative to the repository root.

### 3.1 Ktor / Ktorfit
- **[Fact]** Versions are Ktor 3.5.1, Ktorfit 2.7.5, KSP 2.3.10, Kotlin 2.4.0, kotlinx.serialization 1.11.0 and OkHttp 5.4.0 (`gradle/libs.versions.toml`).
- **[Fact]** Six named Ktorfit singletons are registered in Koin in `core/src/main/java/de/telekom/it/core/di/CoreModule.kt:143-180`. They are keyed by `EmilApi.ClientType`: NORMAL (unnamed), ENCRYPTED, UNAUTHORIZED, STATUS, DYNATRACE and EXPERIMENTAL.
- **[Fact]** `createKtorfit(...)` (`CoreModule.kt:208-235`) builds `HttpClient(OkHttp) { engine { preconfigured = MApiFactory.getOkHttpClient(type) } }` and installs only `ContentNegotiation`. Everything else happens in OkHttp interceptors.
- **[Fact]** `EmilHttpClient` (`emil/src/commonMain/kotlin/de/telekom/it/emil/stack/EmilHttpClient.kt:35-67`) is a KMP Ktor client.
  - The engine comes from `expect fun provideEngine()`; the Android actual is OkHttp with certificate pinning.
  - Plugins: `ContentNegotiation`, `DefaultRequest`, `HttpCache`, `HttpTimeout`, plus the custom `createClientPlugin`s `MConfigPlugin`, `RequestIdPlugin`, `SignaturePlugin`, `OAuthAuthorizationHeaderPlugin` and `GzipPlugin`.
  - It backs the EXPERIMENTAL Ktorfit, which **has no consumers yet**.
  - Its own comment says encryption, error handling and RFC 9421 are not implemented there yet.
  - **[Assumption]** This is the target shape of the networking stack after the migration.
- **[Fact]** Ktorfit APIs live in `emil/commonMain` (AppNews, Blocklist, Absences, EelNews, StockPrice, DeskBot, DynatraceMetrics) and in `sickleave` (ENCRYPTED), `cashexpenses_shared` and `mitfibern`.
- **[Fact]** Other Ktor clients: `BackendWebSocketClient` (ZeTaP WebSocket) and `ZetapApi`.

### 3.2 The cross-cutting stack (current, in OkHttp)
**[Fact]** `core/.../network/OkHttpFactory.kt:49-92` and `core/.../mapi/MApiFactory.kt:196-304` build five lazy OkHttp clients (NORMAL, LOW_LOGGING, ENCRYPTED, LONG_TIMEOUT, UNAUTHORIZED). Both Ktorfit and the legacy Retrofit APIs use them.

Application interceptors, in order:
1. `CheckResponseForErrorInterceptor`
2. `GzipInterceptor`
3. **`RFC8188CryptoInterceptor`** (ENCRYPTED only, selected by flag `Core.payloadEncryption.type`)
4. `RFC9530ContentDigestInterceptor`
5. `SetStandardHeadersInterceptor`
6. `SetRequestConfigDateHeadersInterceptor`
7. `ConfigStateInterceptor`
8. `ExceptionInterceptor`

Network interceptors:
1. `TraceInterceptor`
2. `HttpLoggingInterceptor`
3. `RFC9421VerifyingInterceptor`
4. **`OAuthAuthorizationHeaderInterceptor`**
5. `SetSignatureHeadersInterceptor`
6. `RFC9421SigningInterceptor`

Consequences for demo mode:
- **[Fact]** `RFC8188CryptoInterceptor` throws `IllegalStateException("No shared secret key")` when `VpnConfiguration.encryptionKey` is null (before key exchange). For a 2xx response without `Content-Encoding: aes128gcm` it throws "Unencrypted response to encrypted call".
- **[Fact]** `OAuthAuthorizationHeaderInterceptor` throws `IOException("no access token")` when no token is available.
- **[Fact]** `RFC9421VerifyingInterceptor` rejects unsigned 2xx responses in the Test environment.
- **Therefore**, a demo user without a login and without keys only gets data if the demo answer is produced **before** these components run. Alternatively, the recordings would have to be encrypted and signed per device, which is not feasible.

### 3.3 Auth
- **[Fact]** AppAuth (`net.openid.appauth`) against Entra ID, in `core/.../oauth/AuthCodeOAuthAuthorization.kt`. Refresh happens in `performWithValidTokens`.
- **[Fact]** A QA-only `AuthState.json` import from assets exists (`AuthCodeOAuthAuthorization.kt:65-88`, flag `Core.authstate.import.enabled`). It is the closest existing precedent for "bundled data replaces a live dependency".

### 3.4 Configuration, feature flags and environments
- **[Fact]** Feature flags come from JSON assets, with stage suffixes (`._qa`, `._alpha`, `._beta`, `._dev`):
  - `core/src/main/assets/featureflags/*.json`
  - `shared/src/androidMain/assets/featureflags/shared.json`
  - keys defined in `CoreFlags.kt`, `MApiFlags.kt` and `SharedFlags.kt`
- **[Fact]** Profiles (Production, Test, Development) come from `app/src/main/assets/featureflags/defaultProfiles.ff`. They can be switched through `HierarchicalFeatureFlagSwitcher` (developer menu) and are layered with remote config from ZeTaP.
- **[Fact]** The stage is chosen at runtime from the package suffix and signing certificate (`AppSignatureFlagsProvider.kt:46-77`), not from the build type.
- **[Fact]** Feature flags are available before Koin starts (`AppController.kt:15-33`), so they can be read when the HttpClient and Ktorfit singletons are built.

### 3.5 DI and lifecycle
- **[Fact]** Koin is used everywhere. Ktorfit instances, `MApiFactory`, `OkHttpFactory` and `EmilHttpClient` are singletons, and the OkHttp clients are `by lazy`.
- **Consequence:** a flag read while building a client is fixed for the process lifetime. Switching demo mode at runtime needs either a per-request check or an app restart.

### 3.6 Build types
- **[Fact]** The shipped APK module is `:intune`. Its build types are release, debug, alpha, beta, nightly and qa, all published to Google Play tracks (`.gitlab-ci.yml`).
- **[Fact]** The build type alone does not decide the stage.

### 3.7 Testing infrastructure
- **[Fact]** Tests use JUnit4, kotlin.test, mockk, kotlinx-coroutines-test, OkHttp MockWebServer and Robolectric (`:emil`).
- **[Fact]** Ktor `MockEngine` is used in about 8 test files. The `FakeBackend` helper (`widgets/src/androidHostTest/.../Fixtures.kt:88-103`) builds a real Ktorfit on `MockEngine`.
- **[Fact]** Coverage is measured with Kover (root `build.gradle.kts`), with JaCoCo additionally in `:emil`, `:shared` and `:logging`.
- **[Fact]** There are no recorded or JSON response fixtures today; test bodies are inline strings.
- **[Fact]** Conventions in `docs/context/patterns.md` include the OkHttp interceptor order and that interceptors creating synthetic responses must close the original.

### 3.8 Existing demo or mock functionality
- **[Fact]** There is no demo mode in the code base. No feature flag, build type or login option enables one.

---

## 4. Ktor migration of post-demo

Branch `feature/GTP-27971-ktor-migration`.
Goal: make Ktor the only HTTP stack, mirroring the Employee App's Ktor wiring, without changing app behaviour.

### 4.1 Before
- Retrofit 3, Moshi with `KotlinJsonAdapterFactory` (reflection), and OkHttp 5 with `HttpLoggingInterceptor` (BODY in debug), wired in `di/ServiceLocator.kt`.
- `PostRepositoryImpl` mapped `IOException` and `retrofit2.HttpException` to `Resource.Error`.
- Coil loaded images with its own OkHttp fetcher.
- The only tests were the template placeholders.

### 4.2 What changed and why

| Area | Before | After | Why |
|---|---|---|---|
| API declaration | Retrofit `@GET` / `@Query` | Ktorfit `@GET` / `@Query`, same signature (`data/remote/SpaceflightNewsApi.kt`) | Same declarative style as the Employee App (Ktorfit 2.7.5). |
| Client setup | `Retrofit.Builder` + `OkHttpClient` | `HttpClientFactory.create(engine, enableLogging)` + `createKtorfit(client, baseUrl)` | One place to build the stack. The engine is a parameter, so tests pass `MockEngine`. Mirrors `CoreModule.createKtorfit`. |
| Engine | OkHttp (direct) | Ktor `OkHttp` engine | Same engine as the Employee App. OkHttp now sits only underneath Ktor. |
| Serialization | Moshi + reflection | kotlinx.serialization (`@Serializable`, `@SerialName`), `ignoreUnknownKeys = true` | Matches the Employee App; no reflection (`kotlin-reflect` removed). |
| HTTP errors | `retrofit2.HttpException` | `expectSuccess = true` → `ResponseException` | Keeps "non-2xx is an error" semantics and the same user-facing message. |
| Cancellation | Swallowed by the generic `catch (e: Exception)` | `CancellationException` rethrown | A coroutine-cancellation bug that already existed; fixed because the catch block was rewritten anyway. |
| Logging | `HttpLoggingInterceptor` BODY in debug | Ktor `Logging`, `Logger.ANDROID`, BODY in debug | See finding F2. |
| Images | `coil-network-okhttp` | `coil-network-ktor3` with a separate, non-logging Ktor client (`PostsDemoApp`) | All HTTP goes through Ktor. Separate client so image bytes are not body-logged. |
| Tests | Placeholders | `PostRepositoryImplTest` (7: success, request shape, empty list, 500, 404, IO failure, malformed JSON), `PostsViewModelTest` (3) | The repository test runs a real Ktorfit on `MockEngine`, the same idea as the Employee App's `FakeBackend`. |

Separate commit: `androidTestImplementation(platform(compose-bom))` (see F1).

### 4.3 Dependencies
- Added:
  - `io.ktor:ktor-client-core`, `-okhttp`, `-content-negotiation`, `-logging`, `ktor-serialization-kotlinx-json` (3.5.1)
  - `de.jensklingenberg.ktorfit:ktorfit-lib` + `ktorfit-ksp` (2.7.5) with the KSP plugin 2.3.10
  - `kotlinx-serialization-json` 1.11.0 with the Kotlin serialization plugin
  - `coil-network-ktor3`
- Test only: `ktor-client-mock`, `kotlinx-coroutines-test`, `mockwebserver` (the last is for the experiments).
- Removed: `retrofit`, `converter-moshi`, `moshi-kotlin`, `okhttp-bom`, `okhttp`, `logging-interceptor`, `kotlin-reflect`, `coil-network-okhttp`.
- Versions are pinned to the Employee App's, not the newest (lint reports Ktor 3.6.2 as available). That way the experiments match the target app.

### 4.4 Verification (2026-12-01)
- `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` passes, with 10/10 tests and **0 lint errors**.
  - The 28 lint warnings are newer-version notices or pre-existing (unused template colours, a redundant manifest label).
- `grep -riE "retrofit|moshi"` over sources and build files returns nothing.
- Manual run on an emulator (Pixel 9 image, API 37):
  - The feed loads through Ktorfit. Logcat shows `Ktor Client: REQUEST: https://api.spaceflightnewsapi.net/v4/articles/?limit=20&ordering=-published_at` → `RESPONSE: 200`. Images load through Coil's Ktor fetcher.
  - Pull-to-refresh sends a second request.
  - Airplane mode shows the full-screen "No internet connection" error with Retry. The OkHttp engine's `UnknownHostException` is still an `IOException`, so the mapping is unchanged.
  - Evidence: `evidence/migration-01-feed.png`, `evidence/migration-02-offline-error.png`.

### 4.5 Findings and limitations
- **F1 (pre-existing, fixed).** `lintDebug` failed on `main` before any change. The visible error was a configuration-cache serialization error; the root cause was `Could not find androidx.compose.ui:ui-test-junit4:` because the Compose BOM was not applied to `androidTestImplementation`. Fixed with one line in its own commit.
- **F2.** Ktor `Logging` with the default logger printed nothing to logcat on the device; switching to `Logger.ANDROID` fixed it. The Employee App's `EmilHttpClient` should be checked for the same behaviour if it relies on Ktor `Logging`. **[Assumption]** Not checked; its plugin list in 3.1 contains no `Logging`.
- **F3.** `expectSuccess = true` is client-wide. Ktorfit APIs that return `Response<T>`/`HttpResponse` and expect to inspect non-2xx bodies would need it off. This doesn't matter for post-demo (one endpoint).
- **F4.** The migration does not decide the demo-mode approach. It only makes Ktor the place where the options in section 5 can be compared.

---

## 5. Available solutions

### 5.0 Where a Ktor request can be answered without the network

```
Ktorfit API call
  └─ HttpRequestPipeline   onRequest plugins (auth header, request id, signature …)   ← C and A–D all run these
     └─ HttpSendPipeline   on(Send) hooks (HttpSend, Auth refresh, redirects)          ← C answers here
        └─ HttpClientEngine.execute(HttpRequestData)                                  ← A, B answer here
           └─ OkHttp: application interceptors (Employee App: crypto, headers …)       ← D answers here
              └─ OkHttp: cache, network interceptors (OAuth, signing), socket
```

Every Ktor-level option runs the **request-side Ktor plugins**. Only the layers *below* the answering point are skipped.
That turned out to be the most important property (experiment result R5 in section 7).

Shared design used by every option, implemented in `experiments/common`:
- `assets/demo/manifest.json` lists the configured requests. Each entry has a method, a path, an optional subset of query parameters, a status, a body file, a content type and a delay.
- Bodies are files in `assets/demo/responses/`.
- An unconfigured request in demo mode is **fail-closed** (synthetic 503) by default, with **pass-through** as an option. The decision is open (Q2).

### 5.1 Option A: swap in Ktor `MockEngine` (`ktor-client-mock`)
1. **How it works.** When demo mode is on, the HttpClient (and so Ktorfit) is built with `MockEngine`. Its handler looks up the recording.
2. **Integration.** At the place the engine is chosen: `CoreModule.createKtorfit` and `EmilHttpClient.provideEngine()`.
3. **Dependencies.** `io.ktor:ktor-client-mock` (depends only on ktor-client-core and ktor-http) in the **production** classpath. Source: https://github.com/ktorio/ktor/blob/main/ktor-client/ktor-client-mock/build.gradle.kts
4. **Fit.** Good. Multiplatform, and it is already used by the Employee App's tests (`FakeBackend`).
5. **Security.** A separate demo client can leave out the auth, crypto and signing plugins entirely, so no credential code runs.
6. **Performance.** **[Fact, measured in A6]** Every request and response is kept in `requestHistory` / `responseHistory`, with no limit and no way to turn it off. That is a memory leak in a long demo session, and it keeps request headers in memory. Source: https://github.com/ktorio/ktor/blob/main/ktor-client/ktor-client-mock/common/src/io/ktor/client/engine/mock/MockEngine.kt
7. **Maintenance.** Maintained by JetBrains, but **documented only as a testing tool**: https://ktor.io/docs/client-testing.html
8. **Licence and cost.** Apache-2.0, free.
9. **Limitations.**
   - No fall-through to a real engine, so it cannot do pass-through.
   - The mode is fixed when the client is built, so switching needs a rebuild or an app restart (Koin singletons).
10. **Complexity.** Very low (about 25 lines).

### 5.2 Option B: delegating "demo routing" `HttpClientEngine`
1. **How it works.** An engine extending `HttpClientEngineBase` wraps the real engine. On every request it checks the demo switch. It answers configured routes from the recordings and delegates everything else to the real engine (or fails closed).
2. **Integration.** It wraps whatever engine is used today: `DemoRoutingEngine(OkHttp.create { preconfigured = … }, recordings, demoSwitch)` in `createKtorfit`, and around `provideEngine()` in `EmilHttpClient`.
3. **Dependencies.** None beyond ktor-client-core.
4. **Fit.** Good.
   - `HttpClientEngineBase` is in Ktor's common code, so it works from KMP `commonMain`.
   - Only reading the asset is platform-specific: `AssetManager` on Android.
5. **Security.**
   - In the current Employee App, crypto, OAuth and signing are OkHttp interceptors **below** the engine, so they never run for demo requests (verified: R4).
   - In the target stack, where those become Ktor plugins (as in `EmilHttpClient`), they **do** run and must be made demo-aware (R5).
   - Fail-closed by default guarantees AC2 for unconfigured requests too.
6. **Performance.** One map lookup per request when demo mode is on, and one boolean read when it is off. No history is kept.
7. **Maintenance.**
   - About 50 lines of our own code.
   - It overrides `execute` and calls `callContext()` and `delegate.execute()`, which are marked `@InternalAPI` (error-level opt-in, "can change without notice"): https://api.ktor.io/ktor-io/io.ktor.utils.io/-internal-a-p-i/index.html
   - This is the same opt-in `MockEngine` itself uses, and the engine contract has been stable from Ktor 2 to 3.5.1.
   - The risk is real but small, and Ktor upgrades would catch it through the unit tests.
8. **Licence and cost.** Our code, plus Ktor (Apache-2.0).
9. **Limitations.**
   - The request-side Ktor plugins run (R5). The real OAuth plugin may refresh tokens at the identity provider outside Ktor (S9).
   - The engine has to forward `supportedCapabilities` (verified with HttpTimeout, B8) and `close()`.
   - Logging above the engine reports demo answers as real responses (R7). Mitigated by the `X-Demo-Recording` header, which shows only at `LogLevel.HEADERS`/`ALL`.
   - Its answers bypass OkHttp-level error mapping, so recorded errors do not become the app's typed exceptions (S12, S13).
   - It sits below Ktor `HttpCache`, so cached live responses can win over recordings after a runtime switch (S7).
10. **Complexity.** Low. After round 2 it is about 120 lines: body, host and header matching, marker header, `no-store`, and buffered pass-through.

### 5.3 Option C: client plugin that short-circuits in `on(Send)`
1. **How it works.** `createClientPlugin { on(Send) { … } }` returns a synthetic `HttpClientCall` built from the request and a recorded `HttpResponseData` instead of calling `proceed()`.
2. **Integration.** `install(DemoSendPlugin)` in each client.
3. **Dependencies.** None.
4. **Fit.** It is a plugin, consistent with `EmilHttpClient`'s plugin style.
5. **Security.** Same as B: request-side plugins still run (R5).
6. **Performance.** Same as B.
7. **Maintenance.** **Weakest.** The `HttpClientCall(client, requestData, responseData)` constructor is `@InternalAPI`, and there is no public way to build a call. That is plugin-pipeline internals, which change more often than the engine contract. Sources:
   - https://github.com/ktorio/ktor/blob/main/ktor-client/ktor-client-core/common/src/io/ktor/client/call/HttpClientCall.kt
   - https://ktor.io/docs/client-custom-plugins.html (every example calls `proceed`)
8. **Licence and cost.** Our code.
9. **Limitations.**
   - The order relative to other `Send` hooks (Ktor `Auth` refresh, `HttpCache`, redirects) depends on install order. That was not tested.
   - The call's coroutine `Job` has to be wired by hand (a compile error during the experiment showed that the obvious way was wrong).
10. **Complexity.** Low code, high subtlety.

### 5.4 Option D: OkHttp application interceptor under the Ktor OkHttp engine
1. **How it works.** An `okhttp3.Interceptor` returns a synthetic `okhttp3.Response` without calling `chain.proceed()`. OkHttp explicitly allows this for application interceptors: https://square.github.io/okhttp/features/interceptors/
2. **Integration.** It must go **before the crypto interceptor** in `OkHttpFactory` / `MApiFactory`'s interceptor list.
   - **[Fact, D5]** Adding it via Ktor's `engine { addInterceptor() }` to a `preconfigured` client appends it *after* the existing interceptors, so the crypto interceptor runs first and fails.
   - **[Fact, S14]** Placed directly **after** `CheckResponseForErrorInterceptor` and before Gzip/crypto, recorded errors get the same typed exceptions as live ones and crypto is still skipped. No other option can do this in today's stack.
3. **Dependencies.** None (OkHttp is already present).
4. **Fit.** It fits the **legacy** stack (it would cover Retrofit too, which no longer counts). It does **not** fit the target stack: it is OkHttp-only, cannot live in KMP `commonMain`, and cannot be used by `EmilHttpClient` on other platforms.
5. **Security.** If placed first, it bypasses crypto, OAuth and signing (D6). Request-side Ktor plugins still run (D7).
6. **Performance.** Synchronous. A simulated delay blocks an OkHttp dispatcher thread (`Thread.sleep`).
7. **Maintenance.** Fully public, stable APIs.
8. **Licence and cost.** Our code, plus OkHttp (Apache-2.0).
9. **Limitations.**
   - Exceptions thrown by interceptors reach Ktor wrapped in `IOException` (R8).
   - It is not "in Ktor" in the sense of the ticket title.
   - The ordering is fragile (D5).
10. **Complexity.** Low.

### 5.5 Option E: repository / data-source fakes behind DI
- Swap each feature's repository for a fake that reads bundled data, via Koin.
- **Rejected:**
  - It is not "through Ktor" (fails R3 and AC1).
  - Every feature needs its own fake.
  - Converters, error mapping and the API contract are not exercised.
  - It does not prove AC2 at the network boundary.

### 5.6 Third-party libraries (all rejected)

| Library | Licence | Why rejected |
|---|---|---|
| OkHttp MockWebServer in the app | Apache-2.0 | "Scriptable web server for testing HTTP clients". It runs a real local socket server inside the app and is OkHttp-only. https://github.com/square/okhttp/tree/master/mockwebserver |
| airbnb/okreplay | Apache-2.0 | Record and replay "tapes" for JUnit and Espresso tests. Low recent activity **[unverified]**. OkHttp-only. https://github.com/airbnb/okreplay |
| Mockinizer | Apache-2.0 | Built on MockWebServer and recommended as `debugImplementation`. Unmocked calls go to the real server. https://github.com/donfuxx/Mockinizer |
| gmazzo/okhttp-client-mock | MIT | The closest concept (an interceptor plus asset helpers), but test-oriented and OkHttp-only, and it adds a dependency for about 50 lines of logic. https://github.com/gmazzo/okhttp-client-mock |
| WireMock on Android | Apache-2.0 | Its own docs call the Android guide "likely no longer applicable". https://wiremock.org/docs/solutions/android/ |

---

## 6. Comparative analysis

Rating scale: **++** clearly meets it · **+** meets it with caveats · **o** neutral · **−** weak · **−−** fails or blocks.
Each rating is backed by the evidence in sections 5 and 7.

| Criteria | A MockEngine swap | B Routing engine | C Send plugin | D OkHttp interceptor | E Repo fakes |
|---|---|---|---|---|---|
| Requirement coverage (AC1–3) | + (all three pass; no pass-through) | ++ (all pass; fail-closed or pass-through) | ++ (all pass) | ++ (all pass when placed first) | −− (not through Ktor) |
| Employee App compatibility, today | + (createKtorfit engine) | ++ (wraps the preconfigured OkHttp engine) | + | + (needs the first slot in MApiFactory) | o |
| Fit with the target Ktor/KMP stack | ++ (common code) | ++ (common code) | + (common, but internal API) | −− (OkHttp-only) | o |
| Security (bypasses crypto and auth for demo calls) | ++ (separate client can omit plugins) | + (bypasses OkHttp layer; Ktor plugins need a demo gate) | + (same as B) | + (only if first; Ktor plugins still run) | + |
| Performance | − (unbounded history) | ++ | ++ | + (blocking delay) | ++ |
| Implementation complexity | ++ (~25 lines) | + (~50 lines) | − (subtle Job and call wiring) | + | −− (per feature) |
| Maintainability / API stability | + (public API, test-only product) | + (`@InternalAPI` engine contract, stable since Ktor 2) | −− (`@InternalAPI` call internals) | ++ (public) | − |
| Scalability (many endpoints, runtime switch) | − (rebuild to switch) | ++ (per-request switch) | ++ | ++ | − |
| Dependencies | − (test artifact in production) | ++ (none) | ++ | ++ | ++ |
| Licensing and cost | ++ Apache-2.0 | ++ | ++ | ++ | ++ |
| Testing support | ++ | ++ (tested on MockWebServer as backend) | + | ++ | + |
| Observability (demo traffic distinguishable) | o | + (`X-Demo-Recording` implemented, S4) | o | o | − |
| Error-contract fidelity, today's stack (typed M-Api exceptions) | − (bypassed) | − (bypassed, S12/S13) | − (bypassed) | ++ (when placed after `CheckResponseForErrorInterceptor`, S14) | − |
| Error-contract fidelity, target Ktor stack (errors mapped in Ktor) | + | ++ (answers pass all Ktor validators) | + | −− (not usable in KMP) | − |

Trade-offs and when an alternative is better:
- **A** is better if demo mode is decided **once at app start** (for example a dedicated demo login), the team accepts a test artifact in production, and demo sessions are short. In that case its "separate client without auth plugins" property is very attractive.
- **D** is better if **error states must be demoed in today's stack** (for example a "session expired" flow driven by a recorded 401), because it is the only option whose recorded errors pass through the app's existing error mapping (S14). It would be replaced once error handling moves into Ktor. It is also the stop-gap if the remaining Retrofit screens must be covered before their migration.
- **C** is never preferable to B: same behaviour, less stable API.

---

## 7. Technical experiments

Branch `feature/GTP-27971-demo-mode-experiments`.
Code is in `app/src/main/java/com/sam/postsdemo/experiments/` (one package per option) and tests mirror it under `src/test`.

### 7.1 What was validated and why
The docs alone could not answer these questions:

| Q | Question |
|---|---|
| V1 | Does each option really deliver a recorded body through Ktorfit plus ContentNegotiation (AC1)? |
| V2 | Is the backend really never contacted, including for unconfigured requests (AC2)? |
| V3 | Is behaviour unchanged when demo mode is off (AC3)? |
| V4 | Can demo mode be switched at runtime? |
| V5 | Does the demo path bypass an OkHttp-level crypto step without a key (today's Employee App), and a Ktor-plugin auth step without a token (target stack)? |
| V6 | What are the option-specific risks (MockEngine history, interceptor order, engine capabilities)? |

### 7.2 Set-up
- **The real app stack:** `HttpClientFactory` (ContentNegotiation, `expectSuccess`) plus Ktorfit plus `SpaceflightNewsApi`.
- **Live backend:** OkHttp `MockWebServer`, whose `requestCount` is the AC2/AC3 proof.
- **Recordings:** the real bundled `assets/demo` files, which are synthetic data.
- **Stand-ins for Employee App components** (in `DemoTestHarness.kt`):
  - `FakeCryptoInterceptor`, an OkHttp interceptor that throws "No shared secret key", like `RFC8188CryptoInterceptor`.
  - `fakeAuthPlugin`, a Ktor `onRequest` plugin that throws "no access token", standing in for `EmilHttpClient`'s `OAuthAuthorizationHeaderPlugin`. **Correction (round 2):** the real plugin is lenient and skips when there is no auth state, so this stand-in was stricter than reality. See S8–S10 in 7.7.

### 7.3 Results
The run on 2026-12-01 passed 43/43 tests: 33 experiment tests plus the 10 app tests from section 4.

| # | Scenario | A | B | C | D |
|---|---|---|---|---|---|
| R1 | AC1: configured request returns the bundled recording via Ktorfit | ✅ | ✅ | ✅ | ✅ |
| R2 | AC2: backend `requestCount == 0`; unconfigured request gets 503 | ✅ | ✅ | ✅ | ✅ |
| R3 | AC3: demo off, live response, `requestCount == 1` | ✅ | ✅ | ✅ | ✅ |
| R3b | Runtime toggle on the same client | ❌ by design (engine fixed at build) | ✅ | ✅ | ✅ |
| R4 | OkHttp crypto (no key) below the answering point is never called | ✅ 0 calls | ✅ 0 calls | ✅ 0 calls | ✅ only if first (D6); ❌ if added via `engine { addInterceptor }` (D5) |
| R5 | Ktor `onRequest` auth plugin without a token | ❌ fails ("no access token"); ✅ if the demo client omits the plugin | ❌ fails | ❌ fails | ❌ fails |
| R6 | Option-specific checks | A6: 200 calls → `requestHistory.size == 200` (unbounded) | B5: pass-through sends unmatched requests live. B8: HttpTimeout accepted (capabilities forwarded) | none | D5 / D6 ordering |

Recording-format tests (`DemoRecordingsTest`, 6 tests):
- query subset matching
- method, path and query mismatch
- recorded 500 and 204
- a missing body file and a missing manifest fail loudly with the file name
- the bundled manifest parses

### 7.4 Observations and unexpected behaviour
- **R5 (most important; refined by S8–S10 in 7.7).** Request-side Ktor plugins run before the Send hook and before the engine, so *no* Ktor-level option can skip them. In the target stack, where the OAuth header, signatures and (later) encryption are Ktor plugins, the demo path needs either:
  - a demo-aware guard in those plugins (skip when the request will be answered by a recording), or
  - a separate demo client without them (A-style).
  
  In today's Employee App this is not a problem, because those steps are OkHttp interceptors below the engine (R4).
- **R7.** Ktor `Logging` (above the engine) logs a demo answer as `RESPONSE: 200 OK FROM: https://api.spaceflightnewsapi.net/...`, which looks identical to live traffic (device run below). Demo responses should carry a marker header (for example `X-Demo-Recording: <file>`), and analytics or metrics should be suppressed in demo mode.
- **R8.** When an OkHttp interceptor throws a non-IO exception, Ktor's OkHttp engine surfaces it as `IOException` (OkHttp async call). The app would then show "No internet connection" for what is really a missing key.
- **R9.** For C, the obvious `executionContext + Job()` does not compile ("Operator '+' on two Job objects is meaningless"). The call `Job` has to be a child `Job(executionContext)`. This shows how easy it is to get internal call wiring subtly wrong.
- **R10.** The test-only `ktor-client-mock` had to move to `implementation` for A, which means a test artifact ships in the APK.

### 7.5 Manual run on the device (option B, debug-only launch flag)
`adb shell am start -n com.sam.postsdemo/.MainActivity --ez demo true` on a Pixel 9 emulator (API 37):

| Condition | Result | Evidence |
|---|---|---|
| Airplane mode, demo on | Feed shows the three `[DEMO]` items | `evidence/experiment-b-demo-airplane.png` |
| Airplane mode, demo off | Request fails with an exception (no network) | `evidence/experiment-b-live-airplane.png` |
| Online, demo off | `RESPONSE: 200` from the live API | logcat |

### 7.6 Limitations of the experiments
- Round 1 used a single GET endpoint and did not test Ktor `Auth`, `HttpCache` or `HttpRedirect`. Round 2 (7.7) closes both gaps for option B. They remain open for A, C and D, which are not recommended.
- The Employee App components were stand-ins, not the real classes. Round 2 replaced the round-1 auth stand-in with one that copies the real `OAuthAuthorizationHeaderPlugin` logic (7.7).
- Nothing ran in the Employee App itself (by design).

### 7.7 Round 2: closing gaps 1 and 2 for option B (2026-12-02)

**Why.**
Round 1 left two gaps:
- B was untested with write requests and uploads (gap 1).
- B was untested with the plugins and error handling of the real stack (gap 2).

Before testing, the Employee App was re-read (read-only) to model gap 2 on what it actually does:
- **[Fact]** `EmilHttpClient` installs `HttpCache`, `HttpTimeout` and its own plugins. There is **no** Ktor `Auth`, `HttpRedirect` customisation, `HttpRequestRetry` or `HttpCallValidator` anywhere in `core`, `emil` or `shared`. Ktor's default redirect-following applies.
- **[Fact]** The real `OAuthAuthorizationHeaderPlugin` (`emil/.../stack/authorization/`) is **lenient**:
  - it returns early when there is no authorization or OAuth is not possible;
  - otherwise it calls `performWithValidTokens`, which refreshes an expired token through **AppAuth's own HTTP client, outside Ktor** (`AuthCodeOAuthAuthorization.kt`).
  - Round 1's stand-in, which threw "no access token", was stricter than the real plugin.
- **[Fact]** `CheckResponseForErrorInterceptor` (`core/.../mapi/stack/`) is installed on the NORMAL, LONG_TIMEOUT and UNAUTHORIZED OkHttp clients (`MApiFactory.kt:72-110`, `OkHttpFactory.kt:66`).
  - It throws typed `HttpException(okhttp3.Response) : IOException` subclasses: `InvalidTokenException` for 401/498, `ServerErrorException` for 500, and so on.
  - Only 200, 208 and 304 pass. A 201 or 204 becomes `UnexpectedHttpResponseCodeException`.
  - Most Ktorfit APIs therefore receive these typed exceptions.

**New code.**
- *Recording format* (`DemoRecordings`): optional `host`, a `requestBody` (JSON compared semantically), `requestBodyContains` (raw substring, for example a multipart file name) and recorded response `headers`. `needsRequestBody()` makes the engine read bodies only when a route for that method and path matches on bodies.
- *Option B*:
  - reads bodies of every `OutgoingContent` type;
  - adds `X-Demo-Recording: <recording>` to every demo answer;
  - adds `Cache-Control: no-store` by default (`forceNoStore`);
  - in pass-through, forwards the buffered body instead of the original content (fix for S3).
- *Tests*:
  - `DemoRoutingEngineBodiesTest` (9) and `DemoRoutingEngineStackTest` (13), both for B;
  - `DemoOkHttpInterceptorErrorContractTest` (2), for D as a comparison;
  - a test-only Ktorfit `DemoWriteApi` (POST/PUT/DELETE/multipart), processed with `kspTest`.
- *Stand-ins added to `DemoTestHarness.kt`*:
  - `FakeAuthState` + `realisticOAuthPlugin`, which copy the real plugin logic;
  - `FakeCheckResponseForErrorInterceptor` + `Fake*Exception`, which copy the real status mapping and exception shape.

**Results.**
67/67 tests pass, lint shows 0 errors, and the device re-check shows the `[DEMO]` feed with airplane mode on.

| # | Gap | Scenario | Result |
|---|---|---|---|
| S1 | 1 | POST JSON body selects the recording by **semantic** JSON equality (manifest key order differs from Ktorfit's) | ✅ recorded 201 decoded. Backend 0 |
| S1b | 1 | A different body selects a different recording (422). A body matching nothing fails closed (503) | ✅ / ✅ |
| S2 | 1 | PUT with a path parameter. DELETE gets a recorded 204 with no body | ✅ Marker header `DELETE /v4/reports/7/` present |
| S2b | 1 | Multipart upload (64 KB file) matched on `filename="report.pdf"` | ✅ Backend 0 |
| S3 | 1 | **Pass-through after reading a one-shot stream body for matching** | ❌→✅ **Bug found:** the backend received **0 bytes**, silently. Fixed by forwarding the buffered body. Test now asserts an intact body and a single `writeTo` |
| S3b | 1 | Pass-through re-sends a multipart body intact. A body is **not read** when no route needs it (stream `writeTo` count 0) | ✅ / ✅ |
| S4 | 2 | Recorded 302 to a configured path is followed and served from recordings | ✅ Backend 0 |
| S4b | 2 | Recorded 302 to **another host** | ✅ Fail-closed 503 (host matching). No DNS lookup |
| S4c | 2 | Demo off: live redirect followed unchanged | ✅ 2 live requests |
| S5 | 2 | `HttpCache` + recording with `Cache-Control: max-age=60`, no `no-store`, then switch demo **off** | ❌ **Demo data served in live mode** from the cache. Backend 0 |
| S6 | 2 | Same with forced `no-store` (now the default) | ✅ Live data after the switch |
| S7 | 2 | Cached **live** response (`max-age=60`), then switch demo **on** | ❌ **Cached live data served instead of the recording.** No network, so AC2 holds, but the recording is ignored. The engine cannot fix this (the cache answers above it) |
| S8 | 2 | Real-style OAuth plugin, no auth state | ✅ Skips silently. Demo works, 0 identity-provider calls |
| S9 | 2 | Real-style OAuth plugin, **logged in with an expired token** | ❌ Demo data returned and backend 0, but **1 refresh call to the identity provider** (outside Ktor) |
| S10 | 2 | Same, with the plugin skipped while demo is on (valid only with fail-closed) | ✅ 0 identity-provider calls |
| S11 | 2 | Ktor `Auth` bearer (future-proofing): recorded 401 | ✅ One refresh. The refresh call goes through the same client, is answered fail-closed, and the final result is 401. Backend 0 |
| S12 | 2 | Live 401 through the error-mapping stand-in | ✅ `FakeInvalidTokenException` (an `IOException`, delivered unwrapped) |
| S13 | 2 | **Recorded 401 in demo mode** with the same client | ❌ **No typed exception.** The error body is decoded as the success DTO, so `JsonConvertException` (not an `IOException`). A live 204 is `UnexpectedHttpResponseCode` but a recorded 204 is a success |
| S14 | 2 | Option D placed after the error interceptor and before crypto (comparison) | ✅ Recorded 401 becomes the **same** typed exception as live. Crypto 0 calls. Recorded 200 decodes normally |

**Observations.**
- **S3** was a real data-loss bug that unit tests with re-readable bodies would never show. Any engine that inspects bodies must buffer once and reuse the buffer.
- **S5/S7**: a runtime switch and a response cache above the engine do not mix. `no-store` fixes the demo→live direction. The live→demo direction needs the cache cleared when demo mode changes, or the switch applied only at client creation (app restart). This affects the target stack (`EmilHttpClient` has `HttpCache`). OkHttp's disk cache is below B and not involved.
- **S9** corrects R5. The real plugin does not *fail* in demo mode, but it can still contact the identity provider. With fail-closed, "skip auth while demo is on" is safe and trivial (S10). With pass-through it is not, because unmatched requests then need real tokens.
- **S12–S14** are the most consequential round-2 finding.
  - The app's error contract lives in OkHttp **below** the Ktor engine, and the typed exceptions require an `okhttp3.Response`.
  - Success recordings behave identically under B. Error recordings do not.
  - D, placed after the error interceptor, preserves the contract. That is the only thing D does better than B, and only until error handling moves into Ktor (`EmilHttpClient`'s comment lists "Exceptions / Error Handling" as missing).
- The `X-Demo-Recording` header is present (asserted in S2), but Ktor `Logging` at `LogLevel.BODY` does not print headers. Use `HEADERS`/`ALL` in debug to see it in logcat.

**Still not tested.**
- `HttpRequestRetry`: not used by the Employee App, but with it fail-closed 503s would be retried.
- `HttpTimeout` in combination with `delayMs`.
- Very large uploads (a full in-memory buffer when a body route exists).
- Concurrent requests during a switch.

---

## 8. Risks and limitations

| Risk | Type | Impact | Mitigation |
|---|---|---|---|
| Recordings with real employee data ship in the APK | Privacy / works council | High | Synthetic or anonymised recordings only. Review gate on `assets/demo`. Answer the Datenschutz questionnaire (Q7). |
| Demo mode reachable in release builds | Security | Medium–High | Ship recordings and the switch only in the agreed build types (Q3). Keep the flag off by default. Never enable through remote config without a decision. |
| Real credentials used while in demo mode | Security | High | Fail-closed default. Demo-aware auth, crypto and signing plugins (R5). No token refresh or key exchange in demo mode. |
| Demo traffic mistaken for real (logs, Dynatrace, crash reports) | Operational | Medium | Marker header (R7). Suppress metrics in demo mode (the DYNATRACE client). |
| `@InternalAPI` engine contract changes in a Ktor upgrade (B) | Maintenance | Low–Medium | Contract tests (this suite) run on every Ktor bump; the change is about 50 lines. |
| Recordings drift from the real API | Maintenance | Medium | Decode recordings with the production DTOs in a unit test (as `DemoRecordingsTest` + R1 do). Optional CI job that re-records from Test. |
| Response caches mix demo and live data after a switch | Correctness | Medium (verified, S5/S7) | Demo→live: `Cache-Control: no-store` on demo answers (implemented, S6). Live→demo: clear Ktor `HttpCache` when demo mode changes, or apply the switch only at client creation. OkHttp's disk cache is below B and not involved. |
| Ktor plugins not designed for demo mode (R5) | Architecture | Medium | With fail-closed: skip sensitive plugins while demo mode is on (S10). With pass-through: a shared "will this request be served from a recording?" check. |
| Identity provider contacted in demo mode by a token refresh outside Ktor (S9) | Security / AC2 | Medium (target stack only; today OAuth is an OkHttp interceptor below B) | Skip the OAuth plugin while demo mode is on (S10). Do not keep a real auth state when entering demo mode (GTP-27635). |
| Recorded errors differ from live errors (S12/S13) | Correctness | Medium–High if error flows are demoed; none for success-only recordings | Choose one (Q10): success-only recordings for now; or map demo errors in Ktor to the same exceptions (needs a synthetic `okhttp3.Response`); or use D placed after `CheckResponseForErrorInterceptor` for today's stack (S14). |
| Engine reads a one-shot body and forwards an empty one (S3) | Data loss | High if missed; fixed | Buffer once and forward the buffer (implemented). Keep the regression test. |
| Non-Ktor traffic (Coil images, WebSocket, legacy Retrofit, UploadWorker) is not covered | Scope | Medium | Out of scope for this ticket; list for GTP-27635 (Q8). |

---

## 9. Recommended solution

**[Recommendation] Option B: a demo routing `HttpClientEngine` that wraps the real engine.**
- It answers configured requests from bundled recordings and is **fail-closed** for unconfigured requests.
- The switch is read per request from the existing feature-flag system.
- Demo responses carry a marker header.

Why B over the others:
1. **It meets all three acceptance criteria**, verified by R1–R3 plus the device run.
2. **It is "in Ktor" and engine-agnostic.** It wraps *any* engine, so it works for `createKtorfit` today (around the preconfigured OkHttp engine) and for `EmilHttpClient`'s `provideEngine()` in KMP `commonMain` later. D cannot do the latter.
3. **It bypasses today's OkHttp security stack for free** (R4): RFC 8188, OAuth and RFC 9421 never see a demo request. No key or token is needed, and nothing goes to the backend.
4. **It can switch at runtime** without rebuilding the Koin singletons, unlike A.
5. **It needs no new dependencies.** There is no test artifact in production and no unbounded history, unlike A.
6. **Its only internal-API exposure is the engine contract**, the same one `MockEngine` relies on. That is more stable than C's call internals and is covered by our tests.

Accepted trade-offs:
- `@OptIn(InternalAPI::class)` on one class.
- Request-side Ktor plugins still run, so the target stack's auth and signature plugins need a demo guard (R5, S9, S10).
- About 120 lines of our own code to maintain, instead of a library.

Round 2 (7.7) **confirms B for success responses**: writes, uploads, redirects, `HttpCache` with `no-store`, and Ktor `Auth`.
It also exposes **one decision the team must make before the POC** (Q10): **must error states be demoed with today's stack?**
- **No** (success-only recordings for now): **B as recommended.** Recorded errors are left out of the first manifests.
- **Yes, later**: B, plus mapping demo errors to the app's exceptions once error handling moves into Ktor.
- **Yes, now**: B for KMP/`EmilHttpClient`, **plus** a D-style interceptor placed after `CheckResponseForErrorInterceptor` for the OkHttp-backed Ktorfit clients (S14). Both adapters share `DemoRecordings`. This costs two code paths until the migration finishes.

Rejected: C (unstable internals, no advantage over B), D (OkHttp-only, ordering-fragile, wrong direction for the migration), E (not through Ktor), all third-party libraries (test-oriented and OkHttp-only).
A stays a valid fallback if the team decides demo mode is chosen only at app start and accepts `ktor-client-mock` in production.

---

## 10. Proposed Employee App integration

None of this has been implemented in the Employee App. It is the proposed shape for the POC.

1. **Module placement.**
   - `DemoRoutingEngine`, `DemoRecordings` (manifest model and matcher) and `UnmatchedPolicy` go in **`:emil` `commonMain`**, next to `EmilHttpClient`.
   - `AssetReader` is `expect`/`actual`. The Android actual uses `AssetManager`.
   - One `@OptIn(InternalAPI::class)`, documented.
2. **Wiring.**
   - `core/.../di/CoreModule.kt` `createKtorfit(...)`: `HttpClient(DemoRoutingEngine(OkHttp.create { preconfigured = mApiFactory.getOkHttpClient(type) }, recordings, demoSwitch))`. This covers NORMAL, ENCRYPTED, UNAUTHORIZED and STATUS Ktorfit APIs.
   - `EmilHttpClient`: wrap `provideEngine()` the same way (EXPERIMENTAL / target stack).
   - The `DYNATRACE` client: do **not** wrap it. Disable metrics reporting in demo mode instead (avoids fake analytics).
   - Koin: `single { DemoRecordings(...) }` and `single<DemoModeSwitch> { ... }`, in alphabetical order (per `docs/context/architecture.md`).
3. **Switch.**
   - New flag `Core.demoMode.enabled` in `core/src/main/assets/featureflags/core.json`: default `false`, with `._qa` / `._dev` overrides as decided (Q3).
   - Exposed in the developer menu (`DeveloperMenuScreen`).
   - `DemoModeSwitch` backed by `FeatureFlags.enabled(...)`, read per request.
   - How a user *enters* demo mode belongs to GTP-27635.
4. **Recordings.**
   - `assets/demo/manifest.json` plus `responses/` in a **build-type-specific source set** of `:intune` (for example `src/qa/assets`, `src/debug/assets`), so release builds ship none (Q3).
   - Synthetic data only.
5. **Security stack interaction.**
   - Today: nothing to change. The OkHttp crypto, OAuth and signing interceptors sit below the engine and are skipped (R4).
   - Target stack: with fail-closed, `OAuthAuthorizationHeaderPlugin`, `SignaturePlugin` and any future crypto plugin skip while `demoSwitch.isEnabled` (S10). This also prevents token refresh at the identity provider (S9). With pass-through they would need a per-request "served from a recording?" check instead.
6. **Error handling, caching and observability.**
   - Responses carry `X-Demo-Recording` (implemented). Use Ktor `Logging` at `HEADERS` or higher in debug to see it.
   - A missing recording surfaces as a clear `DemoRecordingException`, not a generic network error.
   - Fail-closed 503 for unconfigured requests.
   - Recorded errors: see Q10. Do **not** record 4xx/5xx (or 201/204 on NORMAL/LONG_TIMEOUT/UNAUTHORIZED clients) until it is decided, because they would not match live behaviour (S13).
   - `HttpCache` (`EmilHttpClient`): demo answers are `no-store` (implemented). Clear the cache when the demo flag changes (S7).
7. **Docs.**
   - Add a "Demo mode / recordings" section to `docs/context/patterns.md`.
   - Add an ADR for introducing a custom engine (a new pattern, so it needs team agreement per the engineering standards).
8. **Out of reach of the engine.** Coil image loading, the ZeTaP WebSocket, `UploadWorker` and the legacy Retrofit APIs. These are listed for GTP-27635 (Q8).

---

## 11. Proposed POC scope

**Goal:** prove option B inside the Employee App for a small set of real Ktorfit endpoints, without touching production behaviour.

**In scope**
- `DemoRoutingEngine`, `DemoRecordings` and `AssetReader` (expect/actual) in `:emil`, with unit tests.
- Wiring in `CoreModule.createKtorfit` behind `Core.demoMode.enabled` (default off), plus a developer-menu toggle.
- Recordings for **two endpoints**: one NORMAL (for example AppNews) and one **ENCRYPTED** (SickLeave). The encrypted one proves the RFC 8188 bypass with no key.
- Recordings in a qa/debug-only source set.

**Architecture**
```
Ktorfit API → HttpClient(ContentNegotiation) → DemoRoutingEngine ─┬─ demo + configured → bundled recording (X-Demo-Recording)
                                                                  ├─ demo + unconfigured → 503 (fail-closed)
                                                                  └─ demo off → OkHttp engine (preconfigured MApi client, unchanged)
```

**Dependencies:** none new.

**Test scenarios**
1. AC1: demo on → AppNews and SickLeave repositories return the recorded data (unit tests with the real Ktorfit APIs).
2. AC2: demo on → `MockWebServer` backend gets 0 requests, including an unconfigured endpoint (503). On the device: airplane mode plus demo shows data.
3. AC3: demo off → existing repository tests stay green with no changes. Byte-for-byte identical behaviour for live requests (same interceptors, same headers).
4. ENCRYPTED endpoint in demo mode with **no VPN encryption key and no OAuth token** → succeeds, and the crypto and OAuth interceptors are never called.
5. Runtime switch via the developer menu without an app restart. Live data is shown again after switching off (no cache leak), and the recording is shown after switching on (cache cleared).
6. A missing or malformed recording gives a clear error. Recorded errors follow the Q10 decision: either none are recorded, or a recorded 401 produces the same exception as a live 401.
7. Release build: recordings absent and the flag off (APK inspection).
8. SickLeave submit (POST, ENCRYPTED) in demo mode is matched on its JSON body and returns the recorded result. Backend 0.

**Success criteria**
- All eight scenarios pass in CI.
- Kover coverage ≥ 80 % on the new code.
- Lint clean.
- Device evidence (screenshots and logcat) for scenarios 2, 4 and 5.
- The ADR is agreed.

**Out of scope**
- Entering demo mode from login (GTP-27635).
- Coil, the WebSocket, `UploadWorker`, Retrofit and Dynatrace.
- Multipart uploads in the Employee App (proven in post-demo, S2b/S3b; not needed for the two POC endpoints).
- Recording tooling.
- Ktor-plugin auth gating (needed only once `EmilHttpClient` is adopted; design only).

---

## 12. Open questions

| # | Question | For whom |
|---|---|---|
| Q1 | Which requests or endpoints must be "configured" for the first demo flows, and who owns the recordings? | Ticket owner (Dennis Lingl) / PO |
| Q2 | In demo mode, should unconfigured requests **fail closed** (recommended) or pass through to the backend? | PO / security |
| Q3 | Which build types may contain demo mode and recordings? Only debug/qa, or also alpha/beta/release? | PO / release mgmt |
| Q4 | How is demo mode entered (developer menu, login, flag profile)? Does it bypass login? (GTP-27635) | PO |
| Q5 | Does "through Ktor" have to be literal (engine or plugin), or is "for Ktor requests" enough? B satisfies both. | Ticket owner |
| Q6 | Is `EmilHttpClient` (Ktor plugins for auth and signatures) the agreed target stack? This affects R5 work. | Android team / architect |
| Q7 | Data protection and works council: must recordings be synthetic? Who signs off? (The ticket fields are empty.) | Datenschutz / Betriebsrat contact |
| Q8 | Are images, WebSocket (ZeTaP), uploads and Dynatrace in scope for the demo-mode epic? | PO |
| Q9 | Is one `@OptIn(InternalAPI::class)` acceptable under team rules (ADR)? | Android team |
| Q10 | Must demo mode show **error states** (expired session, server error) with today's OkHttp-based error handling? This decides B alone vs B plus a D-style adapter (section 9, S12–S14). | PO / QA lead |
| Q11 | Must demo mode switch **at runtime**, or is an app restart acceptable? A restart avoids the `HttpCache` mixing in S7. | PO / Android team |
