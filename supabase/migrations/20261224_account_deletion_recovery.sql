-- Foundation only: no worker route or automatic deletion is enabled.
begin;
create schema if not exists sway_accounts;
revoke all on schema sway_accounts from public, anon, authenticated;
create table if not exists sway_accounts.deletion_recovery (
  user_id uuid primary key,
  stage text not null check (stage in ('requested','revoked')),
  updated_at timestamptz not null default now()
);
-- No FK: the record must survive an ambiguous auth-user deletion response.
alter table sway_accounts.deletion_recovery enable row level security;
revoke all on sway_accounts.deletion_recovery from public, anon, authenticated, service_role;

create or replace function public.sway_deletion_recovery(p_user_id uuid,p_action text)
returns text language plpgsql security definer set search_path='' as $$
declare current_stage text;
begin
  if p_user_id is null or p_action is null or p_action not in ('begin','read','revoked','finish') then
    raise exception 'invalid deletion recovery request';
  end if;
  perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtextextended(p_user_id::text, 7821));
  if p_action='begin' then
    insert into sway_accounts.deletion_recovery(user_id,stage) values(p_user_id,'requested')
    on conflict(user_id) do nothing;
  elsif p_action='revoked' then
    update sway_accounts.deletion_recovery set stage='revoked',updated_at=now()
    where user_id=p_user_id and stage='requested';
  elsif p_action='finish' then
    if exists(select 1 from auth.users where id=p_user_id) then return 'account_exists'; end if;
    delete from sway_accounts.deletion_recovery where user_id=p_user_id and stage='revoked';
  end if;
  select stage into current_stage from sway_accounts.deletion_recovery where user_id=p_user_id;
  return coalesce(current_stage,'missing');
end;
$$;
revoke all on function public.sway_deletion_recovery(uuid,text) from public, anon, authenticated;
grant execute on function public.sway_deletion_recovery(uuid,text) to service_role;
commit;
