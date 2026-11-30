-- Accounts: email verification, phone for notifications, token version for revoking sessions on password reset.
alter table users add column email_verified_at timestamp with time zone;
alter table users add column phone varchar(20);
alter table users add column token_version integer default 0 not null;

create table user_tokens (
    id         uuid primary key,
    user_id    uuid        not null,
    purpose    varchar(16) not null,
    token_hash varchar(64) not null,
    expires_at timestamp with time zone not null,
    used_at    timestamp with time zone,
    created_at timestamp with time zone not null,
    constraint uq_user_tokens_hash unique (token_hash),
    constraint fk_user_tokens_user foreign key (user_id) references users (id),
    constraint ck_user_tokens_purpose check (purpose in ('RESET', 'VERIFY'))
);

-- Barcodes on inventory items.
alter table items add column barcode varchar(64);
alter table items add constraint uq_items_barcode unique (business_id, barcode);

-- Uploaded documents (receipt photos, PDFs). Stored in the database for the pilot.
create table documents (
    id           uuid primary key,
    business_id  uuid         not null,
    kind         varchar(24)  not null,
    file_name    varchar(200) not null,
    content_type varchar(100) not null,
    size_bytes   integer      not null,
    sha256       varchar(64)  not null,
    content      bytea        not null,
    created_by   uuid         not null,
    created_at   timestamp with time zone not null,
    constraint fk_documents_business foreign key (business_id) references businesses (id)
);
create index ix_documents_business_hash on documents (business_id, sha256);

-- AI drafts awaiting human review (invoice scans).
create table ai_drafts (
    id           uuid primary key,
    business_id  uuid        not null,
    kind         varchar(24) not null,
    status       varchar(16) not null,
    document_id  uuid,
    provider     varchar(24) not null,
    draft_json   varchar     not null,
    warnings_json varchar    not null,
    result_id    uuid,
    created_by   uuid        not null,
    created_at   timestamp with time zone not null,
    decided_by   uuid,
    decided_at   timestamp with time zone,
    constraint fk_ai_drafts_business foreign key (business_id) references businesses (id),
    constraint fk_ai_drafts_document foreign key (document_id) references documents (id),
    constraint ck_ai_drafts_status check (status in ('DRAFT', 'CONFIRMED', 'DISCARDED'))
);
create index ix_ai_drafts_business on ai_drafts (business_id, status);

-- Confirmed purchases (goods received against a supplier invoice).
create table purchase_receipts (
    id             uuid primary key,
    business_id    uuid           not null,
    supplier_name  varchar(160)   not null,
    supplier_gstin varchar(15),
    party_record_id uuid,
    invoice_number varchar(60),
    invoice_date   date,
    total          numeric(19, 2) not null,
    dedupe_key     varchar(240),
    document_id    uuid,
    draft_id       uuid,
    created_by     uuid           not null,
    created_at     timestamp with time zone not null,
    constraint uq_purchase_receipts_dedupe unique (business_id, dedupe_key),
    constraint fk_purchase_receipts_business foreign key (business_id) references businesses (id)
);

create table purchase_receipt_lines (
    id          uuid primary key,
    receipt_id  uuid           not null,
    business_id uuid           not null,
    line_no     integer        not null,
    item_id     uuid           not null,
    description varchar(200),
    quantity    numeric(19, 4) not null,
    unit_price  numeric(19, 2),
    line_total  numeric(19, 2),
    movement_id uuid           not null,
    constraint fk_receipt_lines_receipt foreign key (receipt_id) references purchase_receipts (id),
    constraint fk_receipt_lines_item foreign key (item_id) references items (id)
);

-- Business profile: legal/GST details, UPI and invoice numbering.
create table business_profiles (
    business_id    uuid primary key,
    legal_name     varchar(160),
    gstin          varchar(15),
    address        varchar(500),
    state_code     varchar(2),
    phone          varchar(20),
    email          varchar(254),
    upi_id         varchar(80),
    invoice_prefix varchar(6)  not null,
    invoice_terms  varchar(500),
    updated_at     timestamp with time zone not null,
    constraint fk_business_profiles_business foreign key (business_id) references businesses (id)
);

create table invoice_counters (
    business_id uuid       not null,
    fy          varchar(5) not null,
    next_seq    integer    not null,
    constraint pk_invoice_counters primary key (business_id, fy)
);

create table invoices (
    id                uuid primary key,
    business_id       uuid           not null,
    number            varchar(16)    not null,
    status            varchar(16)    not null,
    invoice_date      date           not null,
    due_date          date,
    seller_json       varchar        not null,
    buyer_name        varchar(160)   not null,
    buyer_gstin       varchar(15),
    buyer_address     varchar(500),
    buyer_phone       varchar(20),
    buyer_email       varchar(254),
    buyer_state_code  varchar(2),
    place_of_supply   varchar(2),
    party_record_id   uuid,
    record_id         uuid,
    taxable_total     numeric(19, 2) not null,
    cgst_total        numeric(19, 2) not null,
    sgst_total        numeric(19, 2) not null,
    igst_total        numeric(19, 2) not null,
    round_off         numeric(19, 2) not null,
    grand_total       numeric(19, 2) not null,
    notes             varchar(500),
    public_token_hash varchar(64)    not null,
    payment_link_id   varchar(60),
    payment_link_url  varchar(300),
    idempotency_key   varchar(100),
    created_by        uuid           not null,
    created_at        timestamp with time zone not null,
    cancelled_by      uuid,
    cancelled_at      timestamp with time zone,
    constraint uq_invoices_number unique (business_id, number),
    constraint uq_invoices_token unique (public_token_hash),
    constraint uq_invoices_idempotency unique (business_id, idempotency_key),
    constraint fk_invoices_business foreign key (business_id) references businesses (id),
    constraint ck_invoices_status check (status in ('ISSUED', 'CANCELLED'))
);
create index ix_invoices_business_date on invoices (business_id, invoice_date);

