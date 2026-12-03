# GTP-27971: Demo mode with saved answers in Ktor (research)

| | |
|---|---|
| Ticket | GTP-27971, "IA: [Android] Add Ktor mock-response support for demo mode" |
| Parent | GTP-27635, "IA: [Android] Demo Mode" |
| Target app | Employee App (`app-android`) |
| Practice app | `post-demo` (this repo) |
| Status | Research done (2026-12-02). Waiting for two team decisions. **No POC started.** |

Labels used below: **[Fact]** = checked in code or official docs. **[Assumption]** = believed but not checked. **[Recommendation]** = our opinion.

### Words used in this document

| Word | Meaning |
|---|---|
| Ktor | The library the app uses to send network requests. |
| Ktorfit | A layer on top of Ktor that lets us describe an API as a Kotlin interface. |
| OkHttp | A lower-level network library. Ktor uses it underneath on Android. |
| Engine | The part of Ktor that actually sends a request. |
| Plugin | An add-on that runs inside Ktor for every request (for example: add the login token). |
| Interceptor | The same idea as a plugin, but inside OkHttp, one layer lower. |
| Recording / sample answer | A saved server answer, stored as a file inside the app. |
| Manifest | One settings file that lists which request gets which sample answer. |
| Fail-closed | In demo mode, a request without a sample answer is blocked instead of sent to the backend. |
| KMP | Kotlin Multiplatform: shared code for Android and iOS. The app's networking is moving there. |

---

## 1. Summary

**The problem.** The Employee App only works when it can reach the real backend. Developers and testers are blocked when the backend is down, needs an account, or returns changing data.

**What the ticket asks for.**
1. In demo mode, selected requests get saved sample answers that ship inside the app, through Ktor.
2. Those requests never reach the backend.
3. With demo mode off, nothing changes.

**What we did.**
- Moved the practice app `post-demo` from Retrofit to Ktor, set up like the Employee App (section 4).
- Studied the Employee App without changing it (section 3).
- Compared five approaches and five ready-made libraries (sections 5–6).
- Built four approaches and tested them: 67 automated tests, plus a run on a phone emulator (section 7).
- Built every benefit of the chosen option B into the running app, including an on-screen demo switch, and tested each one: 76 tests in total (section 7.4).

**[Recommendation] Option B: a "demo switch" engine inside Ktor.** It sits in front of the real network. In demo mode it answers from the sample files, or blocks the request. With demo mode off, it passes every request on unchanged.
- It meets all three ticket rules.
- It works in today's app and in the shared KMP code the app is moving to.
- It needs no new library.
- In today's app, it skips the encryption and login steps for demo requests, so demo users need no key or token.

**What to watch out for.**
- **Error answers** (for example "session expired") do not show the app's usual error in today's app (section 7.3). → Decision Q1.
- **The response cache** can show old real data after demo mode is switched on (section 7.3). → Decision Q2.
- In the future setup, where login runs inside Ktor, the login step must be skipped in demo mode, or it may contact the login server (section 7.3).
- Option B uses one "internal" Ktor feature that could change in a future Ktor version.

**Next step.** The team answers Q1 and Q2 (section 12). Then we run the POC in section 11.

---

## 2. Requirements

### 2.1 From the ticket
> As an Android developer or QA engineer, I want Ktor requests to use recorded responses in demo mode, so that app flows can run without live backend services.

Acceptance criteria (word for word):
1. In demo mode, configured requests return their bundled recorded responses through Ktor.
2. The configured demo requests do not reach live backend services.
3. Requests outside demo mode continue to use the existing network behaviour.

### 2.2 What this means in practice
- There is a demo mode, and a list (the manifest) of which requests it covers.
- The sample answers are packed inside the app, not downloaded.
- The solution lives in Ktor.
- Demo requests make no connection to the backend at all.
- With demo mode off, the app behaves exactly as before.
- Users of this feature: Android developers and QA.

