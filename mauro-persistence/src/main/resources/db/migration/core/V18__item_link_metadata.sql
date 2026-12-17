alter table core.item_link
    add column metadata jsonb not null default '{}'::jsonb;
