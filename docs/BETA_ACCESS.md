# SWAY sample-only beta access (not deployed)

The dedicated Hugging Face beta uses unique SWAY invite codes instead of requiring testers to register for a Hugging Face account. The public demo remains a separate developer-only mode; there is no automatic provider fallback.

## Supabase setup (manual, after approval)
1. In the existing sway-dev project, use SQL Editor to apply `supabase/migrations/20261221_beta_invites.sql`. Then apply `supabase/migrations/20261222_configurable_beta_limits.sql`. Confirm both succeed. The migrations create private tables, owner-controlled quota settings and a service-role-only reservation RPC. New settings start paused.
2. In an isolated development database with empty usage, run `supabase/test_beta_limits.sql` as project owner. It rolls back its test data. Do not proceed if these checks fail.
3. Run `supabase/create_beta_invites.sql` only when ready to invite users. It creates up to 50 labeled unique codes, skipping existing labels so it can extend an existing set without resetting quotas. Copy newly returned codes privately to a password manager; a rerun cannot recover old codes. Distribute individually to consenting testers only. Disable a code by setting its invite's enabled field to false. No raw codes, photos, emails or measurements are stored by this schema.
4. Create a server-only Supabase secret key and configure the Worker using [dedicated GPU setup](HF_DEDICATED_BETA.md). Never include the key in mobile code or source control.

The RPC serializes reservations across Worker instances. The initial settings are paused and preserve the pilot limits: 5 attempts per invite per UTC day, 100 combined per UTC day and 500 combined per UTC calendar month. Usage counters are preserved when limits change. Failed requests count. These are request ceilings, not a billing or concurrency guarantee.

## Remotely configurable limits

| Setting | Pilot default | Full beta ceiling |
|---|---:|---:|
| Per invite / UTC day | 5 | 40 |
| All invites / UTC day | 100 | 2,000 |
| All invites / UTC month | 500 | 60,000 |

The owner can change the private singleton settings row in Supabase SQL Editor without updating the app or Worker. The database rejects values outside these bounds. The following are manual examples, not automatic deployment steps. Apply the full beta settings only after sponsored compute, real throughput and billing terms have been verified. The shared monthly ceiling means not every tester is guaranteed the individual daily maximum every day.

```sql
-- Start pilot: only after end-to-end validation and grant approval.
update sway_beta.settings set accepting_requests=true where singleton;

-- Increase the quota (separate explicit decision; does not unpause).
update sway_beta.settings
set per_invite_daily=40, global_daily=2000, global_monthly=60000
where singleton;

-- Pause new dedicated beta requests immediately.
update sway_beta.settings set accepting_requests=false where singleton;

-- Inspect current settings as owner.
select * from sway_beta.settings;
```

A pause blocks new reservations, not already-running requests or GPU billing. Stop/pause the Space itself before the grant ends; keep Worker flags disabled if uncertain. The dedicated endpoint queues at most two waiting requests per inference process for up to 20 seconds; excess/expired requests return 429 and still count if already reserved. Android debug builds also queue up to three outstanding looks locally, and cache up to four exact-input results in session memory. Durable background jobs and server-side image caching are not implemented. Local browsing and saves are not counted by the inference RPC.

Start with 1–2 Android debug devices and check valid/invalid codes, quota exhaustion, busy/timeout behavior, identity and garment fidelity. Scale gradually to 50 only after measuring real throughput and reviewing grant terms. Use licensed or synthetic non-sensitive sample photos only; the consent flag is not a technical guarantee that a photo contains no personal data. Do not enable personal-photo testing until privacy, retention and deletion safeguards are validated. iOS cloud try-on is not implemented and release-mode generation remains disabled.

No SQL, hardware changes, payments or deployment are performed by merging the code. Keep the cloud flags disabled until ready.