### 2.3 Security and privacy
- Anyone can unpack an app file. **Sample answers must not contain real employee data, tokens, keys or private URLs.**
- Demo mode must never use real login tokens or encryption keys, and must not refresh tokens.
- The ticket's data-protection and works-council fields are empty. Real recorded data would need their approval.

### 2.4 Special cases to handle
- A request with no sample answer while demo mode is on: block it or send it to the backend?
- Same address, different search parameters or request bodies.
- Saved error answers (4xx/5xx) and empty answers (204).
- Encrypted requests: the sample must be plain text, so demo mode must answer *before* the encryption step.
- Login and token refresh must not run in demo mode.
- Traffic that does not go through Ktor's normal path: images, file uploads, live updates (WebSocket), analytics.
- Turning demo mode on and off while the app runs.
- A short fake delay, so loading screens are visible.
- A sample file that is missing, broken, or out of date with the real API.

### 2.5 Not clear from the ticket
See section 12 for the full list. The main ones: which requests are covered, what happens to the rest, which app builds get demo mode, and how a user turns it on.

---

## 3. How the Employee App works today

All facts were read from `app-android`, branch `dev`, commit `dbf69b060`. Nothing was changed.

### 3.1 Network setup
- **[Fact]** Versions: Ktor 3.5.1, Ktorfit 2.7.5, kotlinx.serialization 1.11.0, OkHttp 5.4.0.
- **[Fact]** Six Ktorfit clients are created in `core/.../di/CoreModule.kt:143-235`: NORMAL, ENCRYPTED, UNAUTHORIZED, STATUS, DYNATRACE and EXPERIMENTAL. Each wraps a ready-made OkHttp client. Ktor itself only adds JSON reading.
- **[Fact]** Ktorfit APIs include AppNews, Blocklist, Absences, SickLeave (encrypted), CashExpenses and MitFibern.
- **[Fact]** `EmilHttpClient` (`emil/src/commonMain/.../stack/EmilHttpClient.kt`) is a new shared (KMP) Ktor client. It does login, signing and other steps as **Ktor plugins**, and has a response cache (`HttpCache`). Nobody uses it yet. **[Assumption]** This is where the app is heading.
- About 25 older APIs still use Retrofit. They are being moved to Ktor and are **out of scope**.

### 3.2 What happens to every request today (inside OkHttp)
**[Fact]** Built in `OkHttpFactory.kt` and `MApiFactory.kt`. In order:
1. Error check (`CheckResponseForErrorInterceptor`): turns 401, 500 and so on into the app's own error types. Only 200, 208 and 304 count as success.
2. Compression.
3. **Encryption** (`RFC8188CryptoInterceptor`, ENCRYPTED client only). Fails if the device has no key yet.
4. Standard headers and config checks.
5. **Login token** (`OAuthAuthorizationHeaderInterceptor`). Fails if there is no token.
6. Signing and signature checks.

**What this means for demo mode:** a demo user with no login and no key would fail at steps 3 and 5. So the demo answer must be given **before** these steps run.

### 3.3 Login
- **[Fact]** Login uses AppAuth with Entra ID. Expired tokens are refreshed in `AuthCodeOAuthAuthorization.performWithValidTokens`, using AppAuth's own network calls, not Ktor.
- **[Fact]** The new Ktor login plugin skips quietly when nobody is logged in. If someone *is* logged in with an expired token, it refreshes the token first.

### 3.4 Settings, builds and tests
- **[Fact]** Feature flags are JSON files in the app's assets, with per-stage overrides, and can be changed in the developer menu. They are available before the network clients are created.
- **[Fact]** The network clients are created once and kept for the app's lifetime. So a switch read only at creation time needs an app restart to change.
- **[Fact]** The shipped app module is `:intune`. Its builds are release, debug, alpha, beta, nightly and qa, all published to Google Play tracks.
- **[Fact]** Tests use JUnit4, mockk, MockWebServer and Ktor's `MockEngine`. Coverage uses Kover.
- **[Fact]** There is no demo mode anywhere in the app today.

