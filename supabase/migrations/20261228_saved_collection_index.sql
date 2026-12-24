create index sway_saved_items_active_idx on public.sway_saved_items(user_id,item_id) where saved=true;
