-- Apply AFTER 20261221_beta_invites.sql. Never auto-enable compute.
-- Existing invite hashes and usage counters are preserved.
begin;
create table if not exists sway_beta.settings (
  singleton boolean primary key default true check (singleton),
  accepting_requests boolean not null default false,
  per_invite_daily integer not null default 5 check (per_invite_daily between 1 and 40),
  global_daily integer not null default 100 check (global_daily between 1 and 2000),
  global_monthly integer not null default 500 check (global_monthly between 1 and 60000)
);
alter table sway_beta.settings enable row level security;
revoke all on sway_beta.settings from public, anon, authenticated, service_role;
insert into sway_beta.settings(singleton) values(true) on conflict(singleton) do nothing;

-- Same RPC signature and existing result codes; 'paused' is an additional fail-closed result.
create or replace function public.sway_reserve_beta_try_on(p_digest text)
returns text language plpgsql security definer set search_path = '' as $$
declare today date;
        month_start date;
        own_count bigint; all_today bigint; all_month bigint;
        limits sway_beta.settings%rowtype;
begin
  -- Serialize requests with one another, and hold a shared lock on the active
  -- settings row until commit so administrative changes cannot race a reservation.
  perform pg_catalog.pg_advisory_xact_lock(1680642137);
  if not exists (select 1 from sway_beta.invites where digest=p_digest and enabled) then return 'unauthorized'; end if;
  select * into limits from sway_beta.settings where singleton for share;
  if not found or not limits.accepting_requests then return 'paused'; end if;

  today := (clock_timestamp() at time zone 'UTC')::date;
  month_start := date_trunc('month', today)::date;
  select coalesce(sum(attempts),0) into own_count from sway_beta.daily where day=today and digest=p_digest;
  select coalesce(sum(attempts),0) into all_today from sway_beta.daily where day=today;
  select coalesce(sum(attempts),0) into all_month from sway_beta.daily where day>=month_start and day<=today;
  if own_count>=limits.per_invite_daily or all_today>=limits.global_daily or all_month>=limits.global_monthly then return 'limit'; end if;
  insert into sway_beta.daily(day,digest,attempts) values(today,p_digest,1)
    on conflict(day,digest) do update set attempts=sway_beta.daily.attempts+1;
  return 'ok';
end;
$$;
revoke all on function public.sway_reserve_beta_try_on(text) from public, anon, authenticated;
grant execute on function public.sway_reserve_beta_try_on(text) to service_role;
commit;
