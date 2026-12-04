# Kriyven business configuration schema (v1)

Every business (tenant) is described by a **versioned JSON configuration**. The core
application contains no industry-specific logic: printing, construction, retail and any
"Other business" are all expressed as data that conforms to this schema.

* Configurations are validated server-side against an **allowlist**: unknown properties,
  unknown types/operators, dangling references and unsafe values are rejected.
* Configurations are **never executable code**. Formulas use a tiny arithmetic grammar
  (`+ - * /`, parentheses, numbers, field keys). Messages use `{{fieldKey}}` placeholders only.
* Changes are submitted as **proposals** → validated → previewed as a diff → explicitly
  approved by an owner → become the new **active version**. Older versions are retained and
  can be restored (restoring creates a new proposal).
* AI (or a human) only ever produces a proposal. The same validator applies to both.

## Top level

| Property | Type | Notes |
|---|---|---|
| `schemaVersion` | int | Must be `1`. |
| `businessType` | key | e.g. `printing`, `construction`, `other`. Informational only. |
| `businessLabel` | string ≤ 80 | Human description, e.g. "Pet grooming salon". |
| `modules` | key[] | Allowlist: `records`, `inventory`, `money`, `approvals`, `automations`, `dashboards`, `reports`. |
| `terminology` | map | Allowlisted keys (see below) → display label ≤ 60 chars. |
| `units` | Unit[] | Inventory units of measure. |
| `categories` | Category[] | Product / item categories. |
| `roles` | Role[] | Custom roles. `OWNER` is built-in and always has full access. |
| `entities` | Entity[] | Custom business entities (≤ 40). |
| `workflows` | Workflow[] | Stage machines referenced by entities. |
| `automations` | Automation[] | Trigger → conditions → actions rules. |
| `dashboards` | Dashboard[] | Widget collections. |
| `reports` | Report[] | Tabular reports with filters and aggregates. |
| `inventory` | Inventory | Item custom fields and stock policy. |
| `money` | Money | Which entities are customers/suppliers in the ledger; income and expense categories. |

Keys (`key`, field keys, stage keys, …) must match `^[a-z][a-zA-Z0-9_]{0,39}$`.
Field keys `id`, `stage`, `createdAt`, `updatedAt`, `createdBy` are reserved.

### Terminology keys

`item`, `items`, `stock`, `unit`, `category`, `categories`, `dashboard`, `approvals`,
`notifications`, `reports`, `settings`, `customer`, `customers`, `supplier`, `suppliers`.

## Unit / Category

```json
{ "code": "kg", "label": "Kilogram", "decimals": 3 }
{ "code": "paper", "label": "Paper stock", "parent": null }
```

`decimals` is 0–4 and limits quantity precision for stock movements in that unit.

## Role

```json
{
  "key": "staff",
  "label": "Staff",
  "permissions": { "job": ["read", "create", "update", "transition"], "*": ["read"] },
  "inventory": ["read", "move"],
  "money": ["read", "record"],
  "viewRestricted": false
}
```

Entity permissions: `read`, `create`, `update`, `delete`, `transition`. Approval rights come
from each transition's `approval.approverRoles` (OWNER can always approve).
Inventory permissions: `read`, `move`, `manage`. `"*"` applies to every entity.
Money permissions: `read` (ledger, balances, invoices), `record` (income, expenses, payments, bills),
`invoice` (issue, send and cancel invoices, create payment links). Any money permission implies `read`.
`viewRestricted` grants access to fields marked `restricted: true` (e.g. cost, margin).

## Entity and fields

