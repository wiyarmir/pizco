1. **Round 2 finding 4 is resolved.** Every inference request now requires top-level `output_config` equal to the pinned effort. Message-level configuration must also match when present; it cannot substitute for missing top-level configuration.

2. **Regression evidence verified.** I independently reran the repository audit against all 34 existing fixtures: all were rejected, including both missing-effort fixtures. Canaries 8 and 9 re-audited CLEAN. Repository and live audit copies are identical.

3. **Task 25 may proceed on this design once eval-2’s packets exist.** Approval retains the proposed isolation, staged confirmation, pinned configuration, exact batch coverage, rejection/discard rules and CX-10 checkpoint. Drivers must implement those gates, and the approved plan change and ruling must be recorded in the repository.

VERDICT: APPROVED