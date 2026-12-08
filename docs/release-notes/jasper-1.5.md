# v1.5 Release Notes

This release includes changes accumulated since v1.4.0. Only the latest minor release line gets fixes.

## Server

* Replaced the per-field filter parameters with a single repeatable `filter` parameter on the Ref, Ext, User, Plugin and Template page and count endpoints, in the same `{sort column}/{before|after|equals}/{value}` format jasper-ui uses. This also replaces the `filterBefore`, `filterAfter` and `filterEquals` parameters from earlier 1.5 releases. Anything you can sort by, you can filter by: e.g. `filter=modified/after/2024-01-01T00:00:00Z`, `filter=tags->plugin/progress:num/before/50`, `filter=plugins->_plugin/cache->contentLength:num/after/1000`, `filter=metadata->remotePlugins->plugin/user/read/after/10` for Refs read by more than 10 users, or `filter=config->pinned:len/after/0` for Exts. Filters use the same expression as the sort, so the same indexes apply. Filters on private plugins or tags need read access, like sorts. See the [README filtering section](../../README.md#filtering).
* Removed `modifiedBefore`, `modifiedAfter`, `publishedBefore`, `publishedAfter`, `createdBefore`, `createdAfter`, `responseBefore`, `responseAfter`, `tagBefore`, `tagAfter`, `pluginBefore`, `pluginAfter`, `pluginResponse`, `noPluginResponse`, `remotePluginResponse` and `noRemotePluginResponse` from the page and count endpoints. Use the `filter` parameter instead:
  * `filter=modified/after/{date}` instead of `modifiedAfter={date}`
  * `filter=metadata->newResponse/after/{date}` instead of `responseAfter={date}`
  * `filter=tags->{tag}/after/{value}` instead of `tagAfter=tags->{tag}/{value}`, and the same for `pluginAfter`
  * `filter=metadata->plugins->{plugin}/after/0` instead of `pluginResponse={plugin}`
  * `filter=metadata->plugins->{plugin}/equals/0` instead of `noPluginResponse={plugin}`
  * `metadata->remotePlugins->{plugin}` instead of `remotePluginResponse` / `noRemotePluginResponse`

  The replication endpoints keep `modifiedAfter`.
* Removed the unused `noDescendents`, `noSources` and `noResponses` filters.
* Removed the `metadata->modified` sort, use `metadata->newResponse` instead.
* JSONB and tag value sorts (`tags->…`, `plugins->…`, `config->…`, `external->…`, `defaults->…`, `schema->…`, `metadata->newResponse` and `metadata->newReaction`) now sort missing values first ascending and last descending, instead of as `''` or `0`. Values that are not a number (`:num`), not an array (`:len`) or not a duration (`:dur`) count as missing. Metadata counts still count missing as `0`.
* Added `created` to the `_config/index` template (enabled by default) to index sorting and filtering by `created`.
* Added `title` to the `_config/index` template (enabled by default) to index sorting by `title`.
* Added fuzzy and substring Ref search, using the PostgreSQL `pg_trgm` extension with GIN trigram indices on `ref` title/URL and `ext`, `users`, `plugin`, and `template` tag/name. Fuzzy search is toggled by `fuzzySearch` in `_config/server` and its indices by `fuzzy` in `_config/index` (both enabled by default).
* The `tags`, `sources`, `alts`, `responses` and `internalResponses` options of the `_config/index` template now also index sorting and filtering by `tags:len`, `metadata->expandedTags`, `sources:len`, `alternateUrls:len`, `metadata->responses` and `metadata->internalResponses`, on PostgreSQL and SQLite.
* `newResponse`, `newReaction`, `hotTags`, `hotPlugins`, `hotResponses` and `hotRemoteResponses` indexes now also serve filters. Each hot plugin builds one index for its filters and both sort directions.
* Added PostGIS spatial support: filter JSONB geometry fields (`:geo`, supporting GeoJSON geometries, `Feature` and `FeatureCollection` such as the jasper-ui `plugin/geo/*` plugins, and `{lat, lng}`/`{lat, lon}`/`{latitude, longitude}`) with `bbox/{minLon};{minLat};{maxLon};{maxLat}` and `near/{lon};{lat};{meters}`, sort by distance with `:geo({lon};{lat})`, and index `:geo` plugin columns with GiST indexes via `hotPlugins` in `_config/index`. PostGIS is enabled automatically on PostgreSQL when available. Without it, PostgreSQL uses approximate unindexed PL/pgSQL functions, and SQLite uses the same approximation as in-process functions.
* Only mods can filter or sort Users by `external`, since it is hidden from other users. Non-mods get `403 Forbidden` for `external->` filters on Users, and `external->` sorts are ignored.
* Added the `+plugin/delta/regen` tag to regenerate the metadata of a single Ref. With the `scripts` profile, the server removes the tag and marks the Ref for regen by the backfill.

## Upgrading

* Clients must switch to the new filter parameters; the removed parameters are ignored.
* Existing `newResponse`, `newReaction`, `hotTags` and `hotPlugins` indexes are dropped and rebuilt on startup to match the new sort order.
* Full-text search now indexes only the first 15,000 characters of `comment`, and fuzzy search no longer uses `comment`. Before starting with PostgreSQL, run the following (rewrites the `ref` table, so take a backup and expect writes to block), then clear the changed checksums with `UPDATE DATABASECHANGELOG SET MD5SUM = NULL;`:
  ```sql
  DROP INDEX IF EXISTS ref_comment_trgm_index;
  DROP INDEX IF EXISTS ref_fulltext_index;
  ALTER TABLE ref DROP COLUMN IF EXISTS textsearch_en;
  ALTER TABLE ref ADD COLUMN textsearch_en tsvector GENERATED ALWAYS AS (
    setweight(to_tsvector('english', coalesce(title, '')), 'A') ||
    setweight(to_tsvector('english', left(coalesce(comment, ''), 15000)), 'B') ||
    setweight(to_tsvector('english', url), 'C')) STORED;
  CREATE INDEX ref_fulltext_index ON ref USING GIN(textsearch_en);
  ```
