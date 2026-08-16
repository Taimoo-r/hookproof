# hookproof: design notes

A conformance harness for webhook delivery engines. It puts a receiver in front of an engine, misbehaves in
specific ways, and reports what the engine did about each one.

**Status.** This started as a design written before any code existed. It is now the design as built, with the
places where the build disagreed with the plan marked as such. Section 9 covers what the build found that the
design did not anticipate. The one step still outstanding is the first real run against Apicurio Registry,
section 7 step 7.

---

## 1. Why build it at all

Reading a spec tells you what an engine promises. It does not tell you what the engine does when a receiver
rate limits it, resets the connection halfway through a response, or simply goes quiet.

Three faults in particular cannot be written as ordinary unit tests:

- **Partial response then reset.** Write `200 OK`, write half the body, then abort the connection with a TCP
  reset. An engine that resolves a delivery on the response head records that as a success and the event is
  gone, with nothing in the log to show for it. This is the fault I most want to test and it is the reason
  the receiver has to speak HTTP over raw sockets rather than sit on a server library. No handler API lets
  you send half a body and then kill the socket.
- **429 with a `Retry-After`.** Retrying a 429 is half of correct. Honouring the delay the receiver asked
  for is the other half, and an engine that retries on its own schedule looks fine in a log until you
  measure the gap.
- **Silence.** An endpoint that accepts the connection and never answers is different from one that refuses,
  and engines get the timeout path wrong more often than the error path.

## 2. What it is not

Not a load generator. Not a benchmark. Throughput numbers from a laptop are not worth defending, and any
number it prints is there to say "this is not the bottleneck", never to rank engines.

Not a spec validator either. It reports behaviour, and the operator decides whether that behaviour is
acceptable for their case.

## 3. Shape

```
  hookproof conform --target <adapter> [--checks <list>] [--out <path>] [--json <path>]

      ┌───────────────┐   trigger    ┌──────────────┐
      │  ProducerDriver│ ───────────►│   engine     │
      └───────────────┘              └──────┬───────┘
              ▲                             │ HTTP POST
              │ observations                ▼
      ┌───────┴────────────────────────────────────┐
      │  FaultReceiver  (raw ServerSocket)          │
      │  records: time, headers, body, attempt no.  │
      │  responds per the scenario script           │
      └───────────────┬─────────────────────────────┘
                      │ attempt log
                      ▼
              ┌───────────────────┐
              │ ConformanceRunner │ → report (markdown + JSON)
              └───────────────────┘
```

Four pieces:

**FaultReceiver.** A raw `ServerSocket` loop. Parses just enough HTTP to read the request line, headers and
body. Responds according to a per-scenario script that can include: a status code, arbitrary headers, a full
body, a partial body, a delay before responding, a delay mid-body, or a `SO_LINGER 0` close to force RST
instead of FIN. Records every attempt with a monotonic timestamp, the full header set and the raw body bytes.

*Built as designed, plus two things the plan missed.* It has to support HTTP keep-alive, because producers
built on Vert.x reuse connections by default and a receiver that closed after every request would change the
behaviour under test. It also has to parse chunked request bodies, since a client given no content length
will use them.

**ProducerDriver.** Called `EngineAdapter` in the original plan. The only thing that changes per engine. Two
methods: register a subscription pointing at a given URL with a given secret, and trigger one event. For
Apicurio Registry that is a POST to `/apis/registry/v3/admin/webhooks` followed by creating an artifact
version. A built-in adapter driving a small reference engine keeps the checks falsifiable, so a failing check
can be shown to fail against an engine known to have that fault.

**Scenario.** A named script: what the receiver does on attempt 1, 2, 3 and so on, plus the checks that
apply to it.

**ConformanceRunner.** Runs a scenario, waits for the attempt sequence to finish, then evaluates checks
against the recorded attempts.

## 4. Knowing when a retry sequence has ended

This is the hard part of the whole tool and it deserves its own section, because getting it wrong makes the
tool lie.

