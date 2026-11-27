# Smoke integration checks

Evaluation version smoke-1, corpus smoke-v1 (3c1423d9532622e3fb0c687d8e7c9cac7b957580cc08d4980e45cdd279c46509), head e4e7a5ae4f5d456086ac713b2bb05840d3d51240.

## Plan coverage

- tasks (4): 01-two-quick-for-three, 02-spinach-for-four, 04-pantry-run-save, 03-moussaka-request
- models: candidate, reference
- cells: all/constrained, all/unconstrained, state_dependent/constrained, state_dependent/unconstrained
- contracts: A0, A, B, C, A+B
- repeats: 1
- planned entries: 160

## Checks

Harness properties of M4.4 §1.10, read from the records alone. Nothing here is a model outcome, and nothing is scored.

- records: verified — every record decodes and carries its contract id and the five budgets; the manifest holds the instructions hash and each contract's interface and output identities
- prompts: verified — each contract's tool and parameter descriptions reach both models' rendered prompts in both grammar paths
- hints: verified — every B or A+B search that returned no recipes for a query shows both `matchesWithoutQuery` and `queryMatchedNothing` in its transcript tool entry
- grammar: verified — under a version-2 contract, a constrained-cell attempt made a `search_recipes` call through the constrained path, and no constrained-cell response carries an envelope decode reason; a call the grammar shaped but runtime validation refused is a model outcome and does not count against this
- harness: verified — no attempt is a harness defect