```json
{
  "key": "appointment",
  "label": "Appointment",
  "pluralLabel": "Appointments",
  "titleField": "petName",
  "workflow": "appointmentFlow",
  "fields": [
    { "key": "petName", "label": "Pet name", "type": "text", "required": true, "maxLength": 80, "showInList": true },
    { "key": "owner", "label": "Owner", "type": "reference", "target": "petOwner", "required": true },
    { "key": "service", "label": "Service", "type": "select", "options": [ {"value": "bath", "label": "Bath"} ] },
    { "key": "price", "label": "Price", "type": "money", "min": 0 },
    { "key": "productCost", "label": "Product cost", "type": "money", "restricted": true },
    { "key": "margin", "label": "Margin", "type": "computed", "formula": "price - productCost", "restricted": true },
    { "key": "visitDate", "label": "Visit date", "type": "date", "required": true }
  ]
}
```

| Field type | Value in JSON | Extra properties |
|---|---|---|
| `text`, `longText` | string | `maxLength` (≤ 5000, default 200 / 2000) |
| `email`, `phone` | string | format validated |
| `number` | decimal | `min`, `max`, `unit` (unit code) |
| `money` | decimal (INR, 2 dp) | `min`, `max` |
| `date` | `YYYY-MM-DD` | – |
| `boolean` | true/false | – |
| `select` | string | `options[]` |
| `multiSelect` | string[] | `options[]` |
| `reference` | record id (UUID) | `target`: entity key or `@item` (inventory item) |
| `computed` | decimal (read-only) | `formula` over number/money/computed/rollup fields |
| `rollup` | decimal (read-only) | `rollup: { entity, via, field?, fn: sum\|count }` |

Common field properties: `label`, `required`, `helpText`, `restricted`, `showInList`, `defaultValue`.

`rollup` aggregates records of another entity whose `via` reference field points at this
record — e.g. a construction project's "actual cost" is the sum of `siteExpense.amount`
where `siteExpense.project` = this project. Computed fields can use rollups, which makes
"budget vs actual" pure configuration.

## Workflow

```json
{
  "key": "appointmentFlow",
  "label": "Appointment flow",
  "initialStage": "booked",
  "stages": [
    { "key": "booked", "label": "Booked" },
    { "key": "done", "label": "Done", "terminal": true }
  ],
  "transitions": [
    { "from": "booked", "to": "done", "label": "Complete",
      "roles": ["staff"], "requiredFields": ["price"],
      "approval": { "approverRoles": ["OWNER"] } }
  ]
}
```

* `roles` – role keys allowed to trigger (empty = anyone with `transition` permission; OWNER always allowed).
* `requiredFields` – fields that must have a value before the transition.
* `approval` – the transition creates a pending approval request; an approver applies or rejects it.
  Requesters cannot approve their own request unless they are OWNER.

## Automation

```json
{
  "key": "notifyUnpaid",
  "label": "Alert owner about unpaid completed visits",
  "trigger": { "type": "stageChanged", "entity": "appointment", "toStage": "done" },
  "conditions": [ { "field": "paid", "op": "neq", "value": true } ],
  "actions": [
    { "type": "notify", "roles": ["OWNER"], "message": "{{petName}} finished but is unpaid" },
    { "type": "setField", "field": "followUp", "value": true }
  ]
}
```

Triggers: `recordCreated`, `recordUpdated`, `stageChanged` (optional `toStage`), `stockLow`.
Condition ops: `eq`, `neq`, `gt`, `gte`, `lt`, `lte`, `empty`, `notEmpty`, `in`.
Conditions may also use the pseudo-field `stage`.
Actions:

* `notify` – in-app notification to members with the given `roles`. Optional `channels`
  (`email`, `sms`, `whatsapp`) also message those members on their email / mobile number.
* `sendMessage` – messages someone outside the business, e.g. a customer:
  `{ "type": "sendMessage", "channel": "whatsapp", "to": "customer.phone", "message": "Hi {{customerName}}, your order is ready" }`.
  `to` is a `phone` field (for `sms`/`whatsapp`) or an `email` field (for `email`) on the record, or on a record it
  references (one hop, `reference.field`). Restricted fields can never be used in `to` or in the message.
  Not available for `stockLow` automations.
* `setField` – sets a field on the triggering record.

