# Schema migration and recovery plan

## V2 contents

`V2__add_contract_foundation.sql` is additive and leaves V1 untouched. It adds
refresh-session storage, receipt/expense links and soft-delete/version fields,
idempotency records, in-app notifications and preferences, attraction sync
cursors, and supporting uniqueness/index constraints.

## V4 contents

`V4__seed_tourapi_regions.sql` idempotently seeds the 17 top-level TourAPI
area-code regions. The `code` value is the stable natural key; application and
test code must use database IDs returned by `GET /regions`, not fixed numeric
IDs. V1 remains unchanged.

## V7 contents

`V7__add_region_ldong_code.sql` adds nullable unique `regions.ldong_regn_code`
and fills it for the 17 V4 top-level regions with the 법정동 시도 code that
TourAPI KorService2 returns as `lDongRegnCd` (e.g. `1` → `11`, `32` → `51`,
`37` → `52`). Other rows (such as local-seed `LOCAL-*` sub-regions) keep NULL.
It changes no existing `code`/`name` values. The attraction sync uses this
column to resolve `attractions.region_id`.

## V9 contents

`V9__add_expense_merchant_name_snapshot.sql` adds nullable
`expenses.merchant_name` and copies the non-blank `receipts.merchant_name` of
confirmed receipts to their linked expenses. It does not change `version` or
`updated_at`. The previous application version keeps working with the column,
but expenses it confirms after V9 runs get no merchant name snapshot.

## V10 contents

`V10__merge_gwangju_jeonnam_region.sql` changes data only (no DDL), so MySQL
applies it in one transaction. It repoints `trips`, `attractions`, and child
regions from 광주광역시 (`code` 5) to the 전라남도 row (`code` 38), deletes the
unreferenced 광주 row, and turns the 전라남도 row into `전남광주통합특별시` with
`ldong_regn_code` 12. 세종 (`code` 8) changes from 36 to 36110. There are now 16
top-level regions. Trip `data_version` and `updated_at` do not change. If an
attraction load has ever started, it also inserts `regionBackfill:12` and
`regionBackfill:36110` rows into `attraction_sync_state`, which the next sync
consumes once.

The previous application version runs on the migrated data and maps the new
codes, but it ignores pending backfill rows and skips old codes. After V10 the
database no longer records which trips had chosen 광주 rather than 전남; only the
pre-deployment backup has that.

## V1 delta

The checked-in V1 actively creates `reports` and `ai_summaries` (they are not
commented-out optional tables). V2 relies on the existing `reports` table and
adds composite unique indexes needed to enforce same-trip references.

V2 adds `trips.budget_version`; `expenses.deleted_at` and `expenses.version`;
and the refresh-session, receipt, idempotency, notification, notification
preference, and attraction sync-state tables. It does not modify existing
column definitions or remove existing tables.

The receipt-to-expense relationship is one-to-zero-or-one through the unique
nullable `receipts.expense_id`. Composite foreign keys enforce that the receipt
and expense belong to the same trip and that a receipt's user owns that trip.
The application must still authorize every access and validate the selected
trip place.

The application must keep confirmed receipts linked to exactly one expense,
expire unconfirmed receipts after seven days, and set confirmed image expiry to
30 days after confirmation. Idempotency response envelopes are replayable for
90 days; compact tombstones remain until the resource is removed, then for up
to 365 days. The application must encrypt response envelopes, store only
key/fingerprint digests, and implement cleanup without deleting live resource
references. These lifecycle rules are not database-scheduled by the migration.

Notification uniqueness is enforced by `dedupe_key`. Producers must use the
agreed day-based keys for daily reports and targets, and the trip budget
version plus threshold for 80%/100% warnings. Preference checks and key
construction belong to the service/Batch layer.

## Apply and verify

1. Confirm the target database and application version. Do not edit or rerun V1.
2. Take and verify a restorable database backup before deployment.
3. Deploy the application with Flyway enabled. The existing
   `spring.flyway.validate-on-migrate=true` applies V2 and validates checksums.
4. Confirm V2 is recorded as successful in `flyway_schema_history`; start the
   application with `spring.jpa.hibernate.ddl-auto=validate`.
5. Check receipt/notification foreign keys and unique indexes in the target
   database before enabling any feature that writes these records.

Example backup/restore commands use an externally configured MySQL login path;
do not place database credentials in shell history or the command line:

```powershell
cmd /c 'mysqldump --login-path=your-db-login-path --single-transaction --routines --triggers --databases your_database_name > pre-v2-backup.sql'
cmd /c 'mysql --login-path=your-db-login-path < pre-v2-backup.sql'
```