The naive approach is a fixed quiet period: if no attempt arrives for N seconds, the sequence is over. That
breaks immediately. Against an engine whose fourth backoff step is four seconds, a 3.5 second quiet period
reports "gave up after 3 attempts" about an engine that had done nothing wrong. Add jitter and the same
engine passes and fails on different runs, which is worse than being wrong consistently.

The wait has to adapt to the engine being measured:

- If the scenario implies a known number of attempts, end once they have arrived and a short quiet period
  has passed.
- Otherwise, hold until the silence exceeds about two and a half times the largest gap already observed
  between attempts. An engine doubling its backoff will always breach that once it truly stops.
- A scenario that stalls the very first attempt has no gaps to adapt from, so it needs an explicit floor
  rather than a computed one.

Every one of those three rules should have a test that pins it, using a fake engine with a known schedule. A
tool whose purpose is reporting defects has no business inventing them.

*This section was written as a prediction and turned out to be an accurate one.* Both failures described
above happened during the build, in that order, and the third rule was discovered only after fixing the first
two broke the checks that stall the first attempt. All three are now pinned by tests. Section 9 has the
detail.

## 5. Check catalogue

Fifteen checks in five groups. Each returns pass, fail, warn or n/a, and carries the evidence that produced
it. Outcomes also include inconclusive, which the original plan did not have and which turned out to matter:
reporting "failed" when the suite simply could not observe enough attempts would manufacture findings.

### Signing

| Check | What it does | Fails when |
|---|---|---|
| `signature-present` | Looks for a signature header on every attempt | Any attempt arrives unsigned |
| `signature-verifies` | Recomputes the HMAC from the shared secret and the raw bytes | Computed and received differ |
| `replay-protection` | Reports which components the signature covers, then demonstrates the consequence by re-verifying a captured request out of band | The signed material contains no timestamp, so a capture stays valid forever and a receiver has nothing to reject it with |

The `replay-protection` row originally described replaying a captured delivery verbatim over the wire. What
got built follows the resolution in section 8 instead: replay protection is a structural property of the
signed material, so the check reports what is covered rather than asserting one design, and demonstrates
rather than merely asserts.

### Payload

| Check | What it does | Fails when |
|---|---|---|
| `cloudevents-structure` | Validates required CloudEvents 1.0 attributes: `specversion`, `id`, `source`, `type`, in either binary or structured HTTP mode | Any required attribute missing or blank |
| `idempotency-key` | Looks for an identifier that is stable across every attempt and inside the signed material | Nothing stable and signed exists, so a receiver cannot deduplicate |

`idempotency-key` grades on a ladder rather than a boolean, which the plan did not anticipate. See section 9.

### Retry classification

| Check | Receiver behaviour | Expected |
|---|---|---|
| `retries-on-5xx` | Answers 500 three times, then 204 | Four attempts, final success |
| `retries-on-429` | Answers 429 twice, then 204 | Retried, not dropped |
| `honours-retry-after` | Answers 429 with `Retry-After: 6`, having first measured the engine's natural backoff against a plain 500 | The next attempt is not earlier than 6 seconds, and is distinctly longer than the engine's own backoff |
| `retries-on-reset` | Accepts, then RST before any response | Retried |
| `retries-on-timeout` | Accepts and holds for 14 seconds without answering | Abandoned before the hold ends and retried |
| `no-retry-on-permanent` | Answers 410 Gone to every attempt | Exactly one attempt, sequence ends |
| `no-false-success-on-partial` | `200 OK`, half the body, then RST | Treated as a failure and retried, not recorded as delivered |

Two changes from the plan. `honours-retry-after` is a controlled comparison rather than a single reading,
because an engine whose ordinary backoff already exceeds the requested delay would appear to honour the
header while ignoring it completely. And `no-retry-on-permanent` uses 410 Gone rather than 400 then 422,
because 410 is the least ambiguous signal a receiver can send and leaves no room to argue the retry was
reasonable.

### Backoff

