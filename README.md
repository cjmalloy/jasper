# Jasper
Knowledge Management Server

[![Build & Test](https://github.com/cjmalloy/jasper/actions/workflows/test.yml/badge.svg)](https://cjmalloy.github.io/jasper/reports/latest-junit/)
[![Coverage](https://img.shields.io/endpoint?url=https://cjmalloy.github.io/jasper/reports/latest-junit/coverage-badge.json)](https://cjmalloy.github.io/jasper/reports/latest-junit/coverage/)
[![Gatling](https://github.com/cjmalloy/jasper/actions/workflows/gatling.yml/badge.svg)](https://cjmalloy.github.io/jasper/reports/latest-gatling/)
[![E2E](https://github.com/cjmalloy/jasper/actions/workflows/e2e.yml/badge.svg)](https://cjmalloy.github.io/jasper/reports/latest-e2e/)
[![Dependabot](https://img.shields.io/endpoint?url=https://cjmalloy.github.io/jasper/reports/dependabot-badge.json)](https://github.com/cjmalloy/jasper/security/dependabot)
[![OpenAPI](https://img.shields.io/badge/OpenAPI-1.5.6-brightgreen)](https://editor.swagger.io/?url=https://raw.githubusercontent.com/cjmalloy/jasper/refs/heads/master/src/main/resources/swagger/api.yml)
[![Artifact Hub](https://img.shields.io/endpoint?url=https://artifacthub.io/badge/repository/jasper)](https://artifacthub.io/packages/helm/jasper/jasper)

## Quickstart
To start the server, client, and database with a single admin user, run
the [quickstart](https://github.com/cjmalloy/jasper-ui/blob/master/quickstart/docker-compose.yaml)
docker compose file. See [Jasper App](https://github.com/cjmalloy/jasper-app) for an installable
electron wrapper.

See [Jasper-UI](https://github.com/cjmalloy/jasper-ui) for documentation on the reference client.

## Knowledge Management
Jasper is an open source knowledge management system. It provides a generic set of tools for dealing
with knowledge management style problems. Knowledge management type problems include:
* Business Intelligence
* Scientific Research
* Journalism
* Web Forums
* Wiki (Encyclopedia)
* Task Management
* Libraries
* Customer Support
* Collaborative Writing
* Personal Knowledge Management
* E-mail

Jasper can be configured to host all these products, individually or in combination.
Run it as an app or a website and connect them together to build a networked system.
Prevent data loss by having full or partial replication of data across the network.
Safely ingest external data sources with one-way replication.
Enforce conformity with a flexible data model, or simply collate unstructured reports.

### Security
Jasper uses Tag Based Access Control (TBAC) to assign fine grained access controls to any object in the
system. This system is simple and powerful, such that the entire security specification is contained
in a [small, readable file](https://github.com/cjmalloy/jasper/blob/master/src/main/java/jasper/security/Auth.java).

### Build your own client
Connect to Jasper with a custom client to give users a streamlined user experience. Frontend
developers can create a bespoke interface without needing to make any server side changes. Create custom
plugins and templates and ensure data shape with [JTD](https://jsontypedef.com/docs/jtd-in-5-minutes/)
schemas. Fork [the reference client](https://github.com/cjmalloy/jasper-ui) or use the
[OpenApi docs](https://editor.swagger.io/?url=https://raw.githubusercontent.com/cjmalloy/jasper/refs/heads/master/src/main/resources/swagger/api.yml) to generate API stubs.
See [Errors](./docs/errors.md) for the error codes returned by the API.

## Standards
Jasper is a standard data model and API. While JSON is used in this document, Jasper may be generalised
to other presentations, such as XML, YAML, or TOML.
Jasper defines five entity types, an access control model, and a plugin/templating system for extending
the model.
1. Ref
2. Ext
3. User
4. Plugin
5. Template

The main entity is the Ref, it represents a reference to an external resource. The main field in a Ref
is the URL field which can be a link to a web page, or a reference to any arbitrary resources predicated
by the URL scheme. Web content will of course use the http or https scheme. To reference a book,
one could use the [ISBN](https://en.wikipedia.org/wiki/ISBN) scheme (i.e. `isbn:978-3-16-148410-0`).
For comments, [Jasper-UI](https://github.com/cjmalloy/jasper-ui) uses a `comment` scheme followed by an arbitrary ID, usually a UUID
(i.e. `comment:75b36465-4236-4d64-8c78-027d87f3c072`). For hosting internal wikis, 
[Jasper-UI](https://github.com/cjmalloy/jasper-ui) uses a `wiki` scheme followed by the
[Wiki Page Name](https://en.wikipedia.org/wiki/Wikipedia:Page_name) (i.e. `wiki:John_Cena`).

Like the [OSI model](https://en.wikipedia.org/wiki/OSI_model), Jasper's data model is defined in layers:
1. **Identity Layer** - persistence of individual entities
2. **Indexing Layer** - query and transport of entities
3. **Application Layer** - custom modifications

## Tagging
Jasper support hierarchical tagging of Refs. Tags are not entities, they are strings with
regex `[_+]?[a-z0-9]+([./][a-z0-9]+)*`. Tags are part of the primary key for Tag-like entities, but no
entities need exist to use a tag.  
Refs have a list of tags which can be used for categorization, permissions, and plugins.  
There are three types of tags, which the type defined as a semantic ontology:
`public`, `+protected`, `_private` tags. The character prefix defines the type while also being
part of the tag itself. Therefore, no lookup is ever required to determine the tag type.
 * A public tag can be used freely by anyone. This includes tagging a Ref, or using it in a query.
 * A protected tag can freely be used in a query, but you cannot tag a Ref with a protected tag
unless it is in your [read access](#access-control) list.
 * A private tag cannot be used at all unless permission is given. When fetching a Ref that includes
private tags, they will be removed by the server prior to sending. See
[access control](#access-control) for more.

Tags may also be fully qualified by appending the origin. (i.e. `tag@origin`).  
Use forward slashes to define hierarchical tags (i.e. `people/murray/bill` or  `people/murray/anne`)

## Querying
When fetching a page or Refs a query may be specified. The query language uses simple set-like
operators to match Refs according to their tag list and Origin. You may use tags, origins, or
fully qualified tags (tag + origin). There is a special origin `@` which will match the
default origin `""` (the empty string).  
If a tag is not fully qualified it will match the wildcard origin `"@*"`. The `*`
wild card can be used to match anything on the default origin `""` (empty string).
Valid operators in a query are:
1. `:` and
2. `|` or
3. `!` not
4. `()` groups

Groups may be nested up to 64 levels deep, and may be negated with `!`. A negated group
matches anything the group does not match, so `!(a|b)` is the same as `!a:!b`, and
`!(a:b)` is the same as `!a|!b`. Double negations cancel out, so `!!(a)` and `!(!a)`
are the same as `a`.

Example queries:
 * `science`: All Refs that include the `science` tag
 * `science|funny`: All Refs that have either the `science` tag or the `funny` tag
 * `science:funny`: All Refs that have both the `science` tag and the `funny` tag
 * `science:!funny`: All Refs that have the `science` tag but do not have the `funny` tag
 * `(science|math):funny`: All Refs that have either the `science` or `math` tags, but
also the `funny` tag. This would match a ref with `['science', 'funny']`, `['math', 'funny']`,
but would not match `['science', 'math']`
 * `science:funny|math:funny`: Extended form of previous query. Would produce the exact same results.
 * `science:!(funny|politics)`: All Refs that have the `science` tag but have neither the `funny`
tag nor the `politics` tag. Same as `science:!funny:!politics`.
 * `music:people/murray`: All Refs that have the `music` tag and `people/murray` tag. It would also
match Refs with `['music', 'people/murray/anne']` or `['music', 'people/murray/bill']`

## Sorting
Jasper supports dynamic sorting on fields using arrow notation (`->`). This allows sorting by
any field within the `plugins`, `metadata`, `config`, or `external` JSONB columns without requiring
database schema changes.

**Sort Syntax:**
- Use `->` as the path separator to navigate fields
- Append `:num` suffix for numeric sorting (otherwise values sort as strings)
- Append `:len` suffix to sort by array length, origin nesting level, or tag levels
- Append `:geo(lon;lat)` suffix to sort by distance from a WGS84 point (ascending puts nearest first and missing/invalid values last)
- Use `[index]` notation for array element access (e.g., `external->ids[0]`)

The `:num` and `:len` suffixes are automatically applied to metadata fields, so you can use
`metadata->responses` instead of `metadata->responses:len`.

Refs missing the sorted value (or with a value of the wrong type for `:num`, `:len` or `:dur`) sort first ascending
and last descending. Response counts (`metadata->responses`, `metadata->plugins->…`, etc.) are never missing:
a Ref without responses counts as `0`. Sort by `metadata->newResponse` (latest new response, ignoring user URLs)
or `metadata->newReaction` (latest response created or updated, including user URLs) to find recent activity.
Both are missing until the first response, so Refs without responses sort last descending.

Refs can also be sorted by the value of a tag using `tags->{tag}`. The value is the first
sub-tag after the prefix of the first tag that has one. For example, `tags->plugin/title`
sorts on `hello` for the tag `plugin/title/hello`, and `tags->plugin/progress:num`
sorts numerically on `37` for the tag `plugin/progress/37/100` (ignoring `100` and any further sub-tags).
Append `:dur` to sort ISO-8601 durations (case-insensitive) by length, so
`tags->plugin/duration:dur` sorts `plugin/duration/pt90m` after `plugin/duration/pt1h`.
A bare `plugin/progress` tag is skipped, and a value that cannot be parsed counts as missing.

To index a tag value sort on PostgreSQL, add it to `hotTags` in the `_config/index` template config,
for example `{"hotTags": ["plugin/progress:num", "plugin/duration:dur"]}`. Hot tag indexes that are
removed from the list are dropped. Hot tags are ignored on SQLite.

### Filtering
Each `filter` is a sort column (including any `:num`, `:len` or `:dur` suffix), an operator and a value:
`{sort column}/{before|after|equals}/{value}`, the same format jasper-ui uses in its `filter` URL parameter.
* `before` keeps values strictly less than the value
* `after` keeps values strictly greater than the value
* `equals` keeps values equal to the value

The `filter` parameter can be repeated, and all filters must match. Missing values never match, but response counts
are never missing: a Ref without responses counts as `0`. Values cannot contain `/`, `->` or `,`. Plain text columns
like `url`, `title` or `tag` can be sorted but not filtered. Invalid filters are rejected with `400 Bad Request`.

The column decides how the value is read:
* Dates (`modified`, `published`, `created`, `metadata->newResponse` and `metadata->newReaction`) take an ISO-8601
  instant, e.g. `filter=modified/after/2024-01-01T00:00:00Z`. Use `Z` rather than an offset, or URL encode the `+`.
* Response counts (`metadata->plugins->{plugin}` and `metadata->remotePlugins->{plugin}`), vote sorts and `:num`
  columns take a number, `:len` columns and `metadata->responses` take a length, and `:dur` columns take an ISO-8601
  duration (`pt1h`).
* Everything else compares as text. String order depends on the database: PostgreSQL usually ignores case and
  accents except to break ties, while SQLite sorts capitals before lowercase.

Examples:
* `filter=metadata->newResponse/after/2024-01-01T00:00:00Z`: Refs with a new response since the start of 2024
* `filter=metadata->plugins->plugin/comment/after/0`: Refs with comments
* `filter=metadata->plugins->plugin/comment/equals/0`: Refs without comments
* `filter=metadata->remotePlugins->plugin/user/read/after/10`: Refs read by more than 10 users
* `filter=tags->plugin/progress:num/after/9&filter=tags->plugin/progress:num/before/50`: matches `plugin/progress/37/100`
* `filter=tags->plugin/duration:dur/before/pt1h`: matches `plugin/duration/pt10m25s`
* `filter=plugins->_plugin/cache->contentLength:num/after/1000`: Refs with a cached file over 1000 bytes
* `filter=plugins->plugin/test->ids:len/before/3`: Refs with fewer than three `ids`
* `filter=plugins->plugin/test->name/equals/kiwi`: Refs named `kiwi`
* `filter=plugins->plugin/geo/point:geo/bbox/-74.1;40.6;-73.8;40.9`: Refs whose geometry intersects the bounding box (`minLon;minLat;maxLon;maxLat`)
* `filter=plugins->plugin/place->location:geo/near/-73.9857;40.7484;5000`: Refs within 5000 meters of a WGS84 point (`lon;lat;meters`)

Spatial columns (`:geo`) read GeoJSON geometries, `Feature` and `FeatureCollection` objects (such as the jasper-ui
`plugin/geo/*` plugins), or `{lat, lng}` / `{lat, lon}` / `{latitude, longitude}` objects (WGS84, SRID 4326).
A `Point` at `[0, 0]` is treated as unset, and invalid shapes such as unclosed rings are repaired. On PostgreSQL,
PostGIS is enabled automatically when available, and `:geo` entries in `hotPlugins` (e.g. `"plugin/geo/point:geo"`)
build GiST spatial indexes for `bbox`, `near`, and `:geo(lon;lat)` distance sorts. Without PostGIS, PostgreSQL uses
approximate unindexed PL/pgSQL functions, and SQLite uses the same approximation as in-process functions.

Filters and sorts on private plugins or tags (`_plugin/...`) need read access, otherwise filters are rejected with
`403 Forbidden` and sorts are ignored.

`userResponse` / `noUserResponse` take user plugin tags (`plugin/user/...`) and match Refs the current user has
(or has not) responded to with that plugin, for example `noUserResponse=plugin/user/read` for unread Refs.

To make sorts and filters fast on PostgreSQL, list them in the `_config/index` template config, for example
`{"hotTags": ["plugin/progress:num"], "hotPlugins": ["plugin/test->size:num"], "hotResponses": ["plugin/comment"],
"hotRemoteResponses": ["plugin/user/read"]}`. Each entry indexes both the sort and the filters on that value.
See [DB Indices](#db-indices-_configindex-template).

### Filtering Exts, Users, Plugins and Templates
Exts, Users, Plugins and Templates take the same filters on their sort columns: `modified`, `origin:len`, `tag:len`
and `{field}->{path}[:num|:len|:geo]`, where `{field}` is `config` for Exts, `external` for Users, and `config`, `defaults`
and `schema` for Plugins and Templates. For example, `filter=config->pinned:len/after/0` matches Exts with pinned Refs,
`filter=external->ids:len/after/1` matches Users with more than one external ID, and
`filter=config->version:num/after/3` matches Plugins with a version over 3. Only mods can filter or sort Users by
`external`. These filters are not indexed.

## Modding
Jasper allows extensive modification with server reuse. Since changes are done by creating
Plugin and Template entities, server restarts are not required.  
This method of modding means that only client changes are required. The same Jasper server,
without any code modifications, can be used. The client can define and support its own Plugins
and Templates. This allows for much more flexible development, as writing client code (in particular
web clients) is much easier than writing server code. A developer with only front-end expertise 
can extend the Jasper model to support arbitrary applications.  
In order to extend the functionality of a Ref, a developer may choose a set of tags or URL scheme
and a convention by which they modify the semantics of a Ref. If a custom data model is also
required, a Plugin entity may be created which defines a
[JTD](https://jsontypedef.com/docs/jtd-in-5-minutes/) schema. A Plugin is a Tag-like entity. When
a Ref is tagged with a Plugin, the Plugin may be considered active for that Ref. The Ref may then
store data in its config field and the server will validate it according to the schema.  
Similarly, Ext entities may be created which extend the functionality of a tag. As Plugins define
custom data that can be stored in a ref, Templates may be created which allow custom data to be
stored in Ext entities and similarly validated according to their schema.

See [Jasper-UI](https://github.com/cjmalloy/jasper-ui) for examples of Plugins and Templates, such as:
* `plugin/thumbnail`: [This plugin](https://github.com/cjmalloy/jasper-ui/blob/master/src/app/mods/thumbnail.ts)
allows a Ref to include a URL to a thumbnail image.
* `plugin/progress`: Shows a progress bar for a tag like `plugin/progress/3/5`. If this plugin is
installed in an origin, the server tags origin push/pull Refs and RSS feed Refs with their progress while
long-running jobs are running, and removes the tag when they finish. Push/pull progress is estimated
from where the modified cursor is between its starting position and the latest modified date on the
source. These updates are silent: they do
not change the Ref's modified date. Updates are sent at most once every 5 seconds, so jobs that finish in
under 5 seconds add no tag.
* `user` Template: 
[This template](https://github.com/cjmalloy/jasper-ui/blob/master/src/app/mods/user.ts)
allows a user tag to customize their experience, such as subscribing to a list of tags to show
on their home page.

## Entities
There are two types of entities in Jasper:
1. Refs
2. Tags (including Exts, Plugins, Templates, and Users)

![entities](./docs/entities.png)
Origins are used to facilitate replication and multi-tenant operation. Each origin represents a
jasper instance that that entity originated from.
![origins](./docs/origins.png)

### Ref
Refs are the main data model in Jasper. A Ref defines a URL to a remote resource. Example:
```json 
{
  "url": "https://www.youtube.com/watch?v=9Gn4rmQTZek",
  "origin": "",
  "title": "Why does Science News Suck So Much?",
  "comment": "Sabine Hossenfelder",
  "tags": ["public", "youtube", "sabine"],
  "sources": [],
  "alternateUrls": [],
  "plugins": {
    "plugin/thumbnail": {"url": "https://...jpg"}
  },
  "metadata": {
    "responses": 0,
    "internalResponses": 0,
    "plugins": {},
    "modified": "2022-06-18T12:07:04.404272Z",
    "newResponse": "2022-06-18T12:07:04.404272000Z",
    "newReaction": "2022-06-18T12:07:04.404272000Z"
  },
  "published": "2022-06-18T12:00:07Z",
  "created": "2022-06-18T12:07:04.404272Z",
  "modified": "2022-06-18T12:07:04.404272Z"
}
```
Only the "url" field is required.

The combination of URL and Origin for a Ref must be unique and may be used as a Primary Composite Key.
Implementations may also make the modified date part of the composite primary key for version history.

**URL:** The url of the resource.  
**Origin:** The Origin this Ref was replicated from, or the empty string for local.  
**Title:** Optional title for this Ref.  
**Comment:** Optional comment for this Ref, usually markdown.  
**Tags:** A list of tags used to categorise this Ref. All tags must match the regex `[_+]?[a-z0-9]+([./][a-z0-9]+)*`  
**Sources:** A list of URLs which are sources for this Ref. These may or may not have a corresponding Ref
entity. If a source URL does correspond to a Ref, the published date of the source must predate the
published date of this Ref. This only applies when both Refs are non-internal. Internal Refs may cite any source.  
**Alternate URLs:** Alternate URLs which should be considered synonymous with the URL of this Ref. This
should be used as part of a uniqueness check when ingesting Refs.  
**Plugins:** A JSON object with plugin tags as fields and arbitrary JSON data defined by each respective
plugin. Must be valid according to each plugin's schema.  
**Metadata:** Optional data generated by the server for this resource. Includes response links (inverse
source lookup).  
**Published:** The published date of this resource. Default to create date if not known. This date must
be later than the published date of all sources. Internal Refs, and internal sources or responses, are
not checked.  
**Created:** Created date of this Ref.  
**Modified:** Last modified date of this Ref. If this is the same as the created date no modification
has occurred. Does not update if Metadata is modified.  

### Ext
An Ext is a Tag-like entity representing a Tag extension.
```json 
{
  "tag": "news",
  "origin": "",
  "name": "News",
  "config": {
    "pinned":[],
    "sidebar": ""
  },
  "modified": "2022-06-18T16:00:59.978700Z"
}
```
Only the "tag" field is required.

An Ext allows you to customise a Tag page. For example, you could set the sidebar text or pin some links.

The combination of Tag and Origin for a Ext must be unique and may be used as a Primary Composite Key.
Implementations may also make the modified date part of the composite primary key for version history.

**Tag:** The tag of this Ext. Must match the regex `[_+]?[a-z0-9]+([./][a-z0-9]+)*`
**Origin:** The Origin this Ext was replicated from, or the empty string for local.
**Name:** The display name of this Ext. Used to customise the page title for the Tag page.
**Config:** Arbitrary JSON data defined by Templates. Must be valid according to each template's schema.
**Modified:** Last modified date of this Ext

### User
A User is a Tag-like entity representing a user.

```json 
{
  "tag": "+user/charlie",
  "origin": "",
  "name": "Charlie Brown",
  "readAccess": [],
  "writeAccess": [],
  "tagReadAccess": [],
  "tagWriteAccess": [],
  "pubKey": "...",
  "external": {
    "ids": []
  },
  "modified": "2022-06-18T16:00:59.978700Z"
}
```
Only the "tag" field is required.

A User contains the access control information for the system. Access tags work in all
sub-origins.

The combination of Tag and Origin for a User must be unique and may be used as a Primary Composite Key.
Implementations may also make the modified date part of the composite primary key for version history.

**Tag:** The tag of this User. Must match the regex `[_+]user/[a-z0-9]+([./][a-z0-9]+)*`  
**Origin:** The Origin this User was replicated from, or the empty string for local.  
**Name:** The display name of this User. Used to customise the page title for the Tag page.  
**Read Access:** List of tags this user has complete read access to. Grants read access to all
entities with this tag.  
**Write Access:** List of tags this user has complete write access to. Grants write access to
all entities with this tag.  
**Tag Read Access:** List of tags this user can read. Only applies to Tag-like entities. Only needed
for private tags.  
**Tag Write Access:** List of tags this user can write. Only applies to Tag-like entities.  
**External IDs:** IDs used in an external auth system. Only used when external IDs are enabled.  
**Pub Key:** Base 64 encoded OpenSSH public key (`ssh-rsa` by default). Used for verifying signatures to validate authorship.  
**Modified:** Last modified date of this User.  

### Plugin
A Plugin is a Tag-like entity used to extend the functionality of Refs.
```json 
{
  "tag": "plugin/thumbnail",
  "origin": "",
  "name": "⭕️ Thumbnail",
  "config": {...},
  "defaults": {},
  "schema": {
    "optionalProperties": {
      "url": {"type": "string"},
      "width": {"type": "int32", "nullable": true},
      "height": {"type": "int32", "nullable": true}
    }
  },
  "modified": "2022-06-18T16:27:13.774959Z"
}
```
Only the "tag" field is required.

Tagging a ref with a Plugin tag applies that plugin to the Ref. The Ref plugin must contain valid
data according to the Plugin schema.  

The combination of Tag and Origin for a Plugin must be unique and may be used as a Primary Composite Key.
Implementations may also make the modified date part of the composite primary key for version history.

**Tag:** The tag of this Plugin. Must match the regex `[_+]?plugin/[a-z0-9]+([./][a-z0-9]+)*`  
**Origin:** The Origin this Plugin was replicated from, or the empty string for local.  
**Name:** The display name of this Ext. Used to customise the page title for the Tag page.  
**Config:** Arbitrary JSON.  
**Defaults:** Default plugin data if creating a new Ref with empty plugin data. May be any JSON value (object, array, or scalar).  
**Schema:** Json Type Def (JTD) schema used to validate plugin data in Ref.  
**Modified:** Last modified date of this Plugin.  

### Template
A Template is a Tag-like entity used to extend the functionality of Exts.
```json 
{
  "tag": "",
  "origin": "",
  "name": "Default Template",
  "config": {...},
  "defaults": {
    "pinned": []
  },
  "schema": {
    "properties": {
    "pinned": {"elements": {"type": "string"}}
  },
  "optionalProperties": {
    "sidebar": {"type": "string"}
    }
  },
  "modified": "2022-06-18T16:27:13.774959Z"
}
```
Only the "tag" field is required (can be the empty string).

The Tag in the case of a template is actually a Tag prefix. This Template matches all Exts
where its tag followed by a forward slash is a prefix of the Ext tag. In the case of the empty
string the Template matches all Exts.

The combination of Tag and Origin for this Template must be unique and may be used as a Primary Composite Key.
Implementations may also make the modified date part of the composite primary key for version history.

**Tag:** The tag of this Template. Must match the regex `[_+]?[a-z0-9]+([./][a-z0-9]+)*` or the empty string.  
**Origin:** The Origin this Template was replicated from, or the empty string for local.  
**Name:** The display name of this Template.  
**Config:** Arbitrary JSON.  
**Defaults:** Default Ext config if creating a new Ext with empty config.  
**Schema:** Json Type Def (JTD) schema used to validate Ext config.  
**Modified:** Last modified date of this Template.

## Layers
The jasper model is defined in layers. This is to facilitate lower level operations such as routing, querying,
and archiving.

### Identity Layer
The identity layer of the Jasper model defines how entities are stored or retrieved. A system operating
at this layer should be extremely lenient when validating entities. Only the identity fields of the
entity need to be considered. The identity fields are:  
1. Refs: (URL, Origin, Modified)
2. Tags: (Tag, Origin, Modified)

Together, the (Origin, Modified) keys represent the cursor of the entity, which is used in origin based
replication. 

### Indexing Layer
The indexing layer of the Jasper model adds tags to Refs. A system operating at this layer should support
tag queries, sorting, and filtering.

### Validation Layer
The validation layer of the Jasper model includes all entity fields. Plugins and Templates are validated
according to their schema.

#### Plugin and Template Inheritance
Plugins and Templates behave differently in how they inherit the fields of the parent Ext.
Plugins stack and templates merge.
For example, the Plugin `plugin/test` like:
```json
{
  "tag": "plugin/test",
  "schema": {
    "properties": {
      "test": { "type": "string" }
    }
  }
}
```
And the Plugin `plugin/test/this` like:
```json
{
  "tag": "plugin/test/this",
  "schema": {
    "properties": {
      "more": { "type": "string" }
    }
  }
}
```
If we use both of these plugins in the same Ref, both plugins would have their
data stacked, like:
```json
{
  "url": "test:1",
  "plugins": {
    "plugin/test": {
      "test": "data"
    },
    "plugin/test/this": {
      "more": "tests"
    }
  }
}
```
A template would merge all fields, overwriting at every stage, into a final result.
For example, the Template `a` like:
```json
{
  "tag": "a",
  "schema": {
    "properties": {
      "test": { "type": "string" }
    }
  }
}
```
And the Template `a/b` like:
```json
{
  "tag": "a/b",
  "schema": {
    "properties": {
      "more": { "type": "string" }
    }
  }
}
```
If we use both of these plugins in the same Ext, both plugins would have their
data merged, like:
```json
{
  "tag": "a/b/c",
  "config": {
    "test": "data",
    "more": "tests"
  }
}
```
If a child Template defines an overlapping field in the schema, it will override the parent type.

### Modding Layer
The modding layer of the Jasper model is entirely client side. No server changes are required in order to
support new plugins or templates.

## Cursor Replication
Distributed systems must make tradeoffs according to the [CAP theorem](https://en.wikipedia.org/wiki/CAP_theorem).
According to the CAP theorem you may only provide two of these three guarantees: consistency, availability,
and partition tolerance. Jasper uses an eventually consistent model, where availability and partition
tolerance are guaranteed. The modified date is used as a cursor to efficiently poll for modified records.

To replicate a Jasper instance simply create a Ref for that instance and tag it `+plugin/origin/pull`.
Add the `+plugin/cron` tag to schedule pulling, or add the `+plugin/user/run` response tag to pull a
single time.

The modified date of the last entity received will be stored and used for the next poll. When polling,
the Jasper server requests a batch of entities from the remote instance where the modified date is
after the last stored modified date, sorted by modified date ascending.

### Duplicate Modified Date
Jasper instances should enforce unique modified dates as the cursor for each entity type. Otherwise,
when receiving
a batch of entities, it's possible that the last entity you received has a modified date that is
exactly the same as another entity. If that is the case, requesting the next batch after that modified
date will skip such entities.

To prevent duplicate modified dates it's enough to add a single millisecond to the date until it
is unique.

## Deployment
Jasper is available in the following distributions:
 - [Docker image](https://github.com/cjmalloy/jasper/pkgs/container/jasper)
 - [Helm chart](https://artifacthub.io/packages/helm/jasper/jasper-ui)
 - [Jar](https://github.com/cjmalloy/jasper/releases/latest)

It supports the following configuration options:

| Environment Variable                                | Description                                                                                                                                                                            | Default Value (in prod)                                                                                                                                                                                                                                                                                                          |
|-----------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `SERVER_PORT`                                       | Port to listen for HTTP connections.                                                                                                                                                   | `8081`                                                                                                                                                                                                                                                                                                                           |
| `SPRING_PROFILES_ACTIVE`                            | Set the comma separated list of runtime profiles.                                                                                                                                      | `default`                                                                                                                                                                                                                                                                                                                        |
| `SPRING_DATASOURCE_URL`                             | PostgreSQL database connection string.                                                                                                                                                 | `jdbc:postgresql://localhost:5432/jasper`                                                                                                                                                                                                                                                                                        |
| `SPRING_DATASOURCE_USERNAME`                        | PostgreSQL database username.                                                                                                                                                          | `jasper`                                                                                                                                                                                                                                                                                                                         |
| `SPRING_DATASOURCE_PASSWORD`                        | PostgreSQL database password.                                                                                                                                                          |                                                                                                                                                                                                                                                                                                                                  |
| `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE`        | Database connections per server. Size the global `maxConcurrentRequests` at 2–4× this, and the per origin `_config/security` `maxConcurrentRequests` at the global limit ÷ the number of origins expected to be busy at once (at least a few). With a pool of `10`: global `20`–`40`, per origin `5`–`10`. | `10`                                                                                                                                                                                                                                                                                                                             |
| `SPRING_DATASOURCE_HIKARI_CONNECTION_TIMEOUT`       | Milliseconds a request waits for a database connection before failing with 503 `error.notAvailable`.                                                                               | `5000` (`30000` with SQLite)                                                                                                                                                                                                                                                                                                      |
| `JASPER_SQLITE_READ_POOL_SIZE`                      | Read-only database connections with SQLite, which always writes on a single connection. `0` shares it with reads. Ignored with in-memory databases.                                                                    | `10`                                                                                                                                                                                                                                                                                                                             |
| `JASPER_DEBUG`                                      |                                                                                                                                                                                        | `false`                                                                                                                                                                                                                                                                                                                          |
| `JASPER_LOCAL_ORIGIN`                               | The origin of this server. The local origin may be set to a sub origin via the `Local-Origin` header.                                                                                  | `""`                                                                                                                                                                                                                                                                                                                             |
| `JASPER_WORKLOAD`                                   | List of sub-origin sandboxes for worker nodes.                                                                                                                                         |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_WORKER`                                     | ID of the worker. Must end in a number which is used to index into JASPER_WORKLOAD to set the worker origin.                                                                           |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_ALLOW_USER_TAG_HEADER`                      | Allow pre-authentication of a user via the `User-Tag` header.                                                                                                                          | `false`                                                                                                                                                                                                                                                                                                                          |
| `JASPER_ALLOW_USER_ROLE_HEADER`                     | Allows escalating user role via `User-Role` header.                                                                                                                                    | `false`                                                                                                                                                                                                                                                                                                                          |
| `JASPER_ALLOW_AUTH_HEADERS`                         | Allow adding additional user permissions via `Read-Access`, `Write-Access`, `Tag-Read-Access`, and `Tag-Write-Access` headers.                                                         | `false`                                                                                                                                                                                                                                                                                                                          |
| `JASPER_MAX_ROLE`                                   | Highest role allowed to access the server. Users with a higher role will have their role reduced to this.                                                                              | `ROLE_ADMIN`                                                                                                                                                                                                                                                                                                                     |
| `JASPER_MIN_ROLE`                                   | Minimum role required to access the server.                                                                                                                                            | `ROLE_ANONYMOUS`                                                                                                                                                                                                                                                                                                                 |
| `JASPER_MIN_WRITE_ROLE`                             | Minimum role required to write to the server.                                                                                                                                          | `ROLE_VIEWER`                                                                                                                                                                                                                                                                                                                    |
| `JASPER_MIN_FETCH_ROLE`                             | Minimum role required to fetch external resources.                                                                                                                                     | `ROLE_USER`                                                                                                                                                                                                                                                                                                                      |
| `JASPER_MIN_CONFIG_ROLE`                            | Minimum role required to edit plugins and templates.                                                                                                                                   | `ROLE_ADMIN`                                                                                                                                                                                                                                                                                                                     |
| `JASPER_MIN_READ_BACKUPS_ROLE`                      | Minimum role required to download backups.                                                                                                                                             | `ROLE_ADMIN`                                                                                                                                                                                                                                                                                                                     |
| `JASPER_DEFAULT_ROLE`                               | Default role given to all users.                                                                                                                                                       | `ROLE_ANONYMOUS`                                                                                                                                                                                                                                                                                                                 |
| `JASPER_DEFAULT_READ_ACCESS`                        | Additional read access qualified tags to apply to all users.                                                                                                                           |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_DEFAULT_WRITE_ACCESS`                       | Additional write access qualified tags to apply to all users.                                                                                                                          |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_DEFAULT_TAG_READ_ACCESS`                    | Additional tag read access qualified tags to apply to all users.                                                                                                                       |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_DEFAULT_TAG_WRITE_ACCESS`                   | Additional tag write access qualified tags to apply to all users.                                                                                                                      |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_INGEST_MAX_RETRY`                           | Maximum number of retry attempts for getting a unique modified date when ingesting a Ref.                                                                                              | `5`                                                                                                                                                                                                                                                                                                                              |
| `JASPER_BACKUP_BUFFER_SIZE`                         | Size of buffer in bytes used to cache JSON in RAM before flushing to disk during backup.                                                                                               | `1000000`                                                                                                                                                                                                                                                                                                                        |
| `JASPER_RESTORE_BATCH_SIZE`                         | Number of entities to restore in each transaction.                                                                                                                                     | `500`                                                                                                                                                                                                                                                                                                                            |
| `JASPER_BACKFILL_BATCH_SIZE`                        | Number of entities to generate Metadata for in each transaction when backfilling.                                                                                                      | `100`                                                                                                                                                                                                                                                                                                                            |
| `JASPER_CASCADE_BATCH_SIZE`                         | Number of Refs marked for cascade to update source Metadata for in each run.                                                                                                           | `100`                                                                                                                                                                                                                                                                                                                            |
| `JASPER_CLEAR_CACHE_COOLDOWN_SEC`                   | Number of seconds to throttle clearing the config cache.                                                                                                                               | `2`                                                                                                                                                                                                                                                                                                                              |
| `JASPER_PUSH_COOLDOWN_SEC`                          | Number of seconds to throttle pushing after modification.                                                                                                                              | `1`                                                                                                                                                                                                                                                                                                                              |
| `JASPER_IMAGE_MAX_BYTES`                            | Maximum size in bytes of an image to generate a thumbnail for.                                                                                                                         | `209715200`                                                                                                                                                                                                                                                                                                                      |
| `JASPER_IMAGE_MAX_PIXELS`                           | Maximum pixel count (width * height) of an image to generate a thumbnail for.                                                                                                          | `500000000`                                                                                                                                                                                                                                                                                                                      |
| `JASPER_IMAGE_MAX_ASPECT_RATIO`                     | Maximum aspect ratio (long edge / short edge) of a thumbnail. More elongated images are cropped (top of tall, centre of wide). `0` disables cropping.                                  | `4`                                                                                                                                                                                                                                                                                                                              |
| `JASPER_STORAGE`                                    | Path to the folder to use for storage. Used by the backup system.                                                                                                                      | `/var/lib/jasper`                                                                                                                                                                                                                                                                                                                |
| `JASPER_NODE`                                       | Path to node binary for running javascript deltas.                                                                                                                                     | `/usr/local/bin/node`                                                                                                                                                                                                                                                                                                            |
| `JASPER_PYTHON`                                     | Path to python binary for running python scripts.                                                                                                                                      | `/usr/bin/python`                                                                                                                                                                                                                                                                                                                |
| `JASPER_SHELL`                                      | Path to shell binary for running shell scripts.                                                                                                                                        | `/usr/bin/bash`                                                                                                                                                                                                                                                                                                                  |
| `JASPER_CACHE_API`                                  | HTTP address of an instance where storage is enabled.                                                                                                                                  |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_SSH_CONFIG_NAMESPACE`                       | K8s namespace to write authorized_keys config map file to.                                                                                                                             | `default`                                                                                                                                                                                                                                                                                                                        |
| `JASPER_SSH_CONFIG_MAP_NAME`                        | K8s config map name to write `authorized_keys` file to.                                                                                                                                | `ssh-authorized-keys`                                                                                                                                                                                                                                                                                                            |
| `JASPER_SSH_SECRET_NAME`                            | K8s secret name to write the `host_key` file to.                                                                                                                                       | `ssh-host-key`                                                                                                                                                                                                                                                                                                                   |
| `JASPER_SECURITY_CONTENT_SECURITY_POLICY`           | Set the CSP header.                                                                                                                                                                    | `"sandbox allow-downloads allow-forms allow-modals allow-pointer-lock allow-popups allow-popups-to-escape-sandbox allow-presentation allow-scripts; default-src 'self'; frame-src 'self' data:; script-src 'self' 'unsafe-inline' 'unsafe-eval'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self' data:"` |
| `JASPER_OVERRIDE_SERVER_EMAIL_HOST`                 | Override the server email host.                                                                                                                                                        |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_MAX_SOURCES`                | Override the server max sources.                                                                                                                                                       |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_FUZZY_SEARCH`               | Override the server fuzzy search toggle.                                                                                                                                               |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_MOD_SEALS`                  | Override the server mod seals.                                                                                                                                                         |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_EDITOR_SEALS`               | Override the server editor seals.                                                                                                                                                      |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_AUDIT`                      | Override the server audit seal toggle.                                                                                                                                                 |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_WEB_ORIGINS`                | Override the server origins with web access.                                                                                                                                           |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_MAX_REPL_ENTITY_BATCH`      | Override the server maximum batch size for replicate controller.                                                                                                                       |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_SSH_ORIGINS`                | Override the server origins with SSH access.                                                                                                                                           |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_KEY_TYPE`                   | Override the server type of generated SSH keys.                                                                                                                                        |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_KEY_SIZE`                   | Override the server bits for generated SSH keys.                                                                                                                                       |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_MAX_PUSH_ENTITY_BATCH`      | Override the server maximum batch size for push replicate.                                                                                                                             |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_MAX_PULL_ENTITY_BATCH`      | Override the server maximum batch size for pull replicate.                                                                                                                             |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_SCRIPT_SELECTORS`           | Override the server tags and origins that can run scripts. Supports `@*`, `@origin.*` (one level).                                                                                     |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_SCRIPT_WHITELIST`           | Override the server list of whitelisted script SHA-256 hashes.                                                                                                                         |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_HOST_WHITELIST`             | Override the allowed hosts for fetches, RSS and oEmbed.                                                                                                                                |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_JASPER_WHITELIST`           | Override the allowed hosts for Jasper replication, SSH tunnels and cache API calls.                                                                                                     |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_SCIM_WHITELIST`             | Override the allowed hosts for SCIM and OAuth token requests.                                                                                                                          |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_HOST_BLACKLIST`             | Override the server list of blacklisted hosts.                                                                                                                                         |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_MAX_REQUESTS`               | Override the server global maximum HTTP requests (across all origins) every `maxRequestsPeriod`.                                                                                       | `500`                                                                                                                                                                                                                                                                                                                            |
| `JASPER_OVERRIDE_SERVER_MAX_REQUESTS_PERIOD`        | Override the server refresh period for the global `maxRequests` rate limit (e.g. `1s`).                                                                                                | `500ns`                                                                                                                                                                                                                                                                                                                          |
| `JASPER_OVERRIDE_SERVER_MAX_CONCURRENT_REQUESTS`    | Override the server global maximum concurrent HTTP requests (across all origins).                                                                                                      | `500`                                                                                                                                                                                                                                                                                                                            |
| `JASPER_OVERRIDE_SERVER_MAX_CONCURRENT_SCRIPTS`     | Override the server maximum concurrent script executions.                                                                                                                              | `100_000`                                                                                                                                                                                                                                                                                                                        |
| `JASPER_OVERRIDE_SERVER_MAX_CONCURRENT_FNS`         | Override the server maximum concurrent function executions.                                                                                                                            | `100_000`                                                                                                                                                                                                                                                                                                                        |
| `JASPER_OVERRIDE_SERVER_MAX_CONCURRENT_WEBHOOKS`    | Override the server maximum concurrent webhook executions.                                                                                                                             | `100_000`                                                                                                                                                                                                                                                                                                                        |
| `JASPER_OVERRIDE_SERVER_MAX_CONCURRENT_REPLICATION` | Override the server maximum concurrent replication push/pull operations.                                                                                                               | `3`                                                                                                                                                                                                                                                                                                                              |
| `JASPER_OVERRIDE_SERVER_MAX_CONCURRENT_FETCH`       | Override the server maximum concurrent fetch operations (scraping).                                                                                                                    | `10`                                                                                                                                                                                                                                                                                                                             |
| `JASPER_OVERRIDE_SERVER_STORAGE`                    | Override the server default storage provider (`local`, `gcs` or `s3`). Setting `local` clears the default bucket.                                                                      |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_STORAGE_BUCKET`             | Override the server default storage bucket. An empty value clears it.                                                                                                                  |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SERVER_STORAGE_ROUTES_0_BUCKET`    | Override the server storage routes. Set `_STORAGE`, `_NAMESPACES`, `_TENANTS` and `_CDN_BASE_URL` the same way. Any set value replaces all template routes, an empty list clears them. |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SECURITY_MODE`                     | Override the security mode for all origins.                                                                                                                                            |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SECURITY_CLIENT_ID`                | Override the security clientId for all origins.                                                                                                                                        |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SECURITY_BASE64_SECRET`            | Override the security base64Secret for all origins.                                                                                                                                    |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SECURITY_SECRET`                   | Override the security secret for all origins.                                                                                                                                          |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SECURITY_JWKS_URI`                 | Override the security jwksUri for all origins.                                                                                                                                         |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SECURITY_SAML_CERTIFICATE`         | Override the security samlCertificate for all origins.                                                                                                                                 |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SECURITY_USERNAME_CLAIM`           | Override the security usernameClaim for all origins.                                                                                                                                   |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SECURITY_VERIFIED_EMAIL_CLAIM`     | Override the security verifiedEmailClaim for all origins.                                                                                                                              | `unset`                                                                                                                                                                                                                                                                                                                          |
| `JASPER_OVERRIDE_SECURITY_DEFAULT_USER`             | Override the security defaultUser for all origins.                                                                                                                                     |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SECURITY_TOKEN_ENDPOINT`           | Override the security tokenEndpoint for all origins.                                                                                                                                   |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SECURITY_SCIM_ENDPOINT`            | Override the security scimEndpoint for all origins.                                                                                                                                    |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_OVERRIDE_SECURITY_MAX_REQUESTS`             | Override the security maximum HTTP requests per origin every `maxRequestsPeriod` for all origins.                                                                                      | `50`                                                                                                                                                                                                                                                                                                                             |
| `JASPER_OVERRIDE_SECURITY_MAX_REQUESTS_PERIOD`      | Override the security per origin refresh period for the `maxRequests` rate limit for all origins (e.g. `1s`).                                                                          | `500ns`                                                                                                                                                                                                                                                                                                                          |
| `JASPER_OVERRIDE_SECURITY_MAX_CONCURRENT_REQUESTS`  | Override the security maximum concurrent HTTP requests per origin for all origins.                                                                                                     | `0`                                                                                                                                                                                                                                                                                                                              |
| `JASPER_OVERRIDE_SECURITY_MAX_CONCURRENT_SCRIPTS`   | Override the security maximum concurrent script executions per origin for all origins.                                                                                                 | `5`                                                                                                                                                                                                                                                                                                                              |
| `JASPER_CORES`                                      | Set the number of processors available to the JVM. Only applies to the docker container.                                                                                               |                                                                                                                                                                                                                                                                                                                                  |
| `JASPER_GC`                                         | Select the JVM garbage collector (`g1gc`, `parallel`, or `zgc`). Only applies to the docker container.                                                                                 | `g1gc`                                                                                                                                                                                                                                                                                                                           |
| `JASPER_HEAP`                                       | Set both max and initial heap size for the JVM. Only applies to the docker container.                                                                                                  | `512m`                                                                                                                                                                                                                                                                                                                           |

### Configuration Templates
Jasper uses special templates in the root origin to configure server-wide and per-origin settings.
These templates are automatically generated with default values if they do not exist.

#### Server Config (`_config/server` Template)
The `_config/server` template is installed in the root origin (the local origin for this server)
and controls server-wide settings. It is automatically created on startup if it does not exist.

If the current node is running as a worker in origin @worker, the config used will be
`_config/server/worker` in the local origin (not the worker origin). This allows you to assign
different nodes to run different workloads.

| Field                      | Description                                                                                     | Default Value                              |
|----------------------------|-------------------------------------------------------------------------------------------------|--------------------------------------------|
| `emailHost`                | Email host used for sending emails.                                                             | `jasper.local`                             |
| `maxSources`               | Maximum number of sources allowed per Ref.                                                      | `1000`                                     |
| `fuzzySearch`              | Fuzzy and substring matching in Ref search.                                                     | `true`                                     |
| `modSeals`                 | List of tags that act as mod seals (protected tags that only mods can add/remove).              | `["_moderated"]`                           |
| `editorSeals`              | List of tags that act as editor seals.                                                          | `["plugin/qc"]`                            |
| `cursorSeals`              | Seals removed on every non-admin edit. System edits (e.g. replication) keep them.               | `["seal", "+seal", "_seal"]`               |
| `audit`                    | Record the editor as `_seal/user/...`, or `_seal/system/[<worker>/]<timestamp>` for system edits. | `false`                                    |
| `webOrigins`               | Whitelist of origins allowed web access. Supports wildcards.                                    | `[""]` (root origin only)                  |
| `maxReplEntityBatch`       | Maximum batch size for the replicate controller.                                                | `500`                                      |
| `sshOrigins`               | Whitelist of origins allowed to open SSH tunnels.                                               | `[""]` (root origin only)                  |
| `keyType`                  | Type of generated SSH keys: `ed25519`, `ecdsa` or `rsa`.                                        | `"rsa"`                                    |
| `keySize`                  | Bits for `ecdsa` (256, 384 or 521) and `rsa` keys.                                              | `521` (ecdsa), `4096` (rsa)                |
| `maxPushEntityBatch`       | Maximum batch size for push replication.                                                        | `5000`                                     |
| `maxPullEntityBatch`       | Maximum batch size for pull replication.                                                        | `5000`                                     |
| `scriptSelectors`          | Whitelist of selectors (tag + origin) to run scripts. Supports `@*`, `@origin.*` (one level).   | `[""]` (root origin only)                  |
| `scriptWhitelist`          | Whitelist of script SHA-256 hashes allowed to run. If empty, all scripts are allowed.           | `null` (all allowed)                       |
| `hostWhitelist`            | Allowed hosts for fetches, RSS and oEmbed.                                                      | `null` (public hosts)                      |
| `jasperWhitelist`          | Allowed hosts for replication, WebSocket pulls, SSH tunnels and cache API calls.                | `null` (public hosts)                      |
| `scimWhitelist`            | Allowed hosts for SCIM and OAuth token requests.                                               | `null` (see below)                         |
| `hostBlacklist`            | Blocked hosts for all three lists. Takes precedence over every whitelist.                      | `["*.local"]`                              |
| `maxConcurrentScripts`     | Maximum concurrent script executions server-wide.                                               | `100_000`                                  |
| `maxConcurrentFns`         | Maximum concurrent function executions server-wide.                                             | `100_000`                                  |
| `maxConcurrentWebhooks`    | Maximum concurrent webhook executions server-wide.                                              | `100_000`                                  |
| `maxConcurrentReplication` | Maximum concurrent replication push/pull operations.                                            | `3`                                        |
| `maxRequests`              | Global maximum HTTP requests across all origins every `maxRequestsPeriod`.                      | `500`                                      |
| `maxRequestsPeriod`        | Refresh period for the global `maxRequests` rate limit (ISO-8601 duration).                     | `"PT0.0000005S"` (500 nanoseconds)         |
| `maxConcurrentRequests`    | Global maximum concurrent HTTP requests across all origins.                                     | `500`                                      |
| `maxConcurrentFetch`       | Maximum concurrent fetch operations (scraping).                                                 | `10`                                       |
| `storage`                  | Default storage provider: `local`, `gcs` or `s3`.                                               | `"local"`                                  |
| `storageBucket`            | Default storage bucket. Never served by a CDN.                                                  | `""`                                       |
| `storageRoutes`            | Storage routes by tenant and namespace. The first match wins.                                   | `[]`                                       |

The three whitelists are independent. A nonempty list permits only matching hosts, including for
public destinations. An empty or unset list allows public hosts only, without falling back to
another list. Private and shared IPv4 addresses (`100.64.0.0/10`) require explicit permission.
`*.example.com` matches subdomains but not `example.com`.

With no `scimWhitelist`, the operator can also specify private identity services using
`JASPER_OVERRIDE_SECURITY_SCIM_ENDPOINT` and `JASPER_OVERRIDE_SECURITY_TOKEN_ENDPOINT`.
Each override applies only to its own endpoint. Tenant `_config/security` settings do not grant
this exception. `hostBlacklist` still applies.

#### Security Config (`_config/security` Template)
The `_config/security` template is installed per-origin to configure authentication and authorization
settings. Each tenant can have their own security configuration. It is automatically used with default
values if it does not exist. Security settings are inherited from parent origins if not set.

Additional identity providers can be installed to `_config/security/*` templates in the same origin, such as
`_config/security/saml` and `_config/security/okta`. Each one is a separate, complete security config supported
in parallel with `_config/security`: nothing is merged or inherited between them, so each needs its own `mode`,
credentials, `clientId`, claims, etc. Identity providers without a `mode` are skipped. A token only has to pass
one of them: it is checked against `_config/security` first (if it has a `mode`), then each `_config/security/*`
identity provider in tag order, and the first one that validates the token is used for its claims.
Security configs are only inherited from the parent origin when an origin has no `_config/security` or
`_config/security/*` configs at all. Otherwise only the configs in the origin are used.
`JASPER_OVERRIDE_SECURITY_*` overrides only apply to `_config/security`.

| Field                    | Description                                                                                      | Default Value                             |
|--------------------------|--------------------------------------------------------------------------------------------------|-------------------------------------------|
| `mode`                   | Authentication mode (`jwt`, `jwks` or `saml`).                                                   | `""` (none)                               |
| `clientId`               | Client ID for OAuth2/JWT authentication, or the SAML Audience (SP entity ID).                    | `""`                                      |
| `base64Secret`           | Base64 encoded secret for JWT validation.                                                        | `""`                                      |
| `secret`                 | Plain text secret for JWT validation (alternative to base64Secret).                              | `""`                                      |
| `jwksUri`                | URI to JWKS endpoint for token validation.                                                       | `""`                                      |
| `samlCertificate`        | PEM encoded X.509 certificates of the SAML identity provider.                                    | `""`                                      |
| `tokenEndpoint`          | OAuth2 token endpoint.                                                                           | `""`                                      |
| `scimEndpoint`           | SCIM endpoint for user management.                                                               | `""`                                      |
| `usernameClaim`          | JWT claim to use as the username.                                                                | `sub`                                     |
| `externalId`             | Enable external ID matching for users.                                                           | `false`                                   |
| `emailDomainInUsername`  | Include email domain in username.                                                                | `false`                                   |
| `rootEmailDomain`        | Root email domain for the server.                                                                | `""`                                      |
| `verifiedEmailClaim`     | JWT claim for verified email status.                                                             | `verified_email`                          |
| `authoritiesClaim`       | JWT claim for user authorities/roles.                                                            | `auth`                                    |
| `readAccessClaim`        | JWT claim for read access tags.                                                                  | `readAccess`                              |
| `writeAccessClaim`       | JWT claim for write access tags.                                                                 | `writeAccess`                             |
| `tagReadAccessClaim`     | JWT claim for tag read access.                                                                   | `tagReadAccess`                           |
| `tagWriteAccessClaim`    | JWT claim for tag write access.                                                                  | `tagWriteAccess`                          |
| `minRole`                | Minimum role for basic access.                                                                   | `ROLE_ANONYMOUS`                          |
| `minWriteRole`           | Minimum role for writing.                                                                        | `ROLE_VIEWER`                             |
| `minFetchRole`           | Minimum role for fetching external resources.                                                    | `ROLE_USER`                               |
| `minConfigRole`          | Minimum role for admin configuration.                                                            | `ROLE_ADMIN`                              |
| `minReadBackupsRole`     | Minimum role for downloading backups.                                                            | `ROLE_ADMIN`                              |
| `defaultRole`            | Default role given to every user.                                                                | `ROLE_ANONYMOUS`                          |
| `defaultUser`            | Default user tag given to logged out users.                                                      | `""`                                      |
| `defaultReadAccess`      | Default read access tags for all users.                                                          | `null`                                    |
| `defaultWriteAccess`     | Default write access tags for all users.                                                         | `null`                                    |
| `defaultTagReadAccess`   | Default tag read access tags for all users.                                                      | `null`                                    |
| `defaultTagWriteAccess`  | Default tag write access tags for all users.                                                     | `null`                                    |
| `maxRequests`            | Maximum HTTP requests per origin every `maxRequestsPeriod` for this origin.                      | `50`                                      |
| `maxRequestsPeriod`      | Refresh period for the per origin `maxRequests` rate limit (ISO-8601 duration).                  | `"PT0.0000005S"` (500 nanoseconds)        |
| `maxConcurrentRequests`  | Maximum concurrent HTTP requests per origin. Requests over the limit get 429. `0` is unlimited.  | `0`                                       |
| `maxConcurrentScripts`   | Maximum concurrent script executions per origin.                                                 | `5`                                       |
| `scriptLimits`           | Per-origin script execution limits. Map of selector patterns to max concurrent value.            | `{}` (empty)                              |

#### DB Indices (`_config/index` Template)
The `_config/index` template is installed in the root origin and selects which `ref` table indices
exist. On startup, and whenever the template changes, each enabled index is created if it is missing
and each disabled index is dropped.

| Field                | Description                                                                                                                                | Default Value |
|----------------------|--------------------------------------------------------------------------------------------------------------------------------------------|---------------|
| `tags`               | GIN indices on tags and expanded tags (PostgreSQL only), and indices for sorting and filtering by `tags:len` and `metadata->expandedTags`. | `true`        |
| `sources`            | GIN index on sources (PostgreSQL only), and an index for sorting and filtering by `sources:len`.                                           | `true`        |
| `alts`               | GIN index on alternate URLs (PostgreSQL only), and an index for sorting and filtering by `alternateUrls:len`.                              | `true`        |
| `responses`          | GIN index on responses metadata (PostgreSQL only), and an index for sorting and filtering by `metadata->responses`.                        | `true`        |
| `internalResponses`  | GIN index on internal responses metadata (PostgreSQL only), and an index for sorting and filtering by `metadata->internalResponses`.       | `true`        |
| `fulltext`           | Full text search index.                                                                                                                    | `true`        |
| `fulltextLanguage`   | PostgreSQL text search configuration (`simple`, `japanese`, ...). Changing it rewrites and locks the `ref` table (PostgreSQL only).        | `"english"`   |
| `fuzzy`              | Fuzzy and substring search indices: `pg_trgm` GIN on Ref title/URL and Ext/User/Plugin/Template tag/name (PostgreSQL only).                | `true`        |
| `published`          | Index on the published date.                                                                                                               | `true`        |
| `modified`           | Index on the modified date.                                                                                                                | `true`        |
| `created`            | Index on the created date, used when sorting and filtering by `created`.                                                                   | `true`        |
| `title`              | Index on the title, used when sorting by `title`.                                                                                          | `true`        |
| `origin`             | Indices on the origin and origin nesting, used when sorting and filtering by `origin` and `origin:len`.                                    | `true`        |
| `newResponse`        | Index on `metadata->newResponse`, used when sorting and filtering by it.                                                                   | `true`        |
| `newReaction`        | Index on `metadata->newReaction`, used when sorting and filtering by it.                                                                   | `true`        |
| `ignored`            | Partial index on Refs marked `ignored` during replication, used by pull batches.                                                           | `true`        |
| `cascade`            | Partial index on Refs waiting for a metadata cascade.                                                                                      | `true`        |
| `regen`              | Partial index on Refs waiting for metadata regeneration (background backfill).                                                             | `true`        |
| `hotTags`            | Tag value sorts and filters to index (PostgreSQL only), see [Sorting](#sorting).                                                           | `[]` (empty)  |
| `hotPlugins`         | Plugin value sorts and filters to index (PostgreSQL only), see [Filtering](#filtering).                                                    | `[]` (empty)  |
| `hotResponses`       | Plugins whose local response counts are indexed for sorts and filters (PostgreSQL only).                                                   | `[]` (empty)  |
| `hotRemoteResponses` | Plugins whose response counts from all origins are indexed for sorts and filters (PostgreSQL only).                                        | `[]` (empty)  |

### Profiles
Setting the active profiles is done through the `SPRING_PROFILES_ACTIVE` environment
variable. Multiple profiles can be activated by adding them all as a comma
separated list.

For production use the `prod` profile should be active. For testing, the `dev` profile will
enable additional logging.

To enable JWT Token Authentication activate the `jwt` profile.
Either set the `_config/security` template in the Origin receiving traffic:
```json
{
  "mode": "jwt",
  "clientId": "",
  "base64Secret": "",
  "secret": "",
  "jwksUri": "",
  "usernameClaim": "",
  "tokenEndpoint": "",
  "scimEndpoint": ""
}
```
or set the environment variable overrides:
- Set `JASPER_OVERRIDE_SECURITY_MODE` to either `jwt` or `jwks` 
- Set `JASPER_OVERRIDE_SECURITY_CLIENT_ID`
- For `jwt` set `JASPER_OVERRIDE_SECURITY_BASE64_SECRET`
- For `jwks` set `JASPER_OVERRIDE_SECURITY_JWKS_URI`

To enable SAML Authentication activate the `saml` profile and set the `_config/security` template:
```json
{
  "mode": "saml",
  "samlCertificate": "-----BEGIN CERTIFICATE-----\n...\n-----END CERTIFICATE-----",
  "clientId": "",
  "verifiedEmailClaim": ""
}
```
or set `JASPER_OVERRIDE_SECURITY_MODE` to `saml` and `JASPER_OVERRIDE_SECURITY_SAML_CERTIFICATE`.
Send the base64 encoded SAML 2.0 Response or Assertion from the identity provider as the `Bearer` token.
The Response or Assertion must be signed by one of the `samlCertificate` certificates, and encrypted
assertions are not supported. SAML reuses the same fields as JWT: `clientId` is the required Audience
(SP entity ID, when blank the assertion must have no Audience), and SAML attributes are read as claims by
`usernameClaim`, `verifiedEmailClaim`, `authoritiesClaim` and the `*AccessClaim` fields. The subject NameID
is the `sub` claim, so the default `usernameClaim` uses it. Multiple attribute values, including repeated attributes, are joined with commas
and the AuthnInstant is the login time (assertions without an AuthnStatement have none, and an AuthnInstant more than 60 seconds in the future is rejected). Subject confirmations
must include a `bearer` confirmation with its own unexpired `NotOnOrAfter`. `OneTimeUse` and unknown conditions are rejected, since
the assertion is reused as a Bearer token until it expires. Activate both the `jwt` and `saml` profiles to use `jwt`, `jwks` and `saml`
identity providers in the same origin, for example `_config/security` with `jwks` and `_config/security/saml` with `saml`.

If your user management server supports SCIM, you can enable the `scim` profile to manage users.
Requires the `_config/security` clientId, secret, and scimEndpoint set. Or
`JASPER_OVERRIDE_SECURITY_CLIENT_ID`, `JASPER_OVERRIDE_SECURITY_BASE64_SECRET`, 
and `JASPER_OVERRIDE_SECURITY_SCIM_ENDPOINT`
environment variable.

The `storage` profile is required for backups, caches, or preloading static files. Use the `JASPER_STORAGE` environment
variable to change the location of the storage folder.

The `gcs` profile enables storing files in Google Cloud Storage buckets, and the `s3` profile enables storing files in
AWS S3 (or an S3-compatible service such as MinIO or Cloudflare R2) buckets, allowing multiple pods to share storage.
Both profiles may be active at the same time. The `storage` profile is the master switch: the `gcs` and `s3` profiles
do nothing unless the `storage` profile is also active. Objects are keyed as `tenant/namespace/id`. Storage providers
and buckets are set in the `_config/server` template and can be changed at runtime. Each tenant and namespace is
stored by the first matching route in `storageRoutes`, or by the default `storage` provider and `storageBucket`.
The storage provider is one of `local` (the local storage folder), `gcs` or `s3`. A route with no `storage` uses the
default storage provider. The `gcs` and `s3` storage providers require a bucket and their profile, and `local` does not
use a bucket. These can be overridden with the `JASPER_OVERRIDE_SERVER_STORAGE`, `JASPER_OVERRIDE_SERVER_STORAGE_BUCKET`
and `JASPER_OVERRIDE_SERVER_STORAGE_ROUTES_*` environment variables. A route with no `namespaces` matches every namespace,
and a route with no `tenants` matches every tenant (use `default` for the default tenant). Set `cdnBaseUrl` on a
route to the CDN host serving its bucket. Cached M3U8 manifests for those routes then link their segments to the CDN
instead of the proxy, and the segments are cached in the background. Objects in S3 buckets served by a CDN are stored
with a content type and `Content-Disposition: inline`. To keep private files out of public buckets, CDN
routes must list their namespaces, and a bucket used by a CDN route can't be the default bucket or be used by a route
without a CDN. Segments cached before their route had a CDN stay behind the proxy. If the config is invalid at
startup, the server still starts so the config can be fixed, but storage is unavailable until it is. Later invalid
configs are logged and ignored, keeping the previous routes:
```json
{
  "storage": "gcs",
  "storageBucket": "jasper-private",
  "storageRoutes": [
    { "bucket": "jasper-public", "namespaces": ["cache"], "cdnBaseUrl": "https://cdn.example.com" },
    { "storage": "s3", "bucket": "jasper-tenant-private", "tenants": ["@tenant"] }
  ]
}
```
For example, to keep the cache in S3 and everything else, such as backups, in local storage:
```json
{
  "storage": "local",
  "storageRoutes": [
    { "storage": "s3", "bucket": "jasper-public", "namespaces": ["cache"], "cdnBaseUrl": "https://cdn.example.com" }
  ]
}
```
GCS credentials are resolved with Application Default Credentials, such as GKE Workload Identity Federation.
S3 credentials are resolved with the default AWS credentials provider chain, such as environment variables or EKS IAM
roles for service accounts. Set the S3 region with `APPLICATION_STORAGE_S3_REGION` (defaults to `us-east-1`). Set
`APPLICATION_STORAGE_S3_ENDPOINT` only for S3-compatible services; leave it blank for AWS S3.
Zip archives are staged in a temporary file while they are read or written, so each pod needs enough local disk for
the largest backup stored in a bucket. Set the staging folder with the `APPLICATION_STORAGE_TMP_DIR` environment
variable (defaults to `java.io.tmpdir`).

The `preload` profile lets you preload static files. Zip files in the preload folder
`$JASPER_STORAGE/default/preload`. If `$JASPER_LOCAL_ORIGIN` is set,
`$JASPER_STORAGE/$JASPER_LOCAL_ORIGIN/preload` is used.

The `scripts` profile enables server side scripting through the `plugin/delta` Plugin.

The `fn` and `webhook` profiles enable [functions and webhooks](#functions-and-webhooks). They do not need the
`scripts` profile.

The `no-metadata` profile skips response metadata (sources/responses) for relay-only servers. See [Metadata](#metadata).

The `archive` profile keeps previous versions of Refs, Exts, Users, Plugins and Templates by adding the
modified date to the primary key. It is intended for backup/replication and investigations, not for direct
use. Only PostgreSQL is supported, and enabling the `archive` profile is a one-way migration: going back to
non-archive mode requires manually deleting old versions and restoring the original primary keys.
 * Replication works the same as a regular server: pulling from a regular server stores each new modified
   date as a new version, and a regular server pulling from an archive receives every version in modified
   order, keeping the latest.
 * Older versions of Refs are marked obsolete, the same as obsolete copies of a Ref from other origins.
   Lookups by URL and origin return the latest version. Only the latest version in each origin is ranked by
   `plugin/pinned`, so an older pinned version never outranks a newer one.
 * Template schemas and defaults only use the newest version of each template.
 * Every new modified date adds a version. Pushes and pulls retain deletor tags and `plugin/delete` Refs
   and never remove rows. Validation may fill defaults or normalize published dates; disable it on pulls
   to avoid these changes. API pushes of newer Users can also inherit missing keys and external IDs.
 * Local writes are dated after the newest version in their origin, even if a pushed version is dated later
   than the local clock, so they always become the current version. Silent Ref writes add a version dated
   1µs after the Ref's newest version.
 * A blank version (only the key and dates set) is a tombstone. A Ref tagged `plugin/delete` is also a
   tombstone. If the current version is a tombstone, single lookups treat the item as deleted. This includes
   items that were created blank.
 * A deletor tag (`<tag>/deleted`) received for an Ext, User, Plugin or Template is stored as its own item and
   does not hide the tag it deletes. Only a blank current version does.
 * Deleting adds a blank version and sends the regular delete notice. Re-creating a deleted item adds another
   version, and the tombstone stays in the history.
 * Deleting a tombstone, or a deletor tag, prunes every version of the item and its deletor tag in that
   origin. Only versions modified at or before the start of the prune are removed. This is a local action
   using the existing delete permissions: no delete notice is sent and it is not replicated.
 * Once a Ref is deleted, only moderators and admins can re-create or prune it, since its tombstone has no tags.
   Replication is not affected.
 * Writing to pulled origins is not supported, including silent writes, which can move the pull cursor.
 * Concurrent local creates or updates of the same item are not serialized. Both may succeed; no data is lost.
 * Page and count results for Exts, Users, Plugins and Templates include older and deleted versions.
 * A regular server pulling from an archive stores blank versions as normal, empty items.
 * User logins, SSH (tunnel) authorized keys and email recipients only use the current version of each User
   or Ext, skipping deleted ones.

## Access Control
Jasper uses a combination of simple roles and Tag Based Access Control (TBAC). There are five
hierarchical roles which cover broad access control, Admin, Mod, Editor, User, and Viewer. The
Anonymous role is given to users who are not logged in.
Roles are hierarchical, so they include any permissions granted to a preceding role.
 * `ROLE_ANONYMOUS`: read access to public tags and Refs.
 * `ROLE_VIEWER`: logged in user. Can be given access to private tags and Refs.
 * `ROLE_USER`: can post refs. Has read/write access to their user tag.
 * `ROLE_EDITOR`: can add/remove public tags to any post they have read access to.
 * `ROLE_MOD`: can read/write any tag or ref except plugins and templates.
 * `ROLE_ADMIN`: complete access to origin and sub-origins. Root admin can access all origins Can read/write plugins
and templates, perform backups and restores.

Tags are used to provide fine-grained access to resources. For Refs, the list of tags are considered.
For Tags entities, their tag is considered.

The tag permissions are stored in the User entities:
 * Tag Read Access
   * Can read tag
   * Can add tag
 * Tag Write Access
   * Can edit tag Ext
 * Read Access (Refs and Tags)
   * Can read ref with tag
   * Can read tag
   * Can add tag
 * Write Access (Refs and Tags)
   * No public tags
   * Can write ref with tag
   * Can edit tag Ext

The protected and private versions of the User entity are merged when
calculating the tag access lists.
If external IDs are enabled, all matching users by external ID are also merged.

### Special URL Schemas

### Cache
URLs that have the `cache:` scheme represent items stored in a file cache.
Most URLs with a resource in a file cache have a standard `https:` scheme,
as they are just a cache of a resource that exists elsewhere.
When a file is pushed into the cache (such as a generated thumbnail), it is
generated a random `cache:<uuid>` URL.

#### Tag URLs
URLs that point to a tag, such as `tag:/history` ignore regular tagging access rules.
Instead, you can access this Ref if you can access the tag it points to.

#### User URLs
URLs that point to a user tag, such as `tag:/+user/chris` are always owned by the user.
These specials URLs can also be used to store per-plugin config data,
such as `tag:/+user/chris?url=tag:/kanban`.
Visibility of plugin setting can be set on a per-user, per-plugin basis.
For convenience, the user URL is used if a blank URL is passed to the tagging response controller.
This allows you to quickly ensure settings are initialized and fetch / edit Ref plugins and tags to read settings.
If a tag are passed, for example `kanban`, the default is the kanban user settings Ref: `tag:/+user/chris?url=tag:/kanban`.
If a blank URL and a blank tag are passed, the default is the generic user settings Ref: `tag:/+user/chris`.
User plugins, which follow the template `plugin/user`, may **only** be added to user URL Refs.

### Special Tags
Some public tags have special significance:
 * `public`: everyone can read
 * `internal`: don't show in UI normally, count separately in metadata
 * `locked`: No edits allowed (tagging is allowed, but not removing plugin data)

### Multi-tenant
Users only have read-access to their own origin and sub-origins.
For example, if a tenant has origin `@test`, they can also read `@test.other`. As usual, writing to
origins other than your own is never allowed.

### Access Tokens
When running the system with JWT authentication, roles may be added as claims.  
For example:
```json
{
  "sub": "username",
  "auth": "ROLE_USER"
}
```

Note: The claim names may be changed with the `JASPER_USERNAME_CLAIM`
and `JASPER_AUTHORITIES_CLAIM` properties.

## Backup / Restore
Jasper has a built-in backup system for mods and/or admins. Regular users should instead replicate to a separate jasper instance.
In order to use the backup system, the `storage` profile must be active.

## Validation
When ingesting entities, Jasper performs the following validation:
 * Fields must not exceed their maximum length
 * URLS are valid according to the regex `(([^:/?#]+):)?(//([^/?#]*))?([^?#]*)(\?([^#]*))?(#(.*))`
 * Tags are valid according to their respective prefix and the general tag regex `[_+]?[a-z0-9]+([./][a-z0-9]+)*`
 * If a Ref has plugins present, any plugin data must conform to the plugin's schema
 * If an Ext matches a template prefix, any config must conform to all matching templates merged schemas

Plugin and Template schemas are in JTD, which only validates the shape of the data. In addition
to total bytes of the entity, these are the only server side data validations performed. No security related
validations should be required on Ref or Ext data, so client side validation should be sufficient in most cases.
Error checking should be the first part of any script parsing user input as part of a workflow.
We always want to err on the side of accepting well-shaped data rather than rejecting it, as server validation
errors rejecting valid user input are infuriating and very common. Error correction can happen as a follow-up step
if the client validation was somehow circumvented.

Validation failures return an error code in the `message` field. See [Errors](./docs/errors.md) for every
error code, category and HTTP status.

## Metadata
Jasper uses metadata generation to pre-compute graph connections. This allows us to store derived data outside
of the main data model and keeps our queries join free.

Jasper generates the following metadata in Refs:
 * List of responses: This is an inverse lookup of the Ref sources. Excludes any Refs with the internal tag.
 * List of internal responses: This is an inverse lookup of the Ref sources that include the internal tag.
 * Plugin response counts: The number of responses with each plugin from the same origin as the Ref.
   Use these to ignore replicated responses (e.g. logs or run markers).
 * Remote plugin response counts: The total number of responses with each plugin, from all origins under the
   root origin. Use these to include replicated responses (e.g. comments).
 * List of user plugin responses: User URLs of responses with that plugin. User URLs are qualified with the
   origin of the response (e.g. `tag:/user/alice@remote?url=...`), so users only see their own.
   The current user is always matched in the origin they are logged in to, so the `userResponse` and
   `noUserResponse` filters (which take plugin tags) only match responses from that user in that origin.
   Protected and private user URLs (`tag:/+user/alice` and `tag:/_user/alice`) are recorded as `tag:/user/alice`.
   Regenerating metadata for an origin only rebuilds the user URLs of that origin, user URLs from other
   origins are kept.
 * Obsolete: flag set if another origin contains a higher ranked version of this Ref. Only one version of each
   Ref is not obsolete: the newest one, unless the `plugin/pinned` plugin is installed in the root origin. Then
   versions tagged `plugin/pinned` in the root origin rank highest, followed by versions tagged `plugin/pinned` in
   other origins, followed by everything else. The newest version wins within a rank. Use the Add Tags of a
   `+plugin/origin/pull` or `plugin/script/feed` to pin everything from a remote origin or RSS feed.
   Installing or removing `plugin/pinned` marks every Ref with a pinned version for regen, so existing versions
   are ranked again by the backfill.

Metadata is never transferred during replication. A simplified version is sent over the client API, with
counts for each response type, total plugin response counts from all origins (`remotePlugins`), and user plugin
responses for the current user.

When a Ref is created or updated, the metadata of the first two entries in its sources list is updated immediately,
along with any of the first two entries in its previous sources list that were removed. If the Ref has more than two
sources, or more removed sources remain, the Ref itself is marked with the `cascade` flag, and the cascade updates the
remaining sources in the background and sends the metadata updates over websockets. When a Ref is deleted without revealing a shadowed version,
all of its sources are updated immediately; otherwise the revealed version uses the same two-source/cascade process. Like backfill, the cascade
runs for origins selected by `+plugin/cascade` in the `scriptSelectors` of the server config, and can be
disabled on a node with the `no-cascade` profile, so these updates can be delegated to a separate node.

Relay-only servers that just store and forward Refs can skip response metadata with the `no-metadata` profile.
Lists of responses, plugin responses and user plugin responses are not generated, the metadata of sources is not
updated, and the cascade is disabled. Expanded tags and the obsolete flag are still tracked.

## Server Scripting
When the `scripts` profile is active, scripts may be attached to Refs with either the `plugin/delta` tag or the
`plugin/script` tag.
Only admin users may install scripts and they run with very few guardrails. A regular user may invoke the script
by tagging a Ref. The tagged ref will be serialized as UTF-8 JSON and passed to stdin. Environment variables will
include the API endpoint as `JASPER_API`. Return a non-zero error code to fail the script and attach an error log.
The script should by writing UTF-8 JSON to stdout of the form:

```json
{
  "ref": [],
  "ext": [],
  "user": [],
  "plugin": [],
  "template": []
}
```

These entities will either be created or updated, as necessary.

Adding the `+plugin/error` tag will prevent any further processing. Remove the `+plugin/error` tag to retry.
You can also attach any error logs for the user to see by replying to the delta with the `+plugin/log` tag. Logs should
be tagged `internal` to prevent clutter, and should match the visibility of the parent delta (`public` or not) with the
same owner so the user can clear the logs as desired.

### Delta Scripts
Any Refs with a `plugin/delta` tag will run the attached script when modified.

You can use this to mark the input Ref as completed by either:
1. Removing the `plugin/delta` tag
2. Adding a `+plugin/delta` Plugin response

Here are examples that reply in all uppercase:

#### Remove the `plugin/delta` tag:
Use this approach when a script could be run multiple times to create multiple outputs.
```javascript
const whatPlugin = {
  tag: 'plugin/delta/what',
  config: {
    timeoutMs: 30_000,
    language: 'javascript',
    // language=JavaScript
    script: `
      const ref = JSON.parse(require('fs').readFileSync(0, 'utf-8'));
      const louderRef = {
        url: 'yousaid:' + ref.url,
        sources: [ref.url],
        comment: ref.comment.toUpperCase(),
      };
      louderRef.tags = ref.tags = ref.tags.filter(t => t !== 'plugin/delta/what' && !t.startsWith('plugin/delta/what/'));
      console.log(JSON.stringify({
        ref: [ref, louderRef],
      }));
    `,
  },
};
```

#### Add the `+plugin/delta` Plugin response:
This is the recommended approach as it does need to modify existing Refs and
is less likely for a bug to cause an infinite loop.
```javascript
const whatPlugin = {
  tag: 'plugin/delta/what',
  config: {
    timeoutMs: 30_000,
    language: 'javascript',
    // language=JavaScript
    script: `
      const ref = JSON.parse(require('fs').readFileSync(0, 'utf-8'));
      const louderRef = {
        url: 'yousaid:' + ref.url,
        sources: [ref.url],
        comment: ref.comment.toUpperCase(),
        tags: ['+plugin/delta/what']
      };
      console.log(JSON.stringify({
        ref: [louderRef],
      }));
    `,
  },
};
```

### Cron scripts
Any Refs with a `plugin/script` tag will run the attached script when the `+plugin/cron` tag is also present.
The `+plugin/cron` tag contains plugin data with a default interval of 15 minutes:
```json
{
  "interval": "PT15M"
}
```

When the `+plugin/cron` tag is present the script will be run repeatedly at the interval specified. Removing the
`+plugin/cron` tag will disable the script.

#### Example
Here is a script that outputs the current time:
```javascript
const timePlugin = {
  tag: 'plugin/script/time',
  config: {
    timeoutMs: 30_000,
    language: 'javascript',
    // language=JavaScript
    script: `
      const uuid = require('uuid');
      const ref = JSON.parse(require('fs').readFileSync(0, 'utf-8'));
      const timeRef = {
        url: 'comment:' + uuid.v4(),
        sources: [ref.url],
        comment: '' + new Date(),
        tags: ['public', 'time']
      };
      console.log(JSON.stringify({
        ref: [timeRef],
      }));
    `,
  },
};
```

### Functions and webhooks
Templates can also expose scripts over HTTP. They are enabled with the `fn` and `webhook` profiles.
Use functions for browser requests (CSRF protection on writes) and webhooks for service-to-service requests
without CSRF tokens.

| Endpoint                    | Template                            |
|-----------------------------|-------------------------------------|
| `/api/v1/fn/{tag}`          | `_fn/{tag}` or `fn/{tag}`           |
| `/pub/api/v1/webhook/{tag}` | `_webhook/{tag}` or `webhook/{tag}` |

Without a `{tag}`, the bare `_fn`/`fn` or `_webhook`/`webhook` Template runs.

The script receives the request on stdin (`httpMethod`, `path`, `queryStringParameters`, `headers`, `body`,
`isBase64Encoded`).
The script writes a normal bundle, plus an optional Lambda `response`:

```json
{
  "ref": [],
  "response": {
    "statusCode": 200,
    "headers": { "Cache-Control": "max-age=60" },
    "body": "{\"ok\": true}",
    "isBase64Encoded": false
  }
}
```

Without a `response` the server returns `204 No Content`. Set `isBase64Encoded` to return binary data.
Bundle entities are created or updated in the origin of the request. If a database write fails, the request is still returned as generated, so use the API to write from inside the script to
check if a write has succeeded.
Like other scripts, the Template must match the `scriptSelectors` of the origin and the per origin script limits
apply. Server-wide, functions and webhooks are limited by `maxConcurrentFns` and `maxConcurrentWebhooks` instead of
`maxConcurrentScripts`. Requests over a limit get `503 Service Unavailable`.

You may restrict access to a function or webhook by adding `role` or `auth` to the config.  
`role` is the minimum role required (none by default).  
`auth` is a list of tags the user must have write access to.

Webhooks also check the `mode`: `none` (default), `token` (`Authorization: Bearer {secret}`), or `hmac`
(signature of the body in `X-Signature`). `token` and `hmac` require a `secret` in a private `_webhook/` Template.
The `header`, `prefix`, `algorithm` (default `HmacSHA256`) and `encoding` (`hex` or `base64`) can be configured.

You can set the origin for the webhook or function request with the `?origin` query parameter.
It defaults to the `Local-Origin` of the request. Use an empty `?origin=` to select the default origin.

## Remote Origin
The `+plugin/origin` tag marks a Ref as a Remote Origin and associates it with a local alias. These may be either pulled from or pushed to.
```json
{
  "optionalProperties": {
    "local": { "type": "string" },
    "remote": { "type": "string" },
    "proxy": { "type": "string" }
  }
}
```

**Local:** Local alias for the remote origin.  
**Remote:** Remote origin to query, or blank for the default.  
**Proxy:** Alternate URL to replicate from.  

## Replicating Remote Origin
The `+plugin/origin/pull` tag can be used to replicate remote origins. Since this plugin
extends `+plugin/origin`, we already have the `local` and `remote`
fields set.
```json
{
  "optionalProperties": {
    "query": { "type": "string" },
    "batchSize": { "type": "int32" },
    "websocket": { "type": "boolean" },
    "cachePrefetch": { "type": "boolean" },
    "cacheProxy": { "type": "boolean" },
    "cacheProxyPrefetch": { "type": "boolean" },
    "validatePlugins": { "type": "boolean" },
    "stripInvalidPlugins": { "type": "boolean" },
    "validateTemplates": { "type": "boolean" },
    "stripInvalidTemplates": { "type": "boolean" },
    "addTags": { "elements": { "type": "string" } },
    "removeTags": { "elements": { "type": "string" } }
  }
}
```

**Query:** Restrict results using a query. Can not use qualified tags as replication only works on a single origin at
a time. If you want to combine multiple origins into one, create multiple `+plugin/origin` Refs.
**Batch Size:** The max page size to pull each request.  
**Websocket:** Listen to websocket cursor updates to pull.  
**Cache Prefetch:** Attempt to pull cached files while pulling Refs.  
**Cache Proxy:** Proxy all resources files through this origin's cache, not just cached files.
**Cache Proxy Prefetch:** Attempt to pull all resources files through this origin's cache while pulling Refs.
**Validate Plugins:** Flag to enable, disable plugin validation.  
**Strip Invalid Plugins:** If plugin validation is enabled, strip invalid plugins instead of skipping invalid Refs.  
**Validate Templates:** Flag to enable, disable template validation.  
**Strip Invalid Template:** If template validation is enabled, strip invalid templates instead of skipping invalid Exts.
**Add Tags:** Tags to apply to any Refs replicated from this origin.  
**Remove Tags:** Tags to remove from any Refs replicated from this origin.  

## Pushing to a Remote Origin
The `+plugin/origin/push` tag can be used to replicate remote origins. Since this plugin
extends `+plugin/origin`, we already have the `local` and `remote`
fields set.
```json
{
  "optionalProperties": {
    "query": { "type": "string" },
    "batchSize": { "type": "int32" },
    "pushOnChange": { "type": "boolean" },
    "cache": { "type": "boolean" }
  }
}
```

**Query:** Restrict push using a query. Can not use qualified tags as replication only works on a single origin at
a time. If you want to combine multiple origins into one, create multiple `+plugin/origin` Refs.
**Batch Size:** The max page size of entities to push.  
**Push On Change:** Push entities immediately after modification.
**Cache:** Also push cached files.  

Only entities that the signing users of the `+plugin/origin/push` Ref (its `+user` or `_user` tags) can read are
pushed. Each signing user is given the default roles and the role on their local user entity. If there are several
signing users, anything one of them can read is pushed. An unsigned Ref pushes only what the default (logged out) user
can read. If no signing user can read the local origin, nothing is pushed and the Ref is tagged `+plugin/error`.
The data in pushed entities is filtered the same way as API responses: tags and plugins that no signing user can read
are removed from Refs, and hidden read/write access tags and external IDs are removed from Users. Only signing users
that can read the Ref or User itself are considered when filtering its data.

### Logs and errors on replicated origins
A pulled origin is a copy of a remote server. Its users and user tags (`_user/*`, `+user/*`) belong to the remote
server and mean nothing locally. The local users that matter are the owners of the `+plugin/origin` Ref, which lives
in the owning origin (usually `""`).

There are two kinds of writes:
 * **Plugin data** on a Ref in a pulled origin, such as the `_plugin/cache` ban/error marker written after a failed cache
   fetch. It is written silently into the pulled origin (`Tagger.silentPlugin`). A new Ref is marked `ignored` in its
   metadata, so it is not counted in the pull cursor (`modifiedAfter`) and is never sent during replication (pull or
   push). Pulled Refs are also marked `ignored` while a batch is ingested. Once the whole batch is ingested, the flag is
   cleared in one update on every ignored Ref up to the newest pulled Ref. A failed batch therefore never moves the
   cursor, and the retry starts again from the last complete batch. Ignored Refs do not publish a cursor update; the
   cursor update for the batch is published after the flag is cleared, so chained replication sees it. An existing
   Ref keeps its `modified`, so the pull cursor never moves past remote entries.
 * **Logs** (`+plugin/log` Refs with an `error:<uuid>` URL). They are stamped with `modified = now`, so they are never
   written into a pulled origin. They are redirected to the origin that owns the `+plugin/origin` Ref.

Rule: pulled origins only get silent writes that do not move the pull cursor; logs go to the owning origin. This depends
on whether the origin is a pull target, not on whether it is a sub origin. Local (non-replicated) sub origins keep their
own logs.

Redirected logs are tagged with the local owners of the `+plugin/origin` Ref, so they can read them (as can admins and
mods, and everyone if the parent Ref is `public`). User tags from the pulled Ref belong to the remote server and are
never copied. `+plugin/error` is never added to a Ref in a pulled origin.

Push errors (including a `403` from the remote) are logged on the `+plugin/origin` Ref and tag it `+plugin/error`,
which disables push on change until the tag is removed. They never fail the request that saved the Ref.

### Replication batches
Entities are replicated in batches sorted by `modified`, starting after the cursor, until a batch is not full.
On a `413 Payload Too Large` the batch size is halved (logged on the `+plugin/origin` Ref) and doubled again after
each successful batch. A push skips an entity that is too large on its own. A pull cannot skip entities on the
remote, so it stops with `+plugin/error`. Errors that would fail the same way on every run (client errors other than
`408` and `429`, unreadable responses, or a batch that does not advance the cursor) also add `+plugin/error`
instead of being retried forever. Connection errors and `5xx` are retried on the next run.

## Random Number Generator

The `plugin/rng` tag can be used to generate random numbers. Random numbers are generated whenever editing, creating, or
pushing a Ref replaces an existing Ref of a different origin. When a new random number is generated it is represented in
hex
in the tag `+plugin/rng/6d7eb8ebb38a47d29c6a6cbc9156a1a3`, for example. When replicated, random numbers will not be
overwritten so that spectators may verify the results. Editing of a Ref that is already the latest
version across all origins will preserve the existing random number or lack thereof. This ensures random numbers can't
be farmed, as you cannot generate a new number without cooperation from another origin.

When delegating rng to a trusted server, users push their updates to that server and replicate the results.  
When playing on mutually replicating servers, each server is trusted to generate their own rng.

## Release Notes
* [v1.5](./docs/release-notes/jasper-1.5.md)
* [v1.4](./docs/release-notes/jasper-1.4.md)
* [v1.3](./docs/release-notes/jasper-1.3.md)
* [v1.2](./docs/release-notes/jasper-1.2.md)
* [v1.1](./docs/release-notes/jasper-1.1.md)
* [v1.0](./docs/release-notes/jasper-1.0.md)

## Developing
Run a dev server with `docker compose up`.  
Run a supporting dev database and cache with `docker compose up db redis -d`.  
The dev database is plain PostgreSQL, so spatial queries use the approximate fallback functions.  
If your dev database volume was created with the old PostGIS image, reset it with `docker compose down -v` first.

### Build

Run `docker build -t jasper .` to build the project.

### Running unit tests

Run `docker build --target=test -t jasper-tests .` to build the tests.  
Run `docker run -it jasper-tests` to execute the unit tests.

### Running end-to-end tests

See [Jasper-UI Playwright Tests](https://github.com/cjmalloy/jasper-ui/actions/workflows/playwright.yml).
