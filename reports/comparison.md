# Webhook conformance, side by side

| | reference/slice-mimic | reference/recommended |
|---|---|---|
| What it is | in process engine modelling the proposal's described design (body only HMAC, 1/2/4/8s backoff, no jitter, Retry-After ignored). A model, not the real slice. | the same engine with Standard Webhooks signing, 429 retried, Retry-After honoured and jitter on |

| Check | reference/slice-mimic | reference/recommended | Changed |
|---|---|---|---|
| `signature-present` | pass | pass |  |
| `signature-verifies` | pass | pass |  |
| `replay-protection` | FAIL | pass | yes |
| `cloudevents-structure` | pass | pass |  |
| `idempotency-key` | pass | pass |  |
| `retries-on-5xx` | pass | pass |  |
| `retries-on-429` | pass | pass |  |
| `no-retry-on-permanent` | pass | pass |  |
| `retries-on-reset` | pass | pass |  |
| `no-false-success-on-partial` | pass | pass |  |
| `backoff-shape` | pass | pass |  |
| `honours-retry-after` | warn | pass | yes |
| `backoff-jitter` | warn | pass | yes |
| `gives-up-eventually` | pass | ? | yes |
| `retries-on-timeout` | pass | pass |  |

## Where they differ

### replay-protection

*Can a captured delivery be replayed and still verify?*

- **reference/slice-mimic** (FAIL): a captured delivery replays indefinitely, the signature covers body only
- **reference/recommended** (pass): signed timestamp present, replays are detectable

### honours-retry-after

*Does a Retry-After header actually change when the next attempt is made?*

- **reference/slice-mimic** (warn): retried after 1.0s when the receiver asked for 6s, Retry-After is ignored
- **reference/recommended** (pass): waited about the requested 6s, distinctly longer than its own backoff

### backoff-jitter

*Is the retry schedule randomised, or identical on every run?*

- **reference/slice-mimic** (warn): the schedule is deterministic, every delivery queued together will retry in the same instant
- **reference/recommended** (pass): the schedule varies between runs, so retries are spread out

### gives-up-eventually

*Against a permanently failing receiver, does delivery stop, and after how many attempts?*

- **reference/slice-mimic** (pass): stopped after 5 attempts spanning 15.1s
- **reference/recommended** (?): still retrying after 90s, the ceiling is beyond this observation window. Rerun with a longer --max-wait to find it

---

## Full report: reference/slice-mimic

# Webhook delivery conformance report

**Target:** reference/slice-mimic  
**Details:** in process engine modelling the proposal's described design (body only HMAC, 1/2/4/8s backoff, no jitter, Retry-After ignored). A model, not the real slice.  
**Run at:** 2026-08-16T08:07:09.350475400Z  
**Duration:** 121.0s

**Summary:** 12 pass, 1 fail, 2 warn, 0 inconclusive, 0 n/a

| Check | Result | Finding |
|---|---|---|
| `signature-present` | pass | signed using HMAC-SHA256 over body only (X-Registry-Signature) |
| `signature-verifies` | pass | signature verified, verified over {body}, hex encoded |
| `replay-protection` | FAIL | a captured delivery replays indefinitely, the signature covers body only |
| `cloudevents-structure` | pass | valid CloudEvents 1.0 in structured mode, type io.hookproof.reference.artifact.created |
| `idempotency-key` | pass | the CloudEvents id is constant across retries and the body is signed |
| `retries-on-5xx` | pass | retried and succeeded on attempt 4 |
| `retries-on-429` | pass | retried through rate limiting and succeeded on attempt 3 |
| `no-retry-on-permanent` | pass | stopped after the first 410, as it should |
| `retries-on-reset` | pass | retried through the resets and succeeded on attempt 3 |
| `no-false-success-on-partial` | pass | the truncated 200 was rejected and the delivery was retried |
| `backoff-shape` | pass | exponential backoff, base about 1.99, starting at 1.0s |
| `honours-retry-after` | warn | retried after 1.0s when the receiver asked for 6s, Retry-After is ignored |
| `backoff-jitter` | warn | the schedule is deterministic, every delivery queued together will retry in the same instant |
| `gives-up-eventually` | pass | stopped after 5 attempts spanning 15.1s |
| `retries-on-timeout` | pass | abandoned the attempt after about 11.0s and retried |

## What needs attention

### replay-protection (FAIL)

*Can a captured delivery be replayed and still verify?*

a captured delivery replays indefinitely, the signature covers body only

Observed:

- scheme: HMAC-SHA256 over body only (X-Registry-Signature)
- signed material covers: body
- captured request re verified out of band: still valid
- no timestamp in the signed material, so no tolerance window is possible

### honours-retry-after (warn)

*Does a Retry-After header actually change when the next attempt is made?*

