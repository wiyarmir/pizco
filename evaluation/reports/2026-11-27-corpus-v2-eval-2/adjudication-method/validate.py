"""Output gate of an adjudication role (R-439).

Usage: python3 -I validate.py <schema.json> <output.json> <caseId>... [--same-as <accepted.json>]

Exit 0 when the output parses as JSON and matches the schema, and its case ids equal the given
ids exactly (no missing, extra or duplicate id), every decision is an allowed value and every
reason is non-empty. With --same-as, its case ids must also equal those of that accepted output
(Stage B covers Stage A's cases). Given one case id, it must answer exactly that case (Stage D).
Exit 1 with one line per problem otherwise."""

import json
import sys

ALLOWED = {"success", "failure", "indeterminate"}
KEYWORDS = {"type", "properties", "required", "additionalProperties", "items", "enum"}
TYPES = {"object": dict, "array": list, "string": str}


def conforms(schema, value, path, errors):
    unknown = set(schema) - KEYWORDS
    if unknown:
        errors.append(f"{path}: schema keyword(s) this validator does not implement: {sorted(unknown)}")
        return
    kind = schema.get("type")
    if kind is not None and not isinstance(value, TYPES[kind]):
        errors.append(f"{path}: not of type {kind}")
        return
    if "enum" in schema and value not in schema["enum"]:
        errors.append(f"{path}: {value!r} is not one of {schema['enum']}")
    if kind == "object":
        properties = schema.get("properties", {})
        for key in schema.get("required", []):
            if key not in value:
                errors.append(f"{path}: missing key {key!r}")
        if schema.get("additionalProperties") is False:
            for key in value:
                if key not in properties:
                    errors.append(f"{path}: unexpected key {key!r}")
        for key, sub in properties.items():
            if key in value:
                conforms(sub, value[key], f"{path}.{key}", errors)
    if kind == "array":
        for i, item in enumerate(value):
            conforms(schema.get("items", {}), item, f"{path}[{i}]", errors)


def case_ids(document):
    return [d.get("caseId") for d in document.get("decisions", []) if isinstance(d, dict)]


def main(argv):
    args = argv[1:]
    same_as = None
    if "--same-as" in args:
        i = args.index("--same-as")
        same_as = args[i + 1]
        del args[i : i + 2]
    schema_path, output_path, expected = args[0], args[1], args[2:]
    errors = []
    if not expected or len(set(expected)) != len(expected):
        errors.append(f"expected case ids empty or duplicated: {expected}")
    with open(schema_path, encoding="utf-8") as f:
        schema = json.load(f)
    try:
        with open(output_path, encoding="utf-8") as f:
            document = json.load(f)
    except FileNotFoundError:
        print(f"{output_path}: no output file")
        return 1
    except ValueError as e:
        print(f"{output_path}: not JSON: {e}")
        return 1
    conforms(schema, document, "$", errors)
    if not errors:
        ids = case_ids(document)
        duplicates = sorted({c for c in ids if ids.count(c) > 1})
        if duplicates:
            errors.append(f"duplicate case ids: {duplicates}")
        missing = sorted(set(expected) - set(ids))
        extra = sorted(set(ids) - set(expected))
        if missing:
            errors.append(f"missing case ids: {missing}")
        if extra:
            errors.append(f"extra case ids: {extra}")
        for d in document["decisions"]:
            if d["decision"] not in ALLOWED:
                errors.append(f"{d['caseId']}: decision {d['decision']!r} is not allowed")
            if not d["reason"].strip():
                errors.append(f"{d['caseId']}: empty reason")
        if same_as is not None:
            with open(same_as, encoding="utf-8") as f:
                accepted = case_ids(json.load(f))
            if sorted(ids) != sorted(accepted):
                errors.append(f"case ids {sorted(ids)} differ from those of {same_as}: {sorted(accepted)}")
    for e in errors:
        print(f"{output_path}: {e}")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
