-- Run only in a test database after applying the migration.
begin;
do $$
declare uid uuid := '00000000-0000-4000-8000-000000000091';
begin
  if exists(select 1 from auth.users where id=uid) then raise exception 'fixture collision'; end if;
  if public.sway_deletion_recovery(uid,'read') <> 'missing' then raise exception 'unexpected initial state'; end if;
  if public.sway_deletion_recovery(uid,'revoked') <> 'missing' then raise exception 'invalid transition'; end if;
  if public.sway_deletion_recovery(uid,'begin') <> 'requested' then raise exception 'begin failed'; end if;
  if public.sway_deletion_recovery(uid,'claim_revoke') <> 'claimed' then raise exception 'claim failed'; end if;
  if public.sway_deletion_recovery(uid,'claim_revoke') <> 'revoking' then raise exception 'duplicate claim'; end if;
  if public.sway_deletion_recovery(uid,'revoked') <> 'revoked' then raise exception 'revocation failed'; end if;
  if public.sway_deletion_recovery(uid,'begin') <> 'revoked' then raise exception 'retry reset state'; end if;
  if public.sway_deletion_recovery(uid,'claim_delete') <> 'claimed' then raise exception 'delete claim failed'; end if;
  if public.sway_deletion_recovery(uid,'finish') <> 'missing' then raise exception 'finish failed'; end if;
  if has_function_privilege('authenticated','public.sway_deletion_recovery(uuid,text)','EXECUTE') then raise exception 'unexpected authenticated access'; end if;
  if has_function_privilege('anon','public.sway_deletion_recovery(uuid,text)','EXECUTE') then raise exception 'unexpected anonymous access'; end if;
end $$;
rollback;