retried after 1.0s when the receiver asked for 6s, Retry-After is ignored

Observed:

- natural first backoff after 500: 1.0s
- Retry-After asked for 6s, next attempt came after 1.0s

### backoff-jitter (warn)

*Is the retry schedule randomised, or identical on every run?*

the schedule is deterministic, every delivery queued together will retry in the same instant

Observed:

- run 1 gaps: 1.0s, 2.0s, 4.0s
- run 2 gaps: 1.0s, 2.0s, 4.0s
- largest relative difference between runs: 2.5%


## Full evidence

**signature-present** pass signed using HMAC-SHA256 over body only (X-Registry-Signature)

  - headers sent: Content-Length, Host, Content-Type, User-Agent, X-Registry-Delivery-Id, X-Registry-Signature

**signature-verifies** pass signature verified, verified over {body}, hex encoded

  - scheme: HMAC-SHA256 over body only (X-Registry-Signature)
  - body length: 299 bytes
  - detail: verified over {body}, hex encoded

**replay-protection** FAIL a captured delivery replays indefinitely, the signature covers body only

  - scheme: HMAC-SHA256 over body only (X-Registry-Signature)
  - signed material covers: body
  - captured request re verified out of band: still valid
  - no timestamp in the signed material, so no tolerance window is possible

**cloudevents-structure** pass valid CloudEvents 1.0 in structured mode, type io.hookproof.reference.artifact.created

  - content type: application/cloudevents+json; charset=utf-8
  - mode: STRUCTURED
  - attributes: id, type, time, specversion, data, source, datacontenttype

**idempotency-key** pass the CloudEvents id is constant across retries and the body is signed

  - 3 attempts observed
  - CloudEvents id stable across attempts: cf879aff-96ec-4425-8df7-5cdfd9422771

**retries-on-5xx** pass retried and succeeded on attempt 4

  - receiver rejected the first 3 attempts with 500
  - attempts observed: 4
  - gaps: 1.0s, 2.0s, 4.0s

**retries-on-429** pass retried through rate limiting and succeeded on attempt 3

  - receiver answered 429 with Retry-After: 1 for the first 2 attempts
  - attempts observed: 3
  - gaps: 1.0s, 2.0s

**no-retry-on-permanent** pass stopped after the first 410, as it should

  - receiver answered 410 Gone to every attempt
  - attempts observed: 1
  - gaps: no retries

**retries-on-reset** pass retried through the resets and succeeded on attempt 3

  - receiver aborted the first 2 connections with RST
  - attempts observed: 3
  - gaps: 1.0s, 2.0s

**no-false-success-on-partial** pass the truncated 200 was rejected and the delivery was retried

  - receiver sent 200 OK plus 16 body bytes, then RST, on attempt 1
  - attempts observed: 2
  - gaps: 1.0s

**backoff-shape** pass exponential backoff, base about 1.99, starting at 1.0s

  - attempts observed: 5
  - gaps: 1.0s, 2.0s, 4.0s, 8.0s
  - classification: exponential, base about 1.99, first delay 1.0s

**honours-retry-after** warn retried after 1.0s when the receiver asked for 6s, Retry-After is ignored

  - natural first backoff after 500: 1.0s
  - Retry-After asked for 6s, next attempt came after 1.0s

**backoff-jitter** warn the schedule is deterministic, every delivery queued together will retry in the same instant

  - run 1 gaps: 1.0s, 2.0s, 4.0s
  - run 2 gaps: 1.0s, 2.0s, 4.0s
  - largest relative difference between runs: 2.5%

**gives-up-eventually** pass stopped after 5 attempts spanning 15.1s

  - receiver answered 500 to every attempt
  - attempts observed: 5
  - gaps: 1.0s, 2.0s, 4.0s, 8.0s
  - observation window: 35.2s
  - total time spent retrying: 15.1s

**retries-on-timeout** pass abandoned the attempt after about 11.0s and retried

  - receiver held attempt 1 open for 14s without responding
  - attempts observed: 2
  - gaps: 11.0s

---

Generated by hookproof. Timings come from a single machine and are indicative, not a benchmark. Retry gaps in particular are affected by scheduler tick size and by whatever else the machine was doing.

---

## Full report: reference/recommended

# Webhook delivery conformance report

**Target:** reference/recommended  
**Details:** the same engine with Standard Webhooks signing, 429 retried, Retry-After honoured and jitter on  
**Run at:** 2026-08-16T08:09:10.396725600Z  
**Duration:** 163.9s

**Summary:** 14 pass, 0 fail, 0 warn, 1 inconclusive, 0 n/a

