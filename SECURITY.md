# Security policy

## Supported release
0.1.0 is a preview. This is not a security certification, sandbox for executing untrusted Java code or replacement for software composition analysis.

## Input threat model
Dependency archives can be malicious or malformed. Core does not extract or execute their content, invoke subprocesses, download dependencies, or use dependency class loaders. It imposes a 128 MiB compressed and expanded archive budget, 16 MiB entry budget, 20,000 entries, compression ratio checks for large entries, CRC checks, safe relative names, duplicate-path and output-collision checks. It rejects signed content, signed manifests, unsupported layouts, invalid classfiles, and ambiguous legacy references in resources. Transform writes to a temporary sibling then moves to a new output, not replacing the input. Verification resolves class headers statically from explicitly supplied JARs and platform resources.

## Residual risk
- ASM/JDK ZIP parser bugs, malformed inputs, CPU/memory pressure and local races remain possible. Run analysis of untrusted archives in an isolated, resource-limited environment without secrets or network access.
- The current implementation is not a complete JVM linker or malware scanner. The development sources check referenced Jakarta types, selected invocation and access rules, remapped member collisions and service provider compatibility. They do not fully model module boundaries, nestmates, protected receivers, competing default methods, dynamic reflection, custom attributes, bytecode safety or runtime behavior. It supports ordinary non-modular flat JARs only; verifier does not model multi-release classpath selection.
- Known CVEs in the original library survive transformation. Audit source dependencies, validate integrity, maintain provenance, and never use transformation as a security patch.
- A dependency may contain malicious static initializers or other functionality; the transformed artifact is not declared safe to execute.

## Reporting
Please report vulnerabilities privately through GitHub's private vulnerability reporting if enabled, or open a non-sensitive issue requesting a private contact channel. Do not disclose exploit details, confidential artifacts or credentials in a public issue. Include the affected version and a minimal synthetic reproducer.
