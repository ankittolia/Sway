-- Foundation only: no worker route or automatic deletion is enabled.
begin;
alter table sway_accounts.deletion_recovery drop constraint deletion_recovery_stage_check;
alter table sway_accounts.deletion_recovery add constraint deletion_recovery_stage_check check (stage in ('requested','revoking','revoked','deleting'));

create or replace function public.sway_deletion_recovery(p_user_id uuid,p_action text)
returns text language plpgsql security definer set search_path='' as $$
declare current_stage text;
begin
  if p_user_id is null or p_action is null or p_action not in ('begin','read','claim_revoke','revoked','claim_delete','finish') then
    raise exception 'invalid deletion recovery request';
  end if;
  perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtextextended(p_user_id::text, 7821));
  if p_action='begin' then
    insert into sway_accounts.deletion_recovery(user_id,stage) values(p_user_id,'requested')
    on conflict(user_id) do nothing;
  elsif p_action='claim_revoke' then
    update sway_accounts.deletion_recovery set stage='revoking',updated_at=now() where user_id=p_user_id and stage='requested';
    if found then return 'claimed'; end if;
  elsif p_action='claim_delete' then
    update sway_accounts.deletion_recovery set stage='deleting',updated_at=now() where user_id=p_user_id and stage='revoked';
    if found then return 'claimed'; end if;
  elsif p_action='revoked' then
    update sway_accounts.deletion_recovery set stage='revoked',updated_at=now()
    where user_id=p_user_id and stage='revoking';
  elsif p_action='finish' then
    if exists(select 1 from auth.users where id=p_user_id) then return 'account_exists'; end if;
    delete from sway_accounts.deletion_recovery where user_id=p_user_id and stage='deleting';
  end if;
  select stage into current_stage from sway_accounts.deletion_recovery where user_id=p_user_id;
  return coalesce(current_stage,'missing');
end;
$$;
revoke all on function public.sway_deletion_recovery(uuid,text) from public, anon, authenticated;
grant execute on function public.sway_deletion_recovery(uuid,text) to service_role;
commit;
