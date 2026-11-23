# Search limits in Truffle frame-slot forwarding

Ordinary Truffle PE bounds the work it spends finding the definition of a frame slot.
The early walk can inspect 64 fixed predecessors. A deeper query, either at a closed
merge during decode or at graph cleanup, gets 8,192 visits shared across all paths.
Its recursion depth must stay below 128. Following a chain of fixed predecessors
is iterative; only following merge inputs or a loop exit increases the depth.
Exhausting a budget leaves the getter available to later optimization.

## Observations

One synchronous last-tier target compilation per row, HotSpot/jargraal, JDK 25
on arm64, Graal revision `4df5607a4f8`, GraalPy `a7268353ad`.
Temporary trace probes counted actual loop-body visits (including unsuccessful
searches), not guest executions or distinct graph nodes. Depth is zero-based.
Counts include graphs decoded for inlining within that compilation.

| Workload | Early walks | Max early steps | Deeper queries | Visits p95 / max | Max depth |
|---|---:|---:|---:|---:|---:|
| SL AST Fibonacci | 8 | 8 | 6 | 23 / 23 | 1 |
| SL AST branch/loop sum | 8 | 20 | 12 | 76 / 76 | 5 |
| SL bytecode Fibonacci | 58 | 4 | 58 | 39 / 45 | 1 |
| SL bytecode branch/loop sum | 36 | 4 | 36 | 53 / 151 | 4 |
| GraalPy Fibonacci | 42 | 6 | 42 | 45 / 53 | 1 |
| GraalPy branch/loop sum | 29 | 4 | 29 | 62 / 190 | 4 |
| GraalPy standard library: `textwrap.dedent` | 61 | 12 | 61 | 321 / 1,881 | 19 |
| Bytecode DSL: 256 checked additions | 513 | 7 | 513 | 4 / 4 | 0 |
| Bytecode DSL: 96 reconverging runtime branches | 1,059 | 7 | 1,059 | 47 / 47 | 2 |
| Bytecode DSL: runtime loop with 128 additions | 524 | 7 | 524 | 4 / 1,963 | 2 |

No search in these ten compilations stopped because of a limit. Pooled across
2,338 early walks, the median / p99 / maximum was **2 / 7 / 20** steps. For the
2,340 deeper queries (6 during decoding, 2,334 at cleanup), it was **3 / 47 / 1,963**
visits and **0 / 2 / 19** levels of recursion. Percentiles use nearest rank;
the pooled distribution weights each search equally and is dominated by the
synthetic methods. Non-budget misses still occur: for example, two reads in
`dedent` reached the frame allocation without finding a matching store.

## When the work limit matters

Increasing the synthetic loop body from 128 to **640 additions** produced one
cleanup query that stopped at 8,192 visits (1 of 2,572 queries). Recompiling the
same workload with only the work budget raised to 32,768 let that search finish
in **9,643 visits at depth 1**. All 2,572 reads then forwarded; guest checks passed
with either budget. This extra run is not included in the table.

The long search was shallow: increasing the recursion limit would not have helped.
Keep the limits internal. The measurements show headroom on the sampled roots, not
that larger limits would improve compilation time or that other languages cannot
reach them.
