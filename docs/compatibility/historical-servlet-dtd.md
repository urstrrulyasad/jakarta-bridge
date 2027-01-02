# Recognized historical Servlet 2.3 DTD (offline evidence)

The source candidate can retain a **byte-identical**, historical
`web-app_2_3.dtd` when its exact active declaration grammar matches the
DTD bundled in the pinned Jakarta Servlet 6.0.0 and 6.1.0 API artifacts.
Those Jakarta API artifacts deliberately still carry this historical form.
This is recognition of unchanged historical metadata, not conversion of a
DTD to a new schema or authorization to resolve it.

The proof is restricted to a bounded ASCII input with the exact historical
basename, 77 ordered ELEMENT and 77 ordered ATTLIST declarations, and the
same declaration fingerprint
`0f9b2a025cb77105c5bc705c7052356770b74845b72e0bec7f0a1ed60a753354`.
XML whitespace runs outside declarations and within declaration markup
are compared canonically; no literal content is normalized (this grammar
contains no quoted literals, and quoted content is refused).
Only well-formed comments between declarations are permitted. The
particular legacy comment token `javax.jms.Queue` does not occur in the
active grammar; other unresolved legacy tokens are not exempted. Unknown
grammar, comment splitting inside declarations, malformed comments,
entity references or declarations, external identifiers, conditional
sections, other markup, unsupported characters and oversized resources
remain refused. No XML or DTD parser is invoked, no external resource is
resolved, and no bytes are stripped, replaced or rewritten in the actual
archive. Existing signed and unsupported-layout refusals remain in force.

The exact Struts 1.2.9 and Struts Core 1.3.10 historical resource is
SHA-256 `b09515df4c1ee73b5419fe7233f5983513b79c8944d4ec0f46c668d930cf7abf`.
The approved Servlet 6.0.0 and 6.1.0 resource is
SHA-256 `683af95b1d22a0042ecef50592291fe14093346740ea70be04623be7010d485e`.
The archive digests remain those pinned in [library-matrix.json](library-matrix.json).

## Actual static result

The real pinned Struts 1.2.9 archive can now be transformed and rescanned
with 200 changed classes; its bundled DTD bytes are identical to the
original. **It fails Jakarta linkage** against the primary target set
(21 exact findings), including missing `getRealPath` and
`isRequestedSessionIdFromUrl` methods, unresolved new Servlet callbacks,
and the lowercase `jakarta.servlet.jsp.jspException` reference.
Removing the target API classpath also fails verification. The ordinary
verified `migrate` operation refuses to create an output. The primary
structural closure has 100 missing classes overall and no duplicates;
73 missing types are directly referenced by the Struts candidate, across
ANTLR and Commons BeanUtils, Collections, Digester, FileUpload, Logging,
and Validator. This is not a complete application classpath. Commons
FileUpload 1.5 itself still has an embedded POM migration blocker, and
unresolved Servlet interface callbacks cannot be fixed by preserving a DTD.

Struts Core 1.3.10 also contains the same historical resource, but remains
blocked by its original Maven POM and two validator-rule resources.
No other gates are changed.

## Reproduce offline

Use the exact pinned input artifacts and a locally built shaded CLI:

```sh
python3 -B scripts/verify_historical_servlet_dtd.py \
  --cache ~/.m2/repository \
  --cli bridge-cli/target/bridge-cli-0.2.0-all.jar \
  --report historical-dtd-report.json
```

This regression checks both approved Servlet artifacts; all three
historical grammar positives retain byte-identical resource data.
It exercises ten rejected modifications of the pinned historical source
(including changed declaration grammar, malformed or split comments,
unexpected entities, non-ASCII input, quoted active text and wrong
resource path). It also pins the full primary linkage findings and
direct missing-type set, verifies the real Struts transformation and
unchanged DTD, requires verified migration refusal, and retains the
remaining exact Struts Core blockers. Temporary candidate JARs are
deleted afterward. The report is diagnostic only: no distribution,
runtime behavior, deployment, or bundle-conversion certification.
