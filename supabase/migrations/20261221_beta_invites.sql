-- Private sample-only beta. Run as the project owner in Supabase SQL Editor.
-- No raw invite codes or photos stored. RPC callable only by service_role.
begin;
create schema if not exists sway_beta;
revoke all on schema sway_beta from public, anon, authenticated;
create table if not exists sway_beta.invites (
  digest text primary key check (digest ~ '^[0-9a-f]{64}$'),
  label text not null unique,
  enabled boolean not null default true
);
create table if not exists sway_beta.daily (
  day date not null, digest text not null references sway_beta.invites(digest),
  attempts integer not null default 0 check (attempts >= 0),
  primary key(day, digest)
);
alter table sway_beta.invites enable row level security;
alter table sway_beta.daily enable row level security;
revoke all on all tables in schema sway_beta from public, anon, authenticated;
create or replace function public.sway_reserve_beta_try_on(p_digest text)
returns text language plpgsql security definer set search_path = '' as $$
declare today date := (now() at time zone 'UTC')::date;
        month_start date := date_trunc('month', today)::date;
        own_count integer; all_today integer; all_month integer;
begin
  -- Serialize reservations, including across multiple Worker instances.
  perform pg_catalog.pg_advisory_xact_lock(1680642137);
  if not exists (select 1 from sway_beta.invites where digest=p_digest and enabled) then return 'unauthorized'; end if;
  select coalesce(sum(attempts),0) into own_count from sway_beta.daily where day=today and digest=p_digest;
  select coalesce(sum(attempts),0) into all_today from sway_beta.daily where day=today;
  select coalesce(sum(attempts),0) into all_month from sway_beta.daily where day>=month_start;
  -- Conservative hard request ceilings; failed generations count to avoid free retry abuse.
  if own_count>=5 or all_today>=100 or all_month>=500 then return 'limit'; end if;
  insert into sway_beta.daily(day,digest,attempts) values(today,p_digest,1)
    on conflict(day,digest) do update set attempts=sway_beta.daily.attempts+1;
  return 'ok';
end;
$$;
revoke all on function public.sway_reserve_beta_try_on(text) from public, anon, authenticated;
grant execute on function public.sway_reserve_beta_try_on(text) to service_role;
commit;
