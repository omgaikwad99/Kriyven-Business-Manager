alter table items alter column balance set data type numeric(21, 6);
alter table stock_movements alter column quantity set data type numeric(21, 6);
alter table stock_movements alter column balance_after set data type numeric(21, 6);

alter table purchase_receipt_lines alter column quantity set data type numeric(21, 6);

alter table stock_movements drop constraint ck_stock_movements_type;
alter table stock_movements add constraint ck_stock_movements_type
    check (movement_type in ('RECEIPT', 'ISSUE', 'ADJUSTMENT', 'COUNT'));