Keep the backup encrypted and access-controlled. Record its timestamp, size,
checksum, and a successful restore verification in the deployment record.

## Rollback and recovery

V2 uses additive MySQL DDL, which can implicitly commit. Do not rely on a
transactional rollback or automatically drop the new columns/tables after an
application rollback. The preferred rollback is to deploy the previous
application version while retaining the additive schema, then fix forward
with a new Flyway migration.

If data corruption requires database rollback, stop writes, preserve a
forensic snapshot, and restore the verified pre-deployment backup to a
controlled recovery database. A production restore replaces writes made
after that backup; obtain the data-loss decision and reconcile accepted writes
before switching traffic. Never run `flyway clean` in a deployed environment.

### V14, V15: one chat conversation per trip (decision D43)

V14 is additive (nullable `chat_conversations.scope_trip_id` with a unique key,
two merge-record tables). V15 is DML only and merges existing conversations in
one transaction. The new backend runs both at startup, after the deploy script
has stopped the old container and taken a backup.

- **Application rollback**: deploy the previous image and keep the schema. The
  previous image does not know the column and inserts null, which the unique
  key allows. It works on merged conversations; nothing needs to be undone.
- **Deploying again after a rollback**: add a new migration file with the same
  statements as V15. The previous image may have created more conversations or
  overwritten `trip_id` while `scope_trip_id` kept the old trip. The statements
  first clear every scope and rebuild it from `trip_id`, so both are repaired.
  Without this step those conversations are missing from the trip filter.
- **Splitting merged conversations again** (only if the merge itself was wrong):
  stop the backend, back up, run `deploy/rollback-chat-merge.sql`, start the
  previous image. Questions asked after the merge stay in the surviving
  conversation. Records exist for 30 days after each original conversation's
  last question, and disappear when the user deletes the conversation or trip.
- **Later cleanup**: when `chat_merge_conversations` is empty (about 30 days
  after V15), drop both merge tables in a new migration.

### V16: transport reference fares (decisions D44, D45)

V16 only adds `transport_nodes` and `transport_fare_cache`. It changes no
existing table or row, and both tables hold public provider data only.

- **Feature rollback**: set `TRANSPORT_FARE_ENABLED=false` (the default) and
  restart the backend. Lookups return 503; booking links and adding a transport
  cost to the budget keep working.
- **Application rollback**: deploy the previous image and keep the schema. The
  previous image does not read the new tables. Amounts already added stay in
  the transport row of `trip_common_budgets` as ordinary planned cost.
- **Do not drop the tables** during a rollback. If the feature is abandoned,
  drop `transport_fare_cache` first and then `transport_nodes` in a new
  migration.

### V17: performances (decision D46)

V17 adds `performances`, `performance_sync_state`, and the nullable column
`trip_places.performance_id` with a unique key, a foreign key, and a check that
a place has at most one source. Existing rows are not changed.

- **Feature rollback**: set `PERFORMANCE_ENABLED=false` (the default) and
  restart the backend. Search, details, and new saves return 503. Saved
  performances and their budgets keep working.
- **Application rollback**: deploy the previous image and keep the schema. On
  2026-12-22 the V16 code (`ec143fd`) was started against a V17 MySQL 9.7
  database: Flyway only logs that the schema is newer, and reading, budgeting,
  reordering, spending on, completing, reopening, removing, and deleting a trip
  with a saved performance all succeeded.
- **Limits while the previous image runs**: a saved performance appears as a
  place without an ID link (`attractionId` is null and `performanceId` is
  absent), `performanceId` in a save request is 400, and a removed performance
  cannot be restored. Nothing is lost; the links are back after rolling forward.
- **Do not drop `trip_places.performance_id` or `performances`** during a
  rollback. That would erase which performance a user saved. Clear them only in
  a new migration, after deciding what happens to saved places.

### V18: attraction fees (decision D47)

V18 only adds `attraction_fees`. It changes no existing table or row, and the
table holds public provider text that can be fetched again.

- **Feature rollback**: set `ATTRACTION_FEE_ENABLED=false` (the default) and
  restart the backend. Both lookups return 503 and nothing is fetched. Budgets
  already saved are ordinary place budgets and stay.
- **Application rollback**: deploy the previous image and keep the schema. On
  2026-12-22 the V17 code (`ceabc33`) was started against a V18 MySQL 9.7
  database, and its performance, trip, budget, and TourAPI sync tests passed.
  The previous image does not read the table, and the foreign key uses
  `ON DELETE CASCADE`, so it does not block that image either.
- **TourAPI quota on the day of a rollback**: the previous image gives the sync
  40 more calls, so the total can pass 1,000 only if the sync uses its whole
  share that day. The provider then answers with a quota error and the sync
  continues the next day.
