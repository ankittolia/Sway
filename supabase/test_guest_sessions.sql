-- Isolated dev DB only, after all migrations. All mutations rolled back.
begin;
select pg_catalog.pg_advisory_xact_lock(1680642137);
do $$
declare a text := repeat('a',64); b text := repeat('b',64); c text := repeat('c',64);
begin
  if exists(select 1 from sway_beta.daily) or exists(select 1 from sway_beta.guest_sessions) then raise exception 'Test requires empty dev usage'; end if;
  if has_function_privilege('anon','public.sway_enroll_guest(text)','EXECUTE')
     or has_function_privilege('authenticated','public.sway_enroll_guest(text)','EXECUTE')
     or not has_function_privilege('service_role','public.sway_enroll_guest(text)','EXECUTE') then raise exception 'Wrong enroll RPC permissions'; end if;
  update sway_beta.settings set accepting_guest_sessions=false, accepting_requests=true,max_guest_sessions=2,per_invite_daily=1,global_daily=2,global_monthly=2 where singleton;
  if public.sway_enroll_guest(a)<>'closed' then raise exception 'Closed enrollment accepted'; end if;
  update sway_beta.settings set accepting_guest_sessions=true where singleton;
  if public.sway_enroll_guest('bad')<>'unauthorized' then raise exception 'Bad digest accepted'; end if;
  if public.sway_enroll_guest(a)<>'ok' or public.sway_enroll_guest(a)<>'ok' then raise exception 'Enrollment not idempotent'; end if;
  if public.sway_enroll_guest(b)<>'ok' or public.sway_enroll_guest(c)<>'limit' then raise exception 'Enrollment cap failed'; end if;
  if (select count(*) from sway_beta.guest_sessions)<>2 then raise exception 'Duplicate slots'; end if;
  if public.sway_reserve_beta_try_on(a)<>'ok' or public.sway_reserve_beta_try_on(a)<>'limit' then raise exception 'Existing per-session quota failed'; end if;
  update sway_beta.settings set accepting_guest_sessions=false where singleton;
  if public.sway_reserve_beta_try_on(b)<>'paused' then raise exception 'Guest pause failed'; end if;
  update sway_beta.settings set accepting_guest_sessions=true where singleton;
  update sway_beta.invites set enabled=false where digest=b;
  if public.sway_enroll_guest(b)<>'unauthorized' or public.sway_reserve_beta_try_on(b)<>'unauthorized' then raise exception 'Revoked session accepted'; end if;
  if public.sway_enroll_guest(c)<>'limit' then raise exception 'Revocation recycled a slot'; end if;
end;
$$;
rollback;
