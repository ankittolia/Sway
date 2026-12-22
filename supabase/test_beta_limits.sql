-- Owner-only test in an isolated development database with empty usage.
-- Apply both migrations first. Rolls back all settings and test rows.
begin;
select pg_catalog.pg_advisory_xact_lock(1680642137);
do $$
declare today date := (clock_timestamp() at time zone 'UTC')::date;
        a text := repeat('0',64);
        b text := repeat('1',64);
begin
  if exists(select 1 from sway_beta.daily) then raise exception 'Test requires empty development usage'; end if;
  if has_function_privilege('anon','public.sway_reserve_beta_try_on(text)','EXECUTE')
     or has_function_privilege('authenticated','public.sway_reserve_beta_try_on(text)','EXECUTE')
     or not has_function_privilege('service_role','public.sway_reserve_beta_try_on(text)','EXECUTE') then
    raise exception 'Incorrect RPC permissions';
  end if;
  insert into sway_beta.invites(digest,label) values(a,'test-only-a'),(b,'test-only-b');
  update sway_beta.settings set accepting_requests=false, per_invite_daily=5, global_daily=100, global_monthly=500 where singleton;
  if public.sway_reserve_beta_try_on(a) <> 'paused' then raise exception 'Pause failed'; end if;
  if public.sway_reserve_beta_try_on(repeat('f',64)) <> 'unauthorized' then raise exception 'Unknown code accepted'; end if;
  update sway_beta.settings set accepting_requests=true where singleton;
  for i in 1..5 loop
    if public.sway_reserve_beta_try_on(a) <> 'ok' then raise exception 'Expected initial allowance'; end if;
  end loop;
  if public.sway_reserve_beta_try_on(a) <> 'limit' then raise exception 'Initial limit failed'; end if;

  -- Raise to 40 without resetting usage; exactly 35 additional attempts allowed.
  update sway_beta.settings set per_invite_daily=40, global_daily=2000, global_monthly=60000 where singleton;
  for i in 1..35 loop
    if public.sway_reserve_beta_try_on(a) <> 'ok' then raise exception 'Expected expanded allowance'; end if;
  end loop;
  if public.sway_reserve_beta_try_on(a) <> 'limit' then raise exception '40-attempt limit failed'; end if;
  if (select attempts from sway_beta.daily where day=today and digest=a) <> 40 then raise exception 'Usage counter incorrect'; end if;

  -- Validate both global caps independently using two distinct invites.
  update sway_beta.settings set global_daily=41 where singleton;
  if public.sway_reserve_beta_try_on(b) <> 'ok' then raise exception 'Expected global allowance'; end if;
  if public.sway_reserve_beta_try_on(b) <> 'limit' then raise exception 'Global daily cap failed'; end if;
  update sway_beta.settings set global_daily=2000, global_monthly=41 where singleton;
  if public.sway_reserve_beta_try_on(b) <> 'limit' then raise exception 'Global monthly cap failed'; end if;
  update sway_beta.settings set global_monthly=60000, accepting_requests=false where singleton;
  if public.sway_reserve_beta_try_on(b) <> 'paused' then raise exception 'Remote pause failed'; end if;
  update sway_beta.settings set accepting_requests=true where singleton;
  update sway_beta.invites set enabled=false where digest=b;
  if public.sway_reserve_beta_try_on(b) <> 'unauthorized' then raise exception 'Disabled invite accepted'; end if;
  delete from sway_beta.settings where singleton;
  if public.sway_reserve_beta_try_on(a) <> 'paused' then raise exception 'Missing settings did not fail closed'; end if;
end;
$$;
rollback;