Automations run once per event; `setField` changes do not re-trigger automations. Messages are delivered
asynchronously through an outbox with retries; a missing or invalid number simply skips that message.

## Dashboard and widgets

```json
{ "key": "main", "label": "Today", "widgets": [
  { "key": "open", "type": "count", "label": "Open appointments", "entity": "appointment",
    "filters": [ { "field": "stage", "op": "neq", "value": "done" } ] },
  { "key": "revenue", "type": "sum", "label": "Revenue", "entity": "appointment", "field": "price" },
  { "key": "byStage", "type": "groupCount", "label": "By stage", "entity": "appointment", "groupBy": "stage" },
  { "key": "recent", "type": "recent", "label": "Latest", "entity": "appointment", "limit": 5 },
  { "key": "low", "type": "lowStock", "label": "Low stock" }
]}
```

Widget types: `count`, `sum`, `avg`, `groupCount`, `groupSum`, `recent`, `lowStock`.
Widgets over restricted fields are hidden from users who cannot view restricted fields,
and widgets over entities the user cannot read are hidden.

## Report

```json
{ "key": "visits", "label": "Visits report", "entity": "appointment",
  "columns": ["petName", "service", "stage", "price"],
  "filters": [ { "field": "stage", "op": "eq", "value": "done" } ],
  "groupBy": "service",
  "aggregates": [ { "field": "price", "fn": "sum" } ] }
```

Aggregate functions: `sum`, `avg`, `count`, `min`, `max`.

## Inventory

```json
{ "allowNegativeStock": false,
  "itemFields": [ { "key": "shelf", "label": "Shelf", "type": "text" } ] }
```

Items carry `sku`, `name`, `unit` (unit code), `category` (category code), `lowStockThreshold`, an optional
unique `barcode`, plus the configured custom `itemFields`. Stock is an append-only movement ledger.

## Money

```json
{ "partyEntities": ["customer", "supplier"],
  "expenseCategories": [ { "code": "rent", "label": "Rent" }, { "code": "salary", "label": "Salaries" } ],
  "incomeCategories": [ { "code": "sales", "label": "Sales" } ] }
```

Requires the `money` module. `partyEntities` lists the entities whose records can be used as the customer or
supplier on ledger entries and invoices (any business can name these whatever it likes: "Pet parent",
"Buyer", "Member"…). Parties can also be free-text names. The ledger has entry kinds `INCOME`, `EXPENSE`,
`PAYMENT_IN`, `PAYMENT_OUT`, `BILL` and `INVOICE` (issued only through GST invoices); balances are derived:
receivable = invoices − payments in, payable = bills − payments out. Entries are corrected by voiding, never edited.

## Safety limits

| Limit | Value |
|---|---|
| Entities | 40 |
| Fields per entity | 80 |
| Stages per workflow | 30 |
| Automations | 50 |
| Widgets per dashboard | 24 |
| Formula length | 300 chars |
| Serialized configuration | 256 KB |

Changing a configuration must not orphan data: removing an entity that still has records,
a stage that records are in, or a role that members hold is rejected with a validation error.
Removing a field keeps the stored values (they are hidden, not deleted).

### Delivery and payment shortcuts

A workflow stage accepts an optional `action` of `deliver`, `settle`, or `none`. Mark fulfillment or completion as `deliver` to review stock used, and label a fully paid stage `settle` to check the payment total. Use `none` on terminal cancellation, rejection and archival stages. Inventory review requires the inventory module. Businesses can confirm zero materials used.

For a priced work record, define `payment` on the entity, for example `{"total":"contractValue","received":"received","balance":"receivable","outgoing":false}`. The total is a money field, the received field is money or a sum of child payment amounts, and the balance is a computed field. Use `outgoing:true` for amounts paid to contractors or suppliers. Give payment child records a transaction date. A receipt shortcut fills the parent reference and uses the outstanding amount. A direct money field uses the money ledger. Existing standard payment formulas and delivery stages are recognized when a saved configuration predates these options.
