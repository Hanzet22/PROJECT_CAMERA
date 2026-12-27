# CI probe

This file exists only to make the `ci-probe/baseline` branch differ from
master by a single inert document, so the CI run on the probe pull
request builds EXACTLY the master sources. Created 2026-12-27 while
diagnosing the PR #4 failures (two runs died at ~55 s, too early to
reach compilation; audit of the Phase 8 resource and build files found
them complete and valid).

Reading of the result:
- probe GREEN => the failure lives in the Phase 8 changes on
  `feat/phase8-night-mode` (bisect within those files);
- probe RED at ~55 s => the runner/environment is failing on unchanged
  sources (the documented ncurses apt/curl flake pattern), and the
  Phase 8 branch is exonerated.

This file and the branch can be deleted once the diagnosis lands.