- **Dropping the table** loses only the stored text. Do it in a new migration
  after the feature is abandoned.

### V19~V22: trip sharing (decision D48)

Four files, each a single atomic statement per table, so a failure rolls that
file back completely. Existing rows are not modified.

- **V19** creates `trip_members` (members other than the creator; the creator
  stays `trips.user_id`) and `trip_invitations`. No backfill: an existing trip
  is a trip with no members. Every foreign key is `ON DELETE CASCADE` or
  `SET NULL`, so an image that does not know these tables can still delete
  users and trips.
- **V20** adds `expenses.recorded_by_user_id` (FK `ON DELETE SET NULL`) and
  `recorded_by_tracked` (default FALSE). FALSE means unknown (rows created
  before V20 or by the previous image); TRUE with a NULL user means the
  recorder withdrew.
- **V21** replaces `uk_notifications_dedupe_key (dedupe_key)` with
  `uk_notifications_user_dedupe (user_id, dedupe_key)`, replaces the
  `(trip_id, user_id) -> trips(id, user_id)` foreign key with
  `trip_id -> trips(id)`, and appends `TRIP_INVITATION` and
  `TRIP_OWNERSHIP_TRANSFERRED` to the `type` enum. The old global key
  guarantees the new key is unique; the old foreign key guarantees the new
  one holds. The index `fk_notifications_trip_owner (trip_id, user_id)` stays
  and now backs the new foreign key.
- **V22** does the same foreign key replacement on `receipts`
  (`fk_receipts_trip_owner` -> `fk_receipts_trip`).

Adding a foreign key copies the table in MySQL 8. Check the row counts of
`expenses`, `notifications` and `receipts` before deploying; tens of
thousands of rows take seconds.

- **Application rollback**: deploy the previous image and keep the schema.
  `TripSharingMigrationTest` runs the previous image's trip, expense,
  receipt, notification and withdrawal SQL against V22. The creator keeps
  working; members cannot see shared trips (404) until the new image is back.
  Notification duplicates are still caught as `DuplicateKeyException`.
  Expenses written by the previous image show as "unknown recorder".
- **Known limit of the previous image**: its account withdrawal deletes trips
  by `trips.user_id` and does not know member rows, so withdrawing a creator
  fails with a foreign key error (HTTP 500) if a member left a receipt or a
  notification on that trip. Members only exist after sharing is turned on,
  so deploy V19~V22 with sharing off and turn it on after the release is
  stable. Sharing is now on by default; after members exist, rolling back to
  an image older than sharing keeps this limit until the new image is back.
  Turn sharing off first with `TRIP_SHARING_ENABLED=false` to stop new
  members while deciding.
- **Deploying again after a rollback**: nothing to repair; there is no
  backfill.
- **Dropping**: do not drop the tables or columns while members exist; that
  removes memberships and recorders.

### V23: tutorial completion (decision D49)

V23 adds the nullable column `users.tutorial_completed_at` and fills it with
the migration time (UTC) for every existing user, so they are not shown the
tutorial. No other column, including `updated_at`, is changed. Users created
later keep NULL until they finish or skip the tutorial.

- **Application rollback**: deploy the previous image and keep the schema. The
  previous image names its columns in every `users` statement, so registration,
  login, profile changes, and withdrawal keep working; it returns no
  `tutorialCompleted`, and `PUT /users/me/tutorial-completion` is 404. On
  2026-12-23 the V22 code (`8cc0e4c`) was run against a V23 MySQL 8.0 database: its
  registration, login, session, withdrawal, trip, and sharing tests passed (60).
- **Users who register while the previous image runs** have NULL and see the
  tutorial once after rolling forward. Completions already stored are kept.
- **If V23 fails between its two statements**, the column exists but existing
  users may still be NULL, and Flyway records a failed migration. Drop the
  column if it exists, run Flyway `repair`, and deploy again.
- **Dropping the column** loses only who has seen the tutorial. Do it in a new
  migration after the feature is abandoned.

## Deferred framework schema ownership

Spring Security and JJWT dependencies are commented out; Spring Batch is not
present. Springdoc is already present, and JPA uses `ddl-auto=validate` with
Flyway as the schema migrator. V2 does not activate authentication or Batch
runtime behavior.

When Spring Batch is introduced, Flyway will own the `BATCH_*` metadata
tables; disable Spring Batch's competing initializer. Do not enable both.
Version-aligned metadata migrations must be added before enabling Batch jobs.

JPA currently has no mapped domain entities, so Hibernate `validate` cannot
prove that the new tables match Java mappings. Add and validate mappings and
integration tests before using these tables from application code.
