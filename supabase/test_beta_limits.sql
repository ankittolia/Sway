-- Owner-only test in SQL Editor after migration, before issuing real codes.
-- Entire test rolls back; must run with empty daily usage.
begin;
insert into sway_beta.invites(digest,label) values(repeat('0',64),'test-only');
do $$
begin
  if public.sway_reserve_beta_try_on(repeat('f',64)) <> 'unauthorized' then raise exception 'Unknown code accepted'; end if;
  for i in 1..5 loop
    if public.sway_reserve_beta_try_on(repeat('0',64)) <> 'ok' then raise exception 'Expected allowance'; end if;
  end loop;
  if public.sway_reserve_beta_try_on(repeat('0',64)) <> 'limit' then raise exception 'Limit was not enforced'; end if;
end;
$$;
rollback;
