-- Apply after both existing beta migrations. No automatic enrollment or rendering.
begin;
alter table sway_beta.settings
  add column if not exists accepting_guest_sessions boolean not null default false,
  add column if not exists max_guest_sessions integer not null default 50 check (max_guest_sessions between 1 and 50);
create table if not exists sway_beta.guest_sessions (
  digest text primary key references sway_beta.invites(digest),
  created_at timestamptz not null default now()
);
alter table sway_beta.guest_sessions enable row level security;
revoke all on sway_beta.guest_sessions from public, anon, authenticated, service_role;

create or replace function public.sway_enroll_guest(p_digest text)
returns text language plpgsql security definer set search_path = '' as $$
declare limits sway_beta.settings%rowtype;
begin
  if p_digest is null or p_digest !~ '^[0-9a-f]{64}$' then return 'unauthorized'; end if;
  perform pg_catalog.pg_advisory_xact_lock(1680642137);
  select * into limits from sway_beta.settings where singleton for share;
  if not found or not limits.accepting_requests or not limits.accepting_guest_sessions then return 'closed'; end if;
  if exists(select 1 from sway_beta.guest_sessions where digest=p_digest) then
    if exists(select 1 from sway_beta.invites where digest=p_digest and enabled) then return 'ok'; end if;
    return 'unauthorized';
  end if;
  if exists(select 1 from sway_beta.invites where digest=p_digest) then return 'unauthorized'; end if;
  -- Never recycle a revoked/deleted installation's slot automatically.
  if (select count(*) from sway_beta.guest_sessions)>=limits.max_guest_sessions then return 'limit'; end if;
  insert into sway_beta.invites(digest,label) values(p_digest,'guest-'||p_digest);
  insert into sway_beta.guest_sessions(digest) values(p_digest);
  return 'ok';
end;
$$;
revoke all on function public.sway_enroll_guest(text) from public, anon, authenticated;
grant execute on function public.sway_enroll_guest(text) to service_role;

-- Existing invite path and global quotas remain intact. Pause guests separately if needed.
create or replace function public.sway_reserve_beta_try_on(p_digest text)
returns text language plpgsql security definer set search_path = '' as $$
declare today date; month_start date;
        own_count bigint; all_today bigint; all_month bigint;
        limits sway_beta.settings%rowtype;
begin
  perform pg_catalog.pg_advisory_xact_lock(1680642137);
  if not exists (select 1 from sway_beta.invites where digest=p_digest and enabled) then return 'unauthorized'; end if;
  select * into limits from sway_beta.settings where singleton for share;
  if not found or not limits.accepting_requests then return 'paused'; end if;
  if not limits.accepting_guest_sessions and exists(select 1 from sway_beta.guest_sessions where digest=p_digest) then return 'paused'; end if;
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
