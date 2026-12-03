# GTP-27971 demo-mode experiments

These are isolated experiments, not production code. Each approach has its own package and its own tests, and none depends on another.
The only shared code is `common/` (recording format, asset lookup, demo switch).
The app's wiring (`di/ServiceLocator`) uses none of them.

Option A was chosen and is no longer an experiment: it lives in `com.sam.postsdemo.demo` (engine and client in `src/debug`, the per-call selector in `src/main`). See research section 7.5.

| Package | Approach |
|---|---|
| `routingengine` | B: delegating `HttpClientEngine` that answers demo routes and delegates the rest |
| `sendplugin` | C: Ktor client plugin that short-circuits in `on(Send)` |
| `okhttpinterceptor` | D: OkHttp application interceptor added through the Ktor OkHttp engine config |

Results are in `docs/research/GTP-27971-demo-mode-research.md`, section 7.