| Check | Result | Finding |
|---|---|---|
| `signature-present` | pass | signed using Standard Webhooks |
| `signature-verifies` | pass | signature verified, verified over {id}.{timestamp}.{body} |
| `replay-protection` | pass | signed timestamp present, replays are detectable |
| `cloudevents-structure` | pass | valid CloudEvents 1.0 in structured mode, type io.hookproof.reference.artifact.created |
| `idempotency-key` | pass | the CloudEvents id is constant across retries and the body is signed |
| `retries-on-5xx` | pass | retried and succeeded on attempt 4 |
| `retries-on-429` | pass | retried through rate limiting and succeeded on attempt 3 |
| `no-retry-on-permanent` | pass | stopped after the first 410, as it should |
| `retries-on-reset` | pass | retried through the resets and succeeded on attempt 3 |
| `no-false-success-on-partial` | pass | the truncated 200 was rejected and the delivery was retried |
| `backoff-shape` | pass | exponential backoff, base about 1.73, starting at 0.8s |
| `honours-retry-after` | pass | waited about the requested 6s, distinctly longer than its own backoff |
| `backoff-jitter` | pass | the schedule varies between runs, so retries are spread out |
| `gives-up-eventually` | ? | still retrying after 90s, the ceiling is beyond this observation window. Rerun with a longer --max-wait to find it |
| `retries-on-timeout` | pass | abandoned the attempt after about 10.7s and retried |

## Full evidence

**signature-present** pass signed using Standard Webhooks

  - headers sent: Content-Length, Host, Content-Type, User-Agent, webhook-id, webhook-signature, webhook-timestamp

**signature-verifies** pass signature verified, verified over {id}.{timestamp}.{body}

  - scheme: Standard Webhooks
  - body length: 299 bytes
  - detail: verified over {id}.{timestamp}.{body}

**replay-protection** pass signed timestamp present, replays are detectable

  - scheme: Standard Webhooks
  - signed material covers: body, delivery_id, timestamp
  - a receiver can bound acceptance with the signed timestamp

**cloudevents-structure** pass valid CloudEvents 1.0 in structured mode, type io.hookproof.reference.artifact.created

  - content type: application/cloudevents+json; charset=utf-8
  - mode: STRUCTURED
  - attributes: id, type, time, specversion, data, source, datacontenttype

**idempotency-key** pass the CloudEvents id is constant across retries and the body is signed

  - 3 attempts observed
  - CloudEvents id stable across attempts: cd02cdb1-1f1e-4539-8bf3-ebccaf66cd76

**retries-on-5xx** pass retried and succeeded on attempt 4

  - receiver rejected the first 3 attempts with 500
  - attempts observed: 4
  - gaps: 0.8s, 1.4s, 2.7s

**retries-on-429** pass retried through rate limiting and succeeded on attempt 3

  - receiver answered 429 with Retry-After: 1 for the first 2 attempts
  - attempts observed: 3
  - gaps: 1.0s, 1.0s

**no-retry-on-permanent** pass stopped after the first 410, as it should

  - receiver answered 410 Gone to every attempt
  - attempts observed: 1
  - gaps: no retries

**retries-on-reset** pass retried through the resets and succeeded on attempt 3

  - receiver aborted the first 2 connections with RST
  - attempts observed: 3
  - gaps: 0.6s, 1.2s

**no-false-success-on-partial** pass the truncated 200 was rejected and the delivery was retried

  - receiver sent 200 OK plus 16 body bytes, then RST, on attempt 1
  - attempts observed: 2
  - gaps: 0.9s

**backoff-shape** pass exponential backoff, base about 1.73, starting at 0.8s

  - attempts observed: 4
  - gaps: 0.8s, 1.5s, 2.4s
  - classification: exponential, base about 1.73, first delay 0.8s

**honours-retry-after** pass waited about the requested 6s, distinctly longer than its own backoff

  - natural first backoff after 500: 0.8s
  - Retry-After asked for 6s, next attempt came after 6.0s

**backoff-jitter** pass the schedule varies between runs, so retries are spread out

  - run 1 gaps: 0.6s, 1.3s, 2.9s
  - run 2 gaps: 0.5s, 1.8s, 2.1s
  - largest relative difference between runs: 45.2%

**gives-up-eventually** ? still retrying after 90s, the ceiling is beyond this observation window. Rerun with a longer --max-wait to find it

  - receiver answered 500 to every attempt
  - attempts observed: 7
  - gaps: 0.6s, 2.0s, 3.1s, 6.2s, 12.3s, 29.7s
  - observation window: 90.0s

**retries-on-timeout** pass abandoned the attempt after about 10.7s and retried

  - receiver held attempt 1 open for 14s without responding
  - attempts observed: 2
  - gaps: 10.7s

---

Generated by hookproof. Timings come from a single machine and are indicative, not a benchmark. Retry gaps in particular are affected by scheduler tick size and by whatever else the machine was doing.
