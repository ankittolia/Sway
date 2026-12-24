begin;
create table public.sway_saved_items (
 user_id uuid not null references auth.users(id) on delete cascade,
 item_id text not null check(length(item_id) between 1 and 256),
 saved boolean not null,
 revision integer not null check(revision>0),
 primary key(user_id,item_id)
);
alter table public.sway_saved_items enable row level security;
revoke all on public.sway_saved_items from public,anon,authenticated;
grant select on public.sway_saved_items to service_role;
create function public.sway_write_saved_item(p_user_id uuid,p_item_id text,p_saved boolean,p_revision integer)
returns jsonb language plpgsql security definer set search_path='' as $$
declare r public.sway_saved_items%rowtype;
begin
 if p_user_id is null or p_item_id is null or length(p_item_id) not between 1 and 256 or p_saved is null or p_revision is null or p_revision<0 or p_revision>=2147483647 then raise exception 'invalid saved item'; end if;
 perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtextextended(p_user_id::text,7823));
 select * into r from public.sway_saved_items where user_id=p_user_id and item_id=p_item_id;
 if coalesce(r.revision,0)<>p_revision then return jsonb_build_object('conflict',true,'saved',coalesce(r.saved,false),'revision',coalesce(r.revision,0)); end if;
 insert into public.sway_saved_items(user_id,item_id,saved,revision) values(p_user_id,p_item_id,p_saved,p_revision+1)
 on conflict(user_id,item_id) do update set saved=excluded.saved,revision=excluded.revision;
 return jsonb_build_object('conflict',false,'saved',p_saved,'revision',p_revision+1);
end $$;
revoke all on function public.sway_write_saved_item(uuid,text,boolean,integer) from public,anon,authenticated;
grant execute on function public.sway_write_saved_item(uuid,text,boolean,integer) to service_role;
commit;
