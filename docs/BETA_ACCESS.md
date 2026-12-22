# SWAY sample-only beta access (not deployed)

The dedicated Hugging Face beta uses unique SWAY invite codes instead of requiring testers to register for a Hugging Face account. The public demo remains a separate developer-only mode; there is no automatic provider fallback.

## Supabase setup (manual, after approval)
1. In the existing sway-dev project, use SQL Editor to apply `supabase/migrations/20261221_beta_invites.sql`. Confirm it succeeds. The migration creates private tables and a service-role-only reservation RPC.
2. With empty usage, run `supabase/test_beta_limits.sql` as project owner. It rolls back its test data. Do not proceed if these checks fail.
3. Run `supabase/create_beta_invites.sql` only when ready to invite users. It creates up to 50 labeled unique codes, skipping existing labels so it can extend an existing set without resetting quotas. Copy newly returned codes privately to a password manager; a rerun cannot recover old codes. Distribute individually to consenting testers only. Disable a code by setting its invite's enabled field to false. No raw codes, photos, emails or measurements are stored by this schema.
4. Create a server-only Supabase secret key and configure the Worker using [dedicated GPU setup](HF_DEDICATED_BETA.md). Never include the key in mobile code or source control.

The RPC serializes reservations across Worker instances. Each invite allows at most 5 attempts per UTC day; the entire beta shares 100 attempts per UTC day and 500 per UTC calendar month. With 50 people, that is an average of 10 requests per tester per month if evenly distributed, not a guaranteed allocation. Failed requests count. These are request ceilings, not a billing or concurrency guarantee.

Start with 1–2 Android debug devices and check valid/invalid codes, quota exhaustion, busy/timeout behavior, identity and garment fidelity. Scale gradually to 50 only after measuring real throughput and reviewing grant terms. Use licensed or synthetic non-sensitive sample photos only; the consent flag is not a technical guarantee that a photo contains no personal data. Do not enable personal-photo testing until privacy, retention and deletion safeguards are validated. iOS cloud try-on is not implemented and release-mode generation remains disabled.

No SQL, hardware changes, payments or deployment are performed by merging the code. Keep the cloud flags disabled until ready.
