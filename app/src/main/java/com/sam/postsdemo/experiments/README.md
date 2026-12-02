# GTP-27971 demo-mode experiments

These are isolated experiments, not production code. Each approach has its own package and its own tests, and none depends on another.
The only shared code is `common/` (recording format, asset lookup, demo switch).
The app's default wiring (`di/ServiceLocator`) does not use any of them.

| Package | Approach |
|---|---|
| `mockengine` | A: choose Ktor `MockEngine` instead of OkHttp when demo mode is on |
| `routingengine` | B: delegating `HttpClientEngine` that answers demo routes and delegates the rest |
| `sendplugin` | C: Ktor client plugin that short-circuits in `on(Send)` |
| `okhttpinterceptor` | D: OkHttp application interceptor added through the Ktor OkHttp engine config |

Results are in `docs/research/GTP-27971-demo-mode-research.md`, section 7.
