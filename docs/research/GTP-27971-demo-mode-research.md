# GTP-27971: Ktor mock responses for demo mode (technical research)

| | |
|---|---|
| Ticket | GTP-27971, "IA: [Android] Add Ktor mock-response support for demo mode" (Epic, status Funnel) |
| Parent | GTP-27635, "IA: [Android] Demo Mode" |
| Target app | Employee App (`app-android`, Android/KMP, Ktor 3.5.1, Ktorfit 2.7.5, Koin) |
| Playground | `post-demo` (this repo) |
| Status | Research in progress. **No POC yet; the decision gate comes first.** |

Notation used throughout:
- **[Fact]**: verified in code or in official docs (with a reference).
- **[Assumption]**: believed true but not verified.
- **[Recommendation]**: an opinion.

---

## 1. Executive summary

_To be written at the end of the investigation._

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

_In progress._

---

## 6. Comparative analysis

_In progress._

---

## 7. Technical experiments

_In progress._

---

## 8. Risks and limitations

_In progress._

---

## 9. Recommended solution

_Pending the experiments._

---

## 10. Proposed Employee App integration

_Pending._

---

## 11. Proposed POC scope

_Pending._

---

## 12. Open questions

See 2.9. Further questions will be added as the investigation proceeds.
