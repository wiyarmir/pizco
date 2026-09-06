# Schema subset

`Tool.inputSchema` (`eu.orellana.pizca.schema.Schema`) is a small, closed set of node kinds.
Tool authors describe arguments with it; `SchemaValidator` enforces it as the wire/schema-validity
check (step 1 of the [execution contract](decisions/0002-core-execution-contract.md)), before typed
decoding and policy.

## Kinds

- **`Str`** — string. Optional `enum` (allow-list of exact string values), `minLength`, `maxLength`.
- **`Bool`** — boolean.
- **`Num`** — number (floating point). Optional `minimum`/`maximum`, both **inclusive**.
- **`Int`** — integer. Optional `minimum`/`maximum` (`Long`), both **inclusive**. Rejects
  non-integral numbers (e.g. `1.5`) and values outside the `Long` range.
- **`Arr`** — array of a single `items` schema. Optional `minItems`/`maxItems`.
- **`Obj`** — object with named `properties` (each a `Schema`). `required` defaults to *all*
  property keys — an argument is optional only if explicitly excluded from `required`.
  `additionalProperties: false` is always emitted; there is no way to allow unknown properties.
- **`Nullable`** — wraps an inner schema; renders as `anyOf: [inner, {"type": "null"}]`. A JSON
  `null` is valid **only** against a `Nullable` node — no other kind accepts `null`.

Every kind carries an optional `description`.

## JSON Schema rendering

`Schema.toJsonSchema()` renders a JSON Schema (2020-12-compatible) subset used to advertise tools
to a model:

- `Str` → `{"type": "string", "enum"?, "minLength"?, "maxLength"?}`
- `Bool` → `{"type": "boolean"}`
- `Num` → `{"type": "number", "minimum"?, "maximum"?}`
- `Int` → `{"type": "integer", "minimum"?, "maximum"?}`
- `Arr` → `{"type": "array", "items": <schema>, "minItems"?, "maxItems"?}`
- `Obj` → `{"type": "object", "properties": {...}, "required": [...], "additionalProperties": false}`
- `Nullable` → `{"anyOf": [<inner>, {"type": "null"}]}`

`required` is always emitted explicitly (even when it equals every key) so a model-facing consumer
never has to infer the default. Every kind also renders its optional `"description"` key, when set,
alongside the fields above.

## Validation rules (`SchemaValidator`)

`SchemaValidator.validate(schema, value)` returns an empty list when valid, otherwise a list of
`SchemaViolation(path, message)` entries (JSONPath-style `path`, e.g. `$.name`, `$.items[2].id`).

- **Null handling**: a JSON `null` is a violation against every kind except `Nullable`; against
  `Nullable` it validates the inner schema.
- **Strings**: only string JSON primitives are accepted — a numeric or boolean primitive is not
  coerced into a string. `enum`, `minLength`, `maxLength` are checked when present.
- **Booleans**: only boolean JSON primitives are accepted; a string like `"true"` is rejected.
- **Numbers/integers**: string primitives are never accepted as numbers, even numeric-looking
  strings. `Int` additionally rejects non-integral numeric values and any value outside the `Long`
  range. Bounds on both `Num` and `Int` are inclusive.
- **Arrays**: `minItems`/`maxItems` bound the element count; every element is recursively
  validated against `items`.
- **Objects**: any key not present in `properties` is a violation ("unknown property"); every key
  in `required` (all keys by default) must be present ("missing required property"); each present
  property is recursively validated against its declared schema.

## Adapter capability advertising

An adapter must advertise support only for schema constructs it actually enforces or passes
through faithfully to the model provider. If a provider's own schema dialect cannot express a
construct in this subset (for example, a constrained-decoding grammar that only supports a subset
of the subset), the adapter must not silently drop or loosen it — either reject registration/tool
use at negotiation time, or document the narrower guarantee explicitly. Wire/schema validity is
always re-checked centrally by `SchemaValidator` regardless of what the adapter/model claims to
enforce, so under-enforcement by an adapter degrades model steering, not safety.
