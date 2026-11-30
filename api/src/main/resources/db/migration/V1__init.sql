create table users (
    id            uuid primary key,
    email         varchar(254) not null,
    password_hash varchar(100) not null,
    display_name  varchar(120) not null,
    created_at    timestamp with time zone not null,
    constraint uq_users_email unique (email)
);

create table businesses (
    id                      uuid primary key,
    name                    varchar(120) not null,
    business_type           varchar(40)  not null,
    currency                varchar(3)   not null,
    timezone                varchar(40)  not null,
    referral_code           varchar(12)  not null,
    referred_by_business_id uuid,
    created_at              timestamp with time zone not null,
    constraint uq_businesses_referral unique (referral_code),
    constraint fk_businesses_referrer foreign key (referred_by_business_id) references businesses (id)
);

create table memberships (
    id          uuid primary key,
    business_id uuid        not null,
    user_id     uuid        not null,
    role        varchar(40) not null,
    created_at  timestamp with time zone not null,
    constraint uq_memberships unique (business_id, user_id),
    constraint fk_memberships_business foreign key (business_id) references businesses (id),
    constraint fk_memberships_user foreign key (user_id) references users (id)
);
create index ix_memberships_user on memberships (user_id);

create table business_config_versions (
    id           uuid primary key,
    business_id  uuid        not null,
    version      integer     not null,
    status       varchar(16) not null,
    source       varchar(16) not null,
    summary      varchar(500),
    base_version integer,
    config_json  varchar     not null,
    created_by   uuid,
    created_at   timestamp with time zone not null,
    decided_by   uuid,
    decided_at   timestamp with time zone,
    constraint uq_config_versions unique (business_id, version),
    constraint fk_config_versions_business foreign key (business_id) references businesses (id),
    constraint ck_config_versions_status check (status in ('PROPOSED', 'ACTIVE', 'SUPERSEDED', 'REJECTED'))
);

create table records (
    id              uuid primary key,
    business_id     uuid        not null,
    entity_key      varchar(40) not null,
    stage           varchar(40),
    data_json       varchar     not null,
    idempotency_key varchar(100),
    row_version     integer     not null,
    deleted         boolean     not null default false,
    created_by      uuid        not null,
    updated_by      uuid        not null,
    created_at      timestamp with time zone not null,
    updated_at      timestamp with time zone not null,
    constraint uq_records_idempotency unique (business_id, idempotency_key),
    constraint fk_records_business foreign key (business_id) references businesses (id)
);
create index ix_records_business_entity on records (business_id, entity_key, deleted);

create table approval_requests (
    id               uuid primary key,
    business_id      uuid        not null,
    record_id        uuid        not null,
    entity_key       varchar(40) not null,
    from_stage       varchar(40) not null,
    to_stage         varchar(40) not null,
    status           varchar(16) not null,
    request_comment  varchar(500),
    requested_by     uuid        not null,
    requested_at     timestamp with time zone not null,
    decision_comment varchar(500),
    decided_by       uuid,
    decided_at       timestamp with time zone,
    constraint fk_approvals_business foreign key (business_id) references businesses (id),
    constraint fk_approvals_record foreign key (record_id) references records (id),
    constraint ck_approvals_status check (status in ('PENDING', 'APPROVED', 'REJECTED'))
);
create index ix_approvals_business_status on approval_requests (business_id, status);
create index ix_approvals_record on approval_requests (record_id);

create table notifications (
    id          uuid primary key,
    business_id uuid         not null,
    user_id     uuid         not null,
    message     varchar(500) not null,
    record_id   uuid,
    entity_key  varchar(40),
    created_at  timestamp with time zone not null,
    read_at     timestamp with time zone,
    constraint fk_notifications_business foreign key (business_id) references businesses (id),
    constraint fk_notifications_user foreign key (user_id) references users (id)
);
create index ix_notifications_user on notifications (business_id, user_id);

create table items (
    id                  uuid primary key,
    business_id         uuid           not null,
    sku                 varchar(60)    not null,
    name                varchar(160)   not null,
    unit_code           varchar(40)    not null,
    category_code       varchar(40),
    low_stock_threshold numeric(19, 4),
    balance             numeric(19, 4) not null default 0,
    data_json           varchar        not null,
    created_at          timestamp with time zone not null,
    updated_at          timestamp with time zone not null,
    constraint uq_items_sku unique (business_id, sku),
    constraint fk_items_business foreign key (business_id) references businesses (id)
);

create table stock_movements (
    id              uuid primary key,
    business_id     uuid           not null,
    item_id         uuid           not null,
    movement_type   varchar(16)    not null,
    quantity        numeric(19, 4) not null,
    balance_after   numeric(19, 4) not null,
    reason          varchar(300),
    record_id       uuid,
    idempotency_key varchar(100),
    created_by      uuid           not null,
    created_at      timestamp with time zone not null,
    constraint uq_stock_movements_idempotency unique (business_id, idempotency_key),
    constraint fk_stock_movements_business foreign key (business_id) references businesses (id),
    constraint fk_stock_movements_item foreign key (item_id) references items (id),
    constraint ck_stock_movements_type check (movement_type in ('RECEIPT', 'ISSUE', 'ADJUSTMENT'))
);
create index ix_stock_movements_item on stock_movements (business_id, item_id);

create table audit_events (
    id            uuid primary key,
    business_id   uuid,
    actor_user_id uuid,
    action        varchar(60) not null,
    target_type   varchar(40),
    target_id     varchar(64),
    details_json  varchar,
    created_at    timestamp with time zone not null
);
create index ix_audit_events_business on audit_events (business_id, created_at);
create index ix_audit_events_target on audit_events (business_id, target_type, target_id);
