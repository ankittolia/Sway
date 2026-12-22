-- Run ONCE in Supabase SQL editor after applying the migration.
-- Copy the up to 50 unique access codes to your password manager. Share individually.
-- Do not share the result in chat, commit it, or store raw codes in the database.
with codes as materialized (
  select 'tester-' || n as label,
      replace(gen_random_uuid()::text || gen_random_uuid()::text, '-', '') as code
  from generate_series(1,50) n
), inserted as (
  insert into sway_beta.invites(label,digest)
  select label, encode(sha256(convert_to(code,'UTF8')), 'hex') from codes
  on conflict (label) do nothing
  returning label
)
select codes.label, codes.code from codes join inserted using(label) order by codes.label;