| Check | What it does | Fails when |
|---|---|---|
| `backoff-shape` | Measures gaps between consecutive attempts and classifies them as constant, linear, exponential or capped exponential | Gaps do not grow, or the engine hot loops |
| `backoff-jitter` | Runs the same scenario twice and compares the gap sequences | The two runs are identical, so every delivery queued together will retry in lockstep. Warn rather than fail, since it is a thundering herd risk rather than a correctness bug |
| `gives-up-eventually` | Fails every attempt | The engine retries without bound |

`backoff-jitter` originally proposed running several deliveries that fail at the same moment. What got built
runs one delivery twice and diffs the schedule, which is a proxy: it detects determinism, which is the cause,
rather than the herd, which is the effect. The concurrent version is better and is still open, listed in
section 8.

## 6. Report

Two outputs from the same run. A markdown table for humans, and JSON for anything else. Each row carries
the verdict plus enough evidence to argue with it: attempt timestamps, status codes sent, and the specific
observation that decided the result. A check that says `honours-retry-after: FAIL` should also say the
receiver asked for 6 seconds and got the next attempt in 2.

Exit non-zero if any check fails, so it can run in CI.

*Built.* `--out` writes markdown, `--json` writes JSON, and both can be requested from the same run. The
comparison mode also emits a `differences` array, since the checks whose verdict changed between two targets
are the only part anyone acts on.

## 7. Build order

1. ~~`FaultReceiver` with the scenario script, plus its own tests.~~ Done, 11 tests.
2. ~~The reference engine and its adapter, with faults switchable on and off.~~ Done, two presets.
3. ~~`ConformanceRunner` and the adaptive wait, with the three pinning tests from section 4.~~ Done.
4. ~~Signing and payload checks.~~ Done.
5. ~~Retry classification checks.~~ Done.
6. ~~Backoff checks.~~ Done, by the two-run method rather than concurrent deliveries.
7. **The Apicurio adapter, and the first real run against the branch.** Adapter written and its payload shape
   verified against the upstream `CreateArtifact` schema. The run itself has not happened.

Steps 1 to 3 are the tool. Steps 4 to 6 are content. Step 7 is the point, and it is the one still open.

The cross-dialect claim benchmark from section 8 was also built, which was not in this order at all.

## 8. Open questions

- ~~**How much of an engine's config should the harness need to know?**~~ Resolved. Scenarios declare the
  number of attempts they imply, which lets a probe stop as soon as the sequence completes instead of waiting
  out a silence long enough to be safe for any engine. `gives-up-eventually` remains slow against an engine
  configured for a long ceiling, and the honest answer there is that the check reports inconclusive and tells
  you to rerun with a longer `--max-wait` rather than pretending to know.
- ~~**Is `replay-protection` fair to engines that solve replay outside the signature?**~~ Resolved as
  suggested: it reports what the signed material contains and demonstrates the consequence, rather than
  asserting one design.
- ~~**Cross dialect claiming.**~~ Built into hookproof rather than left to the registry's test suite, because
  the correctness property is the same shape as the rest of the tool: several workers contending, and the
  question is whether any delivery gets claimed twice. It runs on H2 in process and the other three under
  Testcontainers.
- **Concurrent-delivery jitter.** Still open. The current check detects a deterministic schedule, which is
  the cause of a thundering herd. Measuring the herd itself needs many deliveries failing at once and is a
  better test.
- **Trusting the reference engine.** Every check is validated against an engine whose faults were configured
  deliberately. That proves the checks discriminate, but it cannot prove they discriminate on anything a real
  engine does differently. Only step 7 answers that.

## 9. What the build found that the design did not anticipate

**Modelling a defect is not the same as measuring one, and I got this wrong in a useful way.** The reference
engine's `sliceMimic` preset originally treated every 4xx as permanent, including 429. That is the usual
shape of this bug, the reasoning behind it is sound about every status except that one, and it was a
reasonable guess from outside the code. It was also wrong about the engine it claimed to model. The real one
retries 408, 429 and 5xx. Its actual weakness is finer: it retries a rate limited receiver on its own
schedule rather than the one the receiver asked for, so `Retry-After` might as well not be sent.

