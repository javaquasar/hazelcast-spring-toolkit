# Candidate: bracketed connection addresses

**Status: unapproved and unscheduled.** This is audit evidence and a
possible test design, not an instruction to implement or release. Base:
[PR #52](upgrade-guide.md#ci-confirmation-for-0470), main
`ca3a37746793fad4931269283ac85f1bf19e813a`.
[Roadmap](roadmap-to-1.0.md#outside-the-approved-route)
| [Compatibility matrix](compatibility-matrix.md)

## Consumer outcome

A deployment template appends a port to a seed that already has one.
With a bracketed IPv6 host this can produce `[::1]:5701:5702`. Both
ports are legal individually, yet neither is a reliable choice for this
string. Fail while constructing the configuration, before starting
Hazelcast. Tell the operator which property and entry to correct without
echoing the address. Never choose between the two ports for the user.

This is a narrow change in validation of malformed input, **not** a
claim of IPv6 connectivity. Keep the existing Java API, property names,
defaults, dependency versions and discovery mechanisms. No new switch,
DNS lookup, interface probing, general IPv6 grammar or provider adapter.

## Baseline experiment

Reproduced with JShell 17.0.12. All 350 files in the local 0.47 stage
matched the manifest with SHA-256
`a5841e5ebbc631d444cc70c6b972cce7bcd1f1675cb6e7cb1a9d68162173fd91`.
Rebuilt each first-start classpath from its recorded `runtime.json`
and verified JAR hashes. Boot / Spring Beans: 2.7.18 / 5.3.31,
3.5.7 / 6.2.12 and 4.0.0 / 7.0.1, each paired with Hazelcast 5.5.0,
5.6.0 and 5.7.0. All nine combinations agreed on the 16 probe rows.

1. For each synthetic input, set shared seeds to `["host:5701", input]`.
   Resolve the shared list with `HazelcastConnectionSettingsResolver`
   in client mode. Pass that same list to the client and member config
   factories. Use a standard member network, port zero, no multicast
   or auto-detection. Separately set the input as the member public
   address with no seed list. No client or member was started.
2. As a **planning-only** comparison, call the provider's internal
   `AddressUtil.getAddressHolder(input, 5799)` in memory. The sentinel
   5799 was chosen to differ from both explicit ports. It is not a
   claimed Hazelcast default. Do not import this helper into production
   or permanent tests. No network destination was observed.
3. For the other two rows use direct lists and customizers replacing
   the client addresses or member TCP/IP entries. Replace a valid
   address with `[::1]:5701:65536` and then test the reverse direction
   in a fresh configuration. Both replacements succeeded on 0.47.
   Only the repair should continue to succeed.

| Input | 0.47 client, member TCP/IP and public address | Provider parser | Proposed behavior |
|---|---|---|---|
| `[::1]:5701:65536`, `[::1]:5701:5702` | Accepted | Host `::1`, port 5799 | Reject |
| `[::1]junk`, `[::1]5701` | Accepted | Host `::1`, port 5799 | Reject |
| `[::1` | Accepted | Unclosed host text, port 5799 | Reject |
| `[::1]:0`, `[::1]:65536` | Rejected | Parsed integer outside range | Keep rejecting |
| `[::1]`, `2001:db8::1`, `::1` | Accepted | Port 5799 | Preserve |
| `[::1]:5701`, `[fe80::1%1]:5701`, `host:5701`, `[::1]:+5701` | Accepted | Port 5701 | Preserve |

The [validator](../toolkit-runtime/src/main/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/internal/HazelcastConnectionValidator.java)
uses the last colon and the character before it to recognize an explicit
port. A second port moves the last colon away from the closing bracket,
so the input reaches the bare IPv6 allowance. Parsing the host boundary
first avoids this ambiguity.

## Acceptance contract

- For an effective address starting with `[`, require one nonblank
  bracketed host, a closing bracket and no nested or repeated brackets.
  The suffix must be empty or a single colon followed by a port accepted
  by the existing integer and range check (1 through 65535). Reject
  empty hosts, missing delimiters, extra text, empty ports and overflow.
  Do not silently trim or rewrite the stored endpoint. Keep existing
  outer whitespace handling.
- Preserve unbracketed hosts and bare IPv6, including numeric last
  segments. Do not reinterpret a bare literal as a host and port.
  Leave member bind port zero, empty discovery lists, scoped literals,
  existing plus-sign behavior and custom network providers alone.
- Keep null and blank entry checks before customization. Validate the
  remaining **effective** inputs after customizers. A repair or a
  disabled TCP/IP join must work; a newly introduced malformed endpoint
  must fail. Preserve advanced-network handling, multicast checks and
  mode `none`. Validate the standard member public address independently
  of TCP/IP join.
- Preserve shared-over-legacy selection and path attribution. A matching
  original entry reports its original index, including grouped member
  entries and reordering. A replacement with no matching source uses
  the existing mode-specific path and effective index. For a public
  address name `hazelcast.toolkit.member.network.public-address`.
  Throw `IllegalArgumentException` with the established value-free
  message. Do not retain a parsing cause, host, port text or license.

## Possible verification after approval

### 1. Reproduce before editing production code

Extend the three `toolkit-runtime` suites first. Run the new cases
against the unchanged 0.47 code. Require an unexpected successful
configuration for the malformed examples. A binding, classpath or
connection exception is not evidence of this defect.

| Suite | Required coverage |
|---|---|
| `HazelcastConnectionSettingsResolverTest` | Select shared and legacy lists in both modes. Keep a valid first seed and a malformed second one. Assert the exact indexed path and absence of value or cause. Ignore a losing malformed fallback. |
| `HazelcastClientFactoryTest` | Direct and customized lists, replacement and reordering, empty discovery, valid literals and port boundaries, malformed bracket and suffix variants. |
| `HazelcastMemberFactoryTest` | Active, disabled and customized TCP/IP, grouped members, independent public address, port zero and advanced-network controls. |

Keep endpoint syntax validation inside the existing internal validator.
Reuse the range check. Do not copy checks into the starters, change
the resolver's list contract or parse dormant properties. Add a control
for an invalid ordinary port and ensure its diagnostic is unchanged.

### 2. Verify packaged behavior

Add `BracketedAddressCompatibilityTest` in the
[shared consumer suite](../gradle/consumer-tests/java). Bind shared
properties through the packaged starter, keep instance beans dormant
and obtain the managed factories. Use local configuration objects,
not a real or mocked network connection. Make accidental startup fail
the fixture. Exercise a quoted YAML scalar such as:

```yaml
hazelcast:
  toolkit:
    network:
      seed-members:
        - "[::1]:5701"
```

These brackets are part of the address value, not Spring map-key
escaping. Show the corrected form alongside a rejected example in the
README and link the fixture. Use exact methods:

- `clientValidatesEffectiveBracketedSeeds()`: verify the bound valid
  seed survives, a malformed second entry fails with the shared path
  and a customizer can replace it before validation.
- `memberValidatesBracketedJoinAndPublicAddress()`: verify the valid
  join and public address, then test each failure separately. Include a
  disabled join with a still-invalid public address to prevent accidental
  coupling of the checks.

Extend the [Gradle verifier](../gradle/consumer-compatibility.gradle)
using the existing named-suite table, a fresh run marker and exact
counts. Demonstrate red on 0.47 and green on the new stage. Mutate
copied reports to prove missing, duplicate, skipped, failed or stale
evidence cannot pass. Preserve the Near Cache and Compact checks.

### 3. Verification and stop conditions

Only after approval use the agreed snapshot version and update unreleased
notes, the README, upgrade guide and matrix. Explicitly document stricter
failure for formerly accepted malformed inputs. No automatic rewriting
of deployed configuration. With Java 17, Bash and Docker:

```bash
set -euo pipefail
./gradlew :toolkit-runtime:test --tests '*HazelcastConnectionSettingsResolverTest' \
  --tests '*HazelcastClientFactoryTest' --tests '*HazelcastMemberFactoryTest' --rerun
for boot in 2 3 4; do
  ./gradlew ":toolkit-spring-boot$boot:test" --tests '*StartupPropertyDiagnosticsTest' --rerun
done
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
python3 -B scripts/check_meter_tests.py
python3 -B scripts/check_http_tests.py
git diff --check
```

Archive reports before cleaning. Run the [staging and nine-cell loop](plan-0.40.0.md#4-verification-and-stop-conditions)
with the approved snapshot and dedicated output directories. Verify one
manifest, all three example classpaths and both named cases per cell.
With only these two additions, expect 40 / 48 / 37 tests per Hazelcast
line (375 total). Retain the 28 pinned inputs. Compare all ten main
JAR payloads, dependencies, public API and metadata with 0.47. Run
the 29 Maven variants on 5.7.0 and require automatic Compatibility
and Integration Tests on the reviewed head, including Docker, four
tracing reports, JMH, upgrade and native comparison.

Stop for a valid-address regression, loss of a repair or property
index, any leaked input, a network attempt during a configuration
test, a provider-specific conflict or incomplete evidence. Separate
blocked, failed and skipped results. No tag or publication.

## Delegation

Two read-only `gpt-6.2-sol` medium agents inspected startup validation
and Spring Cache coverage independently. The coordinator verified
the staged binaries, ran the probes and selected the reproduced
configuration issue. Token usage is unknown.

For implementation assign one worker the runtime regression suites
and another the staged consumer fixture. The coordinator owns the
validator, Gradle verifier, documentation and all Gradle executions.
Request independent review of grammar compatibility and diagnostics.
Follow the [multi-agent plan](multi-agent-plan.md) for role assignments
and read-only GitHub monitoring.

## Deferred alternative

Investigate composite Spring Cache keys separately. The existing
[annotation sample](../example-spring-boot3/samples/cache-annotations)
uses explicit scalar keys. Test a read by tenant and ID, a write with
an additional title argument and targeted eviction in both native
and JCache modes. Check for stale reads and tenant isolation with
default keys, then compare an explicit shared key. Distinguish a
typed JCache rejecting a key from inconsistent keys across operations.
This is a hypothesis, not a confirmed toolkit defect or scheduled
release. Do not change key formats or cache manager defaults here.
