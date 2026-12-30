# Cloud sync release validation

Keep cloud flags disabled until all checks pass. Native build CI is a compile gate, not a device integration test.

| Scenario | Expected result |
|---|---|
| Guest browse and swipe | No sign-in or cloud requests required |
| Like then undo rapidly | Latest explicit intent wins |
| Expired catalog metadata | No cloud removal |
| Offline like, terminate, restart | Pending intent recoverable after same-account login and explicit retry |
| Account A signs out, B signs in | No A journal replay or B writes using A credentials |
| Same-account refresh | Pending queue retained |
| Concurrent remote update | Revision conflict reported; no silent retry |
| Restore missing product | Unmatched count reported, no substitute |
| Rate limit or provider failure | Local favorites retained |
| Journal write failure | Visible failure; no false success |
| Account deletion | Server records removed; local recovery data cleared |
| Shopify lookup | Verify actual request/response schema, stable identifier and retention permissions |

Run on real Android and iOS devices with test accounts and a nonproduction backend. Record CI run links, device versions and observed results before enabling flags. No scenario above is marked passed yet.
