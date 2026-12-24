begin;
create table public.sway_shopping_preferences (
 user_id uuid primary key references auth.users(id) on delete cascade,
 audience text not null check(audience in ('All','Men','Women')),
 revision integer not null check(revision>0)
);
alter table public.sway_shopping_preferences enable row level security;
revoke all on public.sway_shopping_preferences from public,anon,authenticated;
grant select,insert,update on public.sway_shopping_preferences to service_role;
create function public.sway_write_shopping_preferences(p_user_id uuid,p_audience text,p_revision integer)
returns jsonb language plpgsql security definer set search_path='' as $$
declare current_row public.sway_shopping_preferences%rowtype;
begin
 if p_user_id is null or p_audience is null or p_audience not in ('All','Men','Women') or p_revision is null or p_revision<0 then raise exception 'invalid preferences'; end if;
 perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtextextended(p_user_id::text,7822));
 select * into current_row from public.sway_shopping_preferences where user_id=p_user_id;
 if coalesce(current_row.revision,0)<>p_revision then return jsonb_build_object('conflict',true,'audience',current_row.audience,'revision',coalesce(current_row.revision,0)); end if;
 insert into public.sway_shopping_preferences(user_id,audience,revision) values(p_user_id,p_audience,p_revision+1)
 on conflict(user_id) do update set audience=excluded.audience,revision=excluded.revision;
 return jsonb_build_object('conflict',false,'audience',p_audience,'revision',p_revision+1);
end $$;
revoke all on function public.sway_write_shopping_preferences(uuid,text,integer) from public,anon,authenticated;
grant execute on function public.sway_write_shopping_preferences(uuid,text,integer) to service_role;
commit;