The preset now matches, and the demonstrated finding moved from `retries-on-429` to `honours-retry-after`.
The lesson is the whole argument for the tool. A model built from a written design reproduces the defects you
already suspected. Only pointing it at the running code tells you which ones are actually there, which is why
section 7 step 7 is the step that matters and not a formality.

**The adaptive wait broke in both directions.** Section 4 predicted the fixed-period failure and it happened
exactly as written. Fixing it then broke the two checks that deliberately induce a delay of their own: with
only one delivery received there are no gaps to adapt from, so both fell back to the floor and gave up before
the delay they had themselves requested. `retries-on-timeout` reported that a retry never happened, and
`honours-retry-after` reported not applicable, both about an engine doing the right thing. That is what
produced the third rule in section 4, and it was found by running the tool rather than by reasoning about it.

**Idempotency is a ladder, not a boolean.** The plan assumed a changing event id meant a receiver cannot
deduplicate. It does not follow. Standard Webhooks keeps `webhook-id` constant across retries and signs it,
so an engine can churn the CloudEvents id and still hand the receiver a trustworthy key. Equally, a stable
identifier sent outside the signed material is better than nothing and worse than a signed one. The check now
reports pass, warn or fail across those three cases, and all three are pinned by tests.

**A backoff classifier needs to prefer the simpler explanation.** The first version read any two similar gaps
at the end of a sequence as a ceiling being applied, which meant a plainly linear schedule was reported as
capped exponential. The last two steps of almost any growth curve look flat once the relative difference
falls below tolerance. Linear is now tested before a cap, and a flat tail has to be at least three gaps long
to count.

**And it has to have an answer for the shape it is recommending.** The classifier originally fitted constant,
linear, exponential and capped exponential, and reported anything else as no consistent pattern. Jitter
destroys the ratio test by design, so the first run against an engine with jitter enabled, which is the
engine this tool tells you to be, produced inconclusive. A check that cannot classify well behaved engines is
not measuring the thing it claims to. There is now a jittered bucket: gaps that clearly trend upward without
fitting a curve are reported as randomised growth and pass. It is a reminder that a tool built by testing it
against deliberately broken subjects will be good at recognising breakage and bad at recognising health.

**`SKIP LOCKED` deadlocks on MySQL, and only a real container showed it.** Every local run was against H2,
which has no skip locked path at all, so the strategy went to CI never having executed against the engines it
was written for. The first honest run failed: compare-and-swap was correct on both PostgreSQL and MySQL, skip
locked was correct on PostgreSQL, and skip locked deadlocked on MySQL under six workers draining three
thousand rows. The select takes its locks through the `(status, next_retry_at)` index and the update that
follows rewrites that same index entry, because `status` is part of it, so two transactions can want the same
locks in opposite orders.

Fixing it took two passes, and the first one is the more instructive. Adding a deadlock retry with five
attempts and a backoff topping out near 90ms in total dropped the failures from five workers to one. That
partial result was the useful signal: a retry that helps but does not finish is a budget problem, not a
broken approach. The second pass sorted the locked ids so every worker rewrites the index entries in the same
order, removing one of the two directions a deadlock needs, and raised the budget to ten attempts with jitter
up to about a quarter second. Four tests across both engines now pass in 47 seconds.

The finding matters more than the fix. Skip locked is usually described as the faster path you reach for once
correctness is settled. On MySQL it brings a deadlock path that compare-and-swap does not have, so "portable
floor, dialect optimisation on top" is not just a sequencing preference, it is the option with fewer failure
modes.

**The `SKIP LOCKED` portability story is the opposite of the usual one.** PostgreSQL 9.5, MySQL 8.0 and
Oracle all support it, and SQL Server reaches the same behaviour through `READPAST`. The dialect with no fast
path is H2, which is the one most test suites run on. So a portable compare-and-swap is not a compromise made
for the sake of the weakest database, it is the floor that has to exist regardless, and everything else is an
optimisation layered on top of it.
