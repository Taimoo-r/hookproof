# Claim strategy comparison

**Run at:** 2026-08-16T08:11:59.894441700Z  
**Environment:** Windows 11, JDK 17.0.19, 12 cores. Targets: H2 in process

Read the ratios, not the absolute numbers. Every database here runs on the same
machine as the workers, in process for H2 and as a container otherwise, so there is
no realistic network latency between a dispatcher and its database and a deployment
with any distance between the two will see different figures. What survives that
caveat is the comparison between two strategies measured against each other in the
same run.

| Dialect | Strategy | Rows | Workers | Time | Claims/s | Relative | Correctness |
|---|---|---|---|---|---|---|---|
| h2 | `cas` | 20000 | 8 | 3.91s | 5,110 | 1.00x | correct |

Relative is against the compare and swap result for the same dialect, which is the strategy that works everywhere.

## Dialect support

| Dialect | Fast path available |
|---|---|
| h2 | none |
| postgresql | FOR UPDATE SKIP LOCKED |
| mysql | FOR UPDATE SKIP LOCKED |
| sqlserver | WITH (UPDLOCK, READPAST) |

Compare and swap works on all four, which is why it is the floor rather than a compromise. H2 is the only one with no faster path, so the fallback has to exist whatever else is built on top of it.