---

## 4. Moving post-demo to Ktor

Branch `feature/GTP-27971-ktor-migration` ([PR #1](https://github.com/911samuel/post-demo/pull/1)). Goal: Ktor as the only network library, set up like the Employee App, with no change in behaviour.

| Area | Before | After |
|---|---|---|
| API | Retrofit | Ktorfit, same function signature |
| Network | OkHttp directly | Ktor, with OkHttp underneath |
| JSON | Moshi | kotlinx.serialization |
| HTTP errors | Retrofit's `HttpException` | Ktor's `ResponseException` (same message to the user) |
| Images | Coil with OkHttp | Coil with Ktor |
| Tests | Template placeholders | 10 real tests (repository and ViewModel) |

- Versions match the Employee App, not the newest ones, so the experiments behave like the real app.
- Retrofit and Moshi are fully removed.

**Checked on 2026-12-01:** build, 10/10 tests and lint pass (0 errors). On the emulator the feed loads, pull-to-refresh works, and airplane mode shows the "No internet connection" screen. Screenshots: `evidence/migration-01-feed.png`, `evidence/migration-02-offline-error.png`.

**Things we found on the way:**
- Lint was already broken on `main` because a test dependency was missing its version. Fixed in its own commit.
- Ktor's logging showed nothing on the device until it was set to `Logger.ANDROID`.
- We also fixed an old bug where cancelling a screen's request was treated as an error.

---

## 5. The options

### 5.1 Where a request can be answered without the network

```
App asks for data (Ktorfit)
  └─ Ktor plugins (login token, request id, signing …)   ← always run, for every option below
     └─ Ktor "send" step                                   ← option C answers here
        └─ Ktor engine                                     ← options A and B answer here
           └─ OkHttp interceptors (error check, encryption) ← option D answers here
              └─ OkHttp login and signing, then the network
```

Everything **below** the answering point is skipped. Everything **above** it still runs. That is the most important difference between the options.

All options share the same sample format: a manifest (`assets/demo/manifest.json`) that lists each request (method, path, optional parameters or body) with its answer file, status code and delay.

### 5.2 Option A: swap in Ktor's test fake (`MockEngine`)
- **How:** in demo mode, build the client with Ktor's `MockEngine`, which answers from the samples.
- **Good:** very little code (about 25 lines); shared KMP code; a separate demo client can leave out login and encryption entirely.
- **Bad:**
  - `ktor-client-mock` is a **testing library** that would ship in the app.
  - It keeps **every request in memory forever**. We confirmed it: after 200 calls, 200 entries.
  - It cannot pass requests on to the real network.
  - Switching demo mode needs a new client, which in practice means an app restart.

### 5.3 Option B: a demo switch engine (recommended)
- **How:** a small engine wraps the real one. For each request it checks: is demo mode on? Is there a sample? Then it answers with the sample, blocks the request, or hands it to the real engine.
- **Good:**
  - Shared KMP code, so it works for today's clients and for `EmilHttpClient` later.
  - No new library and no memory growth.
  - Can be switched at any time, checked on every request.
  - In today's app, encryption, login and signing (all in OkHttp, below it) are skipped.
- **Bad:**
  - It uses Ktor's engine contract, which Ktor marks `@InternalAPI` ("may change"). `MockEngine` relies on the same contract, and it has stayed the same from Ktor 2 to 3.5.1. Our tests would catch a change.
  - Ktor plugins above it still run, so future Ktor login and signing plugins must skip demo mode.
  - Its error answers skip the app's OkHttp error check (see 7.3).
  - The Ktor response cache sits above it (see 7.3).
- **Size:** about 120 lines.

### 5.4 Option C: a Ktor plugin that stops the request
- **How:** a plugin catches the request at the "send" step and returns the sample.
- **Bad:** same result as B, but it needs Ktor internals that change more often. Getting it right was tricky: the obvious code did not even compile.

### 5.5 Option D: an OkHttp interceptor
- **How:** an OkHttp interceptor returns the sample instead of calling the network. OkHttp officially allows this.
- **Good:** only public, stable code. **If placed right after the error check**, saved error answers turn into the same app errors as real ones. No other option can do that today.
- **Bad:**
  - Android-only, so it does not work in the shared KMP code.
  - It must be in exactly the right place in the list. Added the easy way through Ktor, it lands *after* encryption, and fails.
  - Strictly, it is not "in Ktor" as the ticket asks.

### 5.6 Option E: fake repositories
- **How:** replace each feature's data class with a fake.
- **Rejected:** does not go through Ktor, needs work for every feature, and does not prove that the network is never used.

### 5.7 Ready-made libraries (all rejected)

| Library | Why not |
|---|---|
| OkHttp MockWebServer | Runs a real test server inside the app. Made for tests, OkHttp-only. |
| airbnb/okreplay | Record and replay for tests. OkHttp-only. |
| Mockinizer | Built on MockWebServer, meant for debug builds only. |
| gmazzo/okhttp-client-mock | Closest idea, but made for tests and OkHttp-only. A dependency for about 50 lines of logic. |
| WireMock on Android | Its own docs say the Android guide is probably outdated. |

---

## 6. Side-by-side comparison

`++` very good · `+` good, with caveats · `o` neutral · `−` weak · `−−` blocks it

| | A Test fake | **B Demo engine** | C Plugin | D OkHttp interceptor | E Fake repos |
|---|---|---|---|---|---|
| Meets the 3 ticket rules | + | ++ | ++ | ++ (if placed right) | −− |
| Works in today's app | + | ++ | + | + | o |
| Works in shared KMP code | ++ | ++ | + | −− | o |
| Skips encryption and login for demo requests | ++ | + | + | + | + |
| Speed and memory | − | ++ | ++ | + | ++ |
| Effort | ++ | + | − | + | −− |
| Safe across Ktor updates | + | + | −− | ++ | − |
| Switch on and off while running | − | ++ | ++ | ++ | − |
| No new library | − | ++ | ++ | ++ | ++ |
| Error answers look like today's | − | − | − | ++ | − |
| Error answers in the future Ktor setup | + | ++ | + | −− | − |

**When another option is better:**
- **A**, if demo mode is chosen once at app start and a testing library in the app is acceptable.
- **D**, if error screens must be demoed **in today's app**. It would be replaced once error handling moves into Ktor.
- **C** is never better than B.

---

## 7. Experiments

Branch `feature/GTP-27971-demo-mode-experiments` ([PR #2](https://github.com/911samuel/post-demo/pull/2)). Code: `app/src/main/java/com/sam/postsdemo/experiments/`, one folder per option. Tests are in the same folders under `src/test`.

### 7.1 How we tested
- **The app's real setup:** Ktor, Ktorfit and the real API interface.
- **A fake backend:** OkHttp `MockWebServer`. Its request counter proves rule 2 (0 requests) and rule 3 (1 request).
- **The real sample files** from `app/src/debug/assets/demo` (made-up data, debug builds only).
- **Copies of Employee App parts:** a fake encryption step that fails without a key, a login plugin that copies the real one's logic, and an error check that copies the real status-to-error mapping.

### 7.2 Round 1: all options (2026-12-01)

| Check | A | B | C | D |
|---|---|---|---|---|
| Rule 1: sample answer reaches the screen | ✅ | ✅ | ✅ | ✅ |
| Rule 2: backend gets 0 requests; unknown request blocked | ✅ | ✅ | ✅ | ✅ |
| Rule 3: demo off works like before | ✅ | ✅ | ✅ | ✅ |
| Switch on and off without rebuilding | ❌ | ✅ | ✅ | ✅ |
| Encryption step (no key) is skipped | ✅ | ✅ | ✅ | ✅ only if placed first |
| Memory | ❌ grows forever | ✅ | ✅ | ✅ |

**On the emulator** (option B, airplane mode): demo on shows the three `[DEMO]` items; demo off fails as expected. Screenshots: `evidence/experiment-b-demo-airplane.png`, `evidence/experiment-b-live-airplane.png`.

**What surprised us:**
- Ktor plugins above the answering point always run, for every option. Today that does not matter, because login and encryption are in OkHttp. In the future Ktor setup it does.
- Ktor's log shows demo answers exactly like real ones. We added a marker header, `X-Demo-Recording`, to tell them apart. It shows only at log level `HEADERS` or `ALL`.
- When an OkHttp interceptor fails, Ktor reports it as a network error. The user would see "No internet connection" for a missing key.

### 7.3 Round 2: harder cases for option B (2026-12-02)

| Check | Result | What it means |
|---|---|---|
| POST with a JSON body | ✅ Matched by content, even with keys in a different order | Forms can be demoed |
| Different body → different sample; unknown body → blocked | ✅ | |
| PUT and DELETE | ✅ | |
| File upload (64 KB) matched by file name | ✅ | |
| Request passed on to the real backend after its body was read | ❌ → ✅ **Bug:** the backend got an empty body. Fixed by keeping a copy of the body. | A test now guards it |
| Body is read only when a sample needs it | ✅ | No extra work for normal requests |
| Redirect inside the samples | ✅ | |
| Redirect to another server | ✅ Blocked | Samples should include the server name |
| Cache: demo on → off | ❌ → ✅ Sample data showed in normal mode. Fixed: sample answers are marked "do not cache". | |
| Cache: normal → demo on | ❌ Old real data shown instead of the sample. Backend not contacted, but the sample is ignored. | The engine cannot fix this. Clear the cache on switch, or restart (Q2) |
| Login plugin, nobody logged in | ✅ Skips quietly | |
| Login plugin, logged in with expired token | ❌ One call to the login server, even in demo mode | Skip the login plugin while demo mode is on (tested: 0 calls). Safe only when unknown requests are blocked |
| Ktor's own login plugin with a saved 401 | ✅ Stays inside demo mode | |
| Saved 401 in demo mode | ❌ A JSON reading error instead of the app's "invalid token" error. A saved 204 is a success, while a real 204 is an error. | Decision Q1 |
| Option D after the error check (for comparison) | ✅ Same error as a real 401; encryption still skipped | The one thing D does better |

**Total:** 67/67 tests pass, lint has 0 errors, and the emulator still shows the `[DEMO]` feed in airplane mode.

**Correction to round 1:** in round 1 our fake login plugin threw an error when there was no token. The real plugin is gentler: it skips. The real risk is the token refresh described above.

### 7.4 Round 3: every benefit of option B, in the running app (2026-12-03)

Goal: every benefit we claim for B is built into post-demo and has a test. No benefit is only a claim.

| Benefit we claim for B | In the app | Proved by |
|---|---|---|
| Rule 1: configured request gets its sample through Ktor | ✅ | `DemoRoutingEngineTest` (AC1); emulator |
| Rule 2: nothing reaches the backend; unknown requests blocked (503) | ✅ | `DemoRoutingEngineTest` (AC2); emulator in airplane mode |
| Rule 3: demo off works like before | ✅ | `DemoRoutingEngineTest` (AC3); emulator |
| **Switch on and off while the app runs** | ✅ **new:** a "Demo mode" switch at the top of the screen (debug builds only). It flips the switch and reloads the list; old posts are cleared first, and a newer load cancels an older one, so live and demo data never mix (found in review: a slow demo answer could overwrite live data after a fast toggle) | `PostsViewModelTest` (5 new tests, one for the fast toggle); emulator: live → demo → live with no restart |
| Encryption and login in OkHttp are skipped | ✅ (engine below Ktor) | `DemoRoutingEngineTest` (fake encryption step never runs) |
| **Works in shared KMP code** | ✅ **new:** engine and sample reader import only Ktor, kotlinx and Kotlin. Fixed one JVM-only use: `@Volatile` now comes from `kotlin.concurrent` | `DemoRoutingEngineBenefitsTest` (fails on any `java.`/`android.` use; it caught the `@Volatile`) |
| **No memory growth** | ✅ | `DemoRoutingEngineBenefitsTest`: the engine has no list or map fields; 200 demo calls, backend 0 |
| **Fake delay so loading screens show** | ✅ (400 ms from the manifest) | `DemoRoutingEngineBenefitsTest`: call takes ≥ 400 ms |
| **No sample files in release builds** | ✅ **new:** samples moved to `app/src/debug/assets/demo` | `DemoRoutingEngineBenefitsTest`; release APK checked: 0 sample files (debug APK: 2) |
| Marker header `X-Demo-Recording` | ✅ | `DemoRoutingEngineStackTest`, `DemoRoutingEngineBodiesTest` |
| Samples are "do not cache" | ✅ | `DemoRoutingEngineStackTest` |
| POST/PUT/DELETE, body matching, uploads, redirects | ✅ | `DemoRoutingEngineBodiesTest`, `DemoRoutingEngineStackTest` |
| Clear error for a missing sample file | ✅ | `DemoRecordingsTest` |
| Login plugin skipped in demo mode (future setup) | ✅ in tests (post-demo has no login) | `DemoRoutingEngineStackTest` |
| No new library | ✅ B uses only Ktor | Code review (`ktor-client-mock` is there only for option A) |

**Total:** 76/76 tests pass, lint has 0 errors, debug and release builds pass. Emulator screenshots: `evidence/toggle-01-live.png` to `toggle-04-back-to-live.png`.

**How to check it yourself:** install the debug build (`./gradlew installDebug`), open the app, and flip **Demo mode** at the top. On: three `[DEMO]` articles, even in airplane mode. Off: live articles, or "No internet connection" in airplane mode.

**Limits:** "works in KMP" is proved by checking the code uses no Android or Java APIs, not by compiling it for iOS. Post-demo has no response cache, so the cache problem in 7.3 (Q2) does not show here; the Employee App will need to clear `HttpCache` when the switch changes.

**Not tested yet:** automatic retries (the app does not use them today), timeouts combined with the fake delay, very large uploads (the body is kept in memory when a sample needs it), and switching modes while a request is running inside the engine (the screen now discards the old answer, see 7.4, but the engine finishes that request in the old mode).

**Limits of all tests:** they ran in post-demo with copies of Employee App parts, not the real classes. Nothing ran inside the Employee App.

---

## 8. Risks

| Risk | How serious | What to do |
|---|---|---|
| Real employee data in the sample files | High | Made-up data only; review changes to `assets/demo`; get data-protection sign-off (Q7) |
| Demo mode reachable in release builds | Medium–High | Ship samples and the switch only in agreed builds (Q5); off by default |
| Real tokens or keys used in demo mode | High | Block unknown requests; skip login, encryption and signing while demo is on |
| Error answers differ from real ones | Medium–High if error screens are demoed | Decide Q1; until then save only successful answers |
| Login server contacted in demo mode (future Ktor setup) | Medium | Skip the login plugin in demo mode; don't keep a real login when entering demo mode |
| Cache mixes demo and real data | Medium | Samples are "do not cache" (done); clear the cache on switch or restart (Q2) |
| Demo traffic mistaken for real (logs, analytics) | Medium | Marker header (done); turn off analytics in demo mode |
| Samples go out of date with the real API | Medium | A unit test reads every sample with the real data classes; optionally re-record from the Test environment in CI |
| Ktor changes its engine contract | Low–Medium | Our tests run on every Ktor update; the code is small |
| Empty body sent when passing a request on | High if missed; fixed | Keep the regression test |
| Images, live updates, uploads and Retrofit not covered | Medium | Out of scope; list for GTP-27635 (Q8) |

---

## 9. Recommendation

**[Recommendation] Option B: a demo switch engine that wraps the real Ktor engine.**
- Requests with a sample get the sample. Other requests are blocked.
- The switch is read on every request, from the app's feature flags.
- Demo answers carry the `X-Demo-Recording` header.

**Why B:**
1. It meets all three ticket rules (tested and seen on the emulator).
2. It lives in Ktor and works with any engine, so it fits today's clients and the shared KMP client later. D cannot do that.
3. In today's app it skips encryption, login and signing for free.
4. It can be switched at any time, unlike A.
5. No new library and no memory growth, unlike A.
6. Its one "internal" Ktor dependency is the same one `MockEngine` uses, which is more stable than C's.

**What we accept:** one `@OptIn(InternalAPI::class)`, a demo check in future Ktor login and signing plugins, and about 120 lines of our own code.

**The decision that shapes the POC (Q1): must demo mode show error screens in today's app?**
- **No** *(recommended for the POC)*: B alone. Save only successful answers.
- **Yes, later:** B now. Add error handling once the app's error handling moves into Ktor.
- **Yes, now:** B plus a D-style interceptor right after the error check, until the move is done. Both read the same sample files, but it is two pieces of code to maintain.

**Rejected:** C (fragile internals, no gain over B), D as the main path (Android-only, order-sensitive), E (not through Ktor), all ready-made libraries (made for tests, OkHttp-only). A remains a backup if demo mode is only ever chosen at app start.

### 9.1 What about automated tests? MockEngine is fine there

Rejecting A is about **demo mode inside the app**, not about tests. In test code, MockEngine's weaknesses do not matter: it is a test library used in tests, a test lasts seconds so its request history does not grow (and is useful for checking which requests were made), and tests should not reach the real network anyway. **[Fact]** The Employee App's tests already use `MockEngine` and `MockWebServer`.

**[Recommendation]** Use the right tool for each job:

| Job | Tool | Why |
|---|---|---|
| Demo mode in the app (QA and devs, by hand) | **B** | Not a test library, switches at runtime, flat memory, blocks unknown requests |
| UI tests of one screen's states (loading, empty, error, edge inputs) | **MockEngine**, in test code | Answers written inline per test, request history to assert on, existing pattern |
| UI tests that check demo mode itself (smoke tests of whole flows) | **B, switched on** | Tests exactly what QA uses; just turn the flag on, no change to how clients are created |
| UI tests of error screens in today's app | **MockWebServer** | Keeps the full OkHttp chain, including the error check. MockEngine skips it, like B (Q1) |

**Share the sample files.** `DemoRecordings` does not care which engine reads it: in post-demo, option A's MockEngine and option B already read the same manifest. Tests and demo mode can use one set of recorded answers, so there is one thing to keep up to date.

---

## 10. How it would fit into the Employee App

Nothing here has been built in the Employee App. This is the plan for the POC.

1. **Where the code goes:** `DemoRoutingEngine` and `DemoRecordings` in `:emil` shared code, next to `EmilHttpClient`. Reading the sample files is the only Android-specific part.
2. **Wiring:**
   - In `CoreModule.createKtorfit`, wrap the OkHttp engine with the demo engine. That covers the NORMAL, ENCRYPTED, UNAUTHORIZED and STATUS clients.
   - Wrap `EmilHttpClient`'s engine the same way.
   - Do **not** wrap the DYNATRACE client. Turn analytics off in demo mode instead.
3. **Switch:** a new feature flag `Core.demoMode.enabled`, off by default, shown in the developer menu, and read on every request. Flipping it clears the old screen data and reloads, as the post-demo toggle does (section 7.4). How a user turns it on is part of GTP-27635.
4. **Sample files:** in a debug/qa-only folder of `:intune`, so release builds contain none (post-demo does this with `src/debug/assets`, section 7.4). Made-up data only.
5. **Login, encryption and signing:**
   - Today: nothing to change. They are in OkHttp and are skipped.
   - Future Ktor setup: the login, signing and encryption plugins skip while demo mode is on.
6. **Errors, cache and logs:**
   - Save no error answers until Q1 is decided. On the NORMAL, LONG_TIMEOUT and UNAUTHORIZED clients this includes 201 and 204.
   - Samples are "do not cache". Clear `HttpCache` when the switch changes.
   - A missing sample file gives a clear error with the file name.
7. **Docs:** a "Demo mode" section in `docs/context/patterns.md`, and an ADR, because a custom engine is a new pattern.
8. **Not covered by the engine:** images (Coil), live updates (WebSocket), `UploadWorker` and the older Retrofit APIs.

---

## 11. POC plan

**Goal:** prove option B inside the Employee App for two real endpoints, without changing normal behaviour.

**In scope**
- `DemoRoutingEngine` and `DemoRecordings` in `:emil`, with unit tests.
- Wiring in `CoreModule.createKtorfit` behind the flag (off by default), plus a developer-menu toggle.
- Samples for two endpoints: **AppNews** (normal) and **SickLeave** (encrypted, which proves the encryption step is skipped).
- Samples only in debug/qa builds.

```
Ktorfit API → Ktor → Demo engine ─┬─ demo on, sample exists   → sample answer
                                  ├─ demo on, no sample       → blocked (503)
                                  └─ demo off                 → real OkHttp network, unchanged
```

**Test cases**
1. Demo on: AppNews and SickLeave show the sample data.
2. Demo on: the fake backend gets 0 requests, including for a request without a sample. On a device: airplane mode plus demo shows data.
3. Demo off: all existing tests pass unchanged.
4. SickLeave in demo mode with **no key and no login token** works, and encryption and login never run.
5. Switch in the developer menu without a restart: real data after switching off, sample data after switching on.
6. A missing or broken sample gives a clear error. Error answers follow the Q1 decision.
7. Release build: no sample files and the flag off (check the app file).
8. Submitting a sick-leave request (POST, encrypted) in demo mode is matched by its body and gets the sample answer. Backend 0.

**Done when:** all eight pass in CI, coverage on new code is at least 80 %, lint is clean, device screenshots exist for cases 2, 4 and 5, and the ADR is agreed.

**Out of scope:** turning demo mode on from the login screen (GTP-27635), images, WebSocket, `UploadWorker`, Retrofit, analytics, file uploads in the Employee App, a recording tool, and changes to the future Ktor login plugin (design only).

---

## 12. Open questions

The first two decide the shape of the POC.

| # | Question | Who decides |
|---|---|---|
| **Q1** | **Must demo mode show error screens (for example "session expired") in today's app?** No → option B alone. Yes → B plus an OkHttp interceptor for now (section 9). | PO / QA lead |
| **Q2** | **Must demo mode turn on and off while the app runs, or is a restart OK?** A restart avoids the cache problem in 7.3. | PO / Android team |
| Q3 | Which requests get samples first, and who keeps them up to date? | Ticket owner / PO |
| Q4 | In demo mode, should requests without a sample be blocked (recommended) or sent to the backend? | PO / security |
| Q5 | Which builds may include demo mode: only debug and QA, or also alpha, beta and release? | PO / release management |
| Q6 | How does a user turn demo mode on, and does it skip login? (GTP-27635) | PO |
| Q7 | Must the sample data be made up? Who signs off on data protection and the works council? | Data protection / works council |
| Q8 | Are images, live updates (WebSocket), uploads and analytics part of demo mode? | PO |
| Q9 | Is `EmilHttpClient` (login and signing as Ktor plugins) the agreed future setup? | Android team / architect |
| Q10 | Is one `@OptIn(InternalAPI::class)` acceptable (needs an ADR)? | Android team |
| Q11 | Does "through Ktor" mean inside the engine or a plugin, or just "for Ktor requests"? Option B satisfies both. | Ticket owner |