create table invoice_lines (
    id            uuid primary key,
    invoice_id    uuid           not null,
    line_no       integer        not null,
    item_id       uuid,
    description   varchar(200)   not null,
    hsn_sac       varchar(8),
    quantity      numeric(19, 4) not null,
    unit          varchar(40),
    unit_price    numeric(19, 2) not null,
    discount      numeric(19, 2) not null,
    taxable_value numeric(19, 2) not null,
    gst_rate      numeric(5, 2)  not null,
    cgst          numeric(19, 2) not null,
    sgst          numeric(19, 2) not null,
    igst          numeric(19, 2) not null,
    line_total    numeric(19, 2) not null,
    movement_id   uuid,
    constraint fk_invoice_lines_invoice foreign key (invoice_id) references invoices (id)
);

-- Money ledger: append-only; corrections are made by voiding.
create table money_entries (
    id                  uuid primary key,
    business_id         uuid           not null,
    kind                varchar(16)    not null,
    entry_date          date           not null,
    amount              numeric(19, 2) not null,
    party_record_id     uuid,
    party_name          varchar(160),
    party_key           varchar(200),
    record_id           uuid,
    invoice_id          uuid,
    purchase_receipt_id uuid,
    category            varchar(40),
    mode                varchar(16),
    reference           varchar(100),
    notes               varchar(500),
    external_ref        varchar(100),
    idempotency_key     varchar(100),
    voided              boolean        not null default false,
    voided_by           uuid,
    voided_at           timestamp with time zone,
    void_reason         varchar(300),
    created_by          uuid           not null,
    created_at          timestamp with time zone not null,
    constraint uq_money_idempotency unique (business_id, idempotency_key),
    constraint uq_money_external unique (business_id, external_ref),
    constraint fk_money_business foreign key (business_id) references businesses (id),
    constraint ck_money_kind check (kind in ('INCOME', 'EXPENSE', 'PAYMENT_IN', 'PAYMENT_OUT', 'INVOICE', 'BILL')),
    constraint ck_money_amount check (amount > 0)
);
create index ix_money_business_date on money_entries (business_id, entry_date);
create index ix_money_business_party on money_entries (business_id, party_key);
create index ix_money_business_record on money_entries (business_id, record_id);

-- Online payment provider connection per business (secrets encrypted at rest).
create table payment_accounts (
    business_id           uuid primary key,
    provider              varchar(16)  not null,
    key_id                varchar(100) not null,
    key_secret_enc        varchar(500) not null,
    webhook_secret_enc    varchar(500) not null,
    updated_by            uuid         not null,
    updated_at            timestamp with time zone not null,
    constraint fk_payment_accounts_business foreign key (business_id) references businesses (id)
);

-- Processed webhook events (idempotent handling of provider retries).
create table webhook_events (
    id          varchar(120) primary key,
    provider    varchar(16)  not null,
    received_at timestamp with time zone not null
);

-- Outbound email / SMS / WhatsApp messages (outbox, delivered asynchronously with retries).
create table outbound_messages (
    id              uuid primary key,
    business_id     uuid,
    channel         varchar(12)  not null,
    recipient       varchar(254) not null,
    subject         varchar(200),
    body            varchar(2000) not null,
    status          varchar(12)  not null,
    provider        varchar(16),
    attempts        integer      not null,
    next_attempt_at timestamp with time zone not null,
    last_error      varchar(300),
    created_at      timestamp with time zone not null,
    sent_at         timestamp with time zone,
    constraint ck_outbound_channel check (channel in ('EMAIL', 'SMS', 'WHATSAPP')),
    constraint ck_outbound_status check (status in ('QUEUED', 'SENT', 'FAILED'))
);
create index ix_outbound_status on outbound_messages (status, next_attempt_at);

-- Subscription plan per business.
create table subscriptions (
    business_id              uuid primary key,
    plan_key                 varchar(24) not null,
    status                   varchar(16) not null,
    provider                 varchar(16),
    provider_subscription_id varchar(60),
    pending_plan_key         varchar(24),
    current_period_end       timestamp with time zone,
    updated_at               timestamp with time zone not null,
    constraint fk_subscriptions_business foreign key (business_id) references businesses (id),
    constraint ck_subscriptions_status check (status in ('ACTIVE', 'PENDING', 'PAST_DUE', 'CANCELLED'))
);
create index ix_subscriptions_provider on subscriptions (provider_subscription_id);

-- One row per business member per active day (retention analytics).
create table activity_days (
    business_id uuid not null,
    user_id     uuid not null,
    active_on   date not null,
    constraint pk_activity_days primary key (business_id, user_id, active_on)
);
create index ix_activity_days_active_on on activity_days (active_on);
