create table if not exists datamodel.data_component_item (
    id uuid primary key not null,
    version integer not null,
    date_created timestamp with time zone,
    last_updated timestamp with time zone,
    breadcrumb_tree_id uuid,
    data_component_id uuid not null references datamodel.data_component(id) initially deferred,
    idx integer,
    created_by uuid,
    label text not null,
    description text,
    aliases_string text,
    kind varchar(255) not null,
    data_type varchar(255),
    value text
);

create index if not exists idx_data_component_item_parent on datamodel.data_component_item (data_component_id);
create unique index if not exists idx_data_component_item_path on datamodel.data_component_item (data_component_id, label);
