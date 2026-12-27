# RagDiff

[Releases](https://github.com/1234y6cgg/RagDiff/releases) · [CI](https://github.com/1234y6cgg/RagDiff/actions/workflows/ci.yml) · [MIT license](../LICENSE) · [Third-party notices](../THIRD_PARTY.md)

A local regression dashboard and CLI for retrieval-augmented generation. Compare two runs on the same questions, inspect regressions, and enforce quality thresholds in CI. The dashboard is in Chinese.

## [v1.1.0](https://github.com/1234y6cgg/RagDiff/releases/tag/v1.1.0) · RAG Lab

Download the [executable JAR](https://github.com/1234y6cgg/RagDiff/releases/download/v1.1.0/ragdiff-1.1.0.jar) and run `java -jar ragdiff-1.1.0.jar` with Java 17. Open [RAG Lab](http://127.0.0.1:8080/lab.html) to compare chunking, retrieval, reranking, answers and citations side by side. The default example runs locally without API keys.

Both default strategies retrieve the right document for every answerable question. Only five of six annotated quotes survive the first strategy's chunk boundaries, compared with six of six for the second. Inspect the first question to see why this changes the answer from 7 to 30 days.

Try a draft document, run a paired evaluation on a published dataset, or restore a saved configuration from MySQL history. See the [lab guide](lab.md) for optional embedding and chat endpoints. To build from the [source ZIP](https://github.com/1234y6cgg/RagDiff/releases/download/v1.1.0/ragdiff-1.1.0-source.zip), run `sh mvnw package` with JDK 17 and start `java -jar target/ragdiff.jar`.

![RAG Lab comparing answers and retrieved evidence](lab.png)

## v1.0.1 · Dashboard and team deployment

![Dashboard with paired results](dashboard.png)

Select the three regressions in the demo to inspect Q02, Q07 and Q09. The new sidebar becomes a menu on [small screens](mobile.png).

With JDK 17 and Docker Compose v2, run `.\release.ps1` on Windows or `sh release.sh` with OpenSSL on Linux/macOS. Sign in at [the account page](http://127.0.0.1:18090/account.html) as `admin` with the generated `RAGDIFF_ADMIN_PASSWORD` from `.env.release`. Change it after login. Keep this file private.

Grant viewer, editor or admin access per project. In [Swagger UI](http://127.0.0.1:18090/swagger-ui/index.html), call `POST /api/auth/login` and supply the returned token and a project ID from `profile.projects` under **Authorize**. The examples below use the separate loopback-only single-user server on port 8080.

![Recorded demo using local fixtures](demo.gif)

[Architecture](architecture.svg) · [Deployment and access](team.md) · [Performance measurements](performance.md)

## v0.9 · Traces and failure analysis

Open [Trace diagnostics](http://127.0.0.1:8080/insights.html) to explore an 18-question loopback demo with simulated server spans. Inspect each HTTP attempt, compare baseline and candidate document lists, and see which stage lost relevant evidence. Without upstream spans, the dashboard shows only available observations. Review flags and local TF-IDF clustering leave the original score and release gate unchanged.

```bash
java -jar target/ragdiff.jar batch-demo target/trace-batch.json
java -jar target/ragdiff.jar insights target/trace-batch.json target/insights.json
```

For an optional model-written report set RAGDIFF_ANALYST_URL, RAGDIFF_ANALYST_MODEL and, if needed, RAGDIFF_ANALYST_API_KEY. Request it from the report dialog or add `--model` to the second command. Only aggregate statistics and cluster codes are sent to the analyst. See the [trace contract](insights.md) and [example output](insights-example.json).

## v0.8 · Scheduled regression and quality gates

Try the [monitor dashboard](http://127.0.0.1:8080/monitor.html) with the built-in loopback demo. Enable MySQL and Redis for persistent schedules, version-pinned test suites, webhook retries and recovery notifications. Each run checks the candidate against absolute thresholds, its paired baseline and the last passing candidate. New schedules start paused.

```bash
java -jar target/ragdiff.jar batch-demo target/batch.json
java -jar target/ragdiff.jar gate examples/regression-policy.json target/batch.json target/decision.json
```

Require both steps to succeed before deploying. The gate returns 0 for PASS, 2 for BLOCK, and 1 for errors. An optional previous batch may be supplied before the output path. See the [monitor guide](monitor.md) and [reusable live workflow](../.github/workflows/regression.yml).

## v0.7 · Versioned evaluation datasets

Open [Datasets](http://127.0.0.1:8080/datasets.html) and load the synthetic manual to generate twelve pending questions. Import UTF-8 text or Markdown, DOCX, or a PDF with a text layer. Use local generation or explicitly configure a separate generation model. Check the source quote, edit acceptable answers and difficulty, then approve questions for publication. Export a frozen version as batch JSON or open it directly in the batch dashboard. The evaluation dashboard groups results by difficulty. Drafts and versions use MySQL when configured and otherwise live only in memory. See the [dataset guide](datasets.md).

![Dataset review](annotation.png)

## v0.6 · Multiple judges, agreement and costs

Open the [three-judge demo](http://127.0.0.1:8080/#judge) and inspect the flagged disagreements, then view [simulated costs](http://127.0.0.1:8080/costs.html#demo). All demo decisions, prices and token counts are synthetic. No API key is needed.

Set `RAGDIFF_JUDGES` to a JSON array following [this example](../examples/judges.json). Configure one to four unique model IDs. Each key is referenced by environment variable name. The first judge drives semantic thresholds. Every judge contributes to the error gate. Comparisons use common valid answers and include mean absolute score gaps, hallucination agreement and Cohen’s kappa. Input and output prices are USD per million tokens. Missing usage or prices are marked separately. The dashboard covers judge costs only. [Setup and accounting](panel.md)

![Judge usage and cost estimates](costs.png)

## v0.5 · Redis queue and resumable evaluation

With Docker Desktop running, build the JAR and run `.\start-queue.ps1` on Windows. Open the [batch dashboard](http://127.0.0.1:8080/batch.html), set concurrency to 1 and enqueue the demo. Cancel after a few calls and retry. The new batch reuses completed answers and reviews. Redis orders jobs and MySQL stores per-side checkpoints. A restarted worker resumes expired jobs under their original IDs. Requests still in flight can be repeated. See the [queue guide](queue.md) and [process recovery test](../scripts/recovery-smoke.cjs). The default CLI and in-memory Web mode still work without either service.

![Queue and selective retry](queue.png)

## v0.4 · Experiment history and trend analysis

After building on Windows, run `.\start-history.ps1` with Docker Desktop available. Open [History](http://127.0.0.1:8080/history.html) and generate six labelled simulations. Compare two candidate versions, inspect regressions, or archive and restore experiments. The chart groups runs by question and annotation fingerprint, K, source, effective scoring population and, where relevant, judge identity and rubric.

For an existing MySQL database, set `RAGDIFF_DB_URL` (JDBC), `RAGDIFF_DB_USER` and `RAGDIFF_DB_PASSWORD` before starting Java. Completed batches, live reviews and CLI runs are saved automatically. Web offline runs require explicit saving. Snapshots include questions, answers and evidence. Exit code 5 signals a database write failure after the CLI has written the local report. Without a database, the previous ephemeral mode remains available. See [schema](../src/main/resources/history.sql) and [setup](history.md).

![Experiment history](history.png)

## v0.3 · Concurrent batch evaluation

Run `java -jar target/ragdiff.jar batch-demo target/batch.json` for an offline smoke test with two loopback HTTP endpoints, or use the [batch dashboard](http://127.0.0.1:8080/batch.html) after startup. Both endpoints replay synthetic answers.

For live evaluation, set `RAGDIFF_BASELINE_URL` and `RAGDIFF_CANDIDATE_URL` to the full POST endpoints. Use the corresponding `_API_KEY` variables for bearer authentication. Run `java -jar target/ragdiff.jar batch examples/suite.json target/live.json`. Replace `batch` with `batch-judge` for optional semantic scoring. Each endpoint receives only `id`, `question` and `topK`. Return a JSON object with `retrieved`, `answer`, `abstained`, `citations` and, for judging, `contexts`. A failed request excludes the pair and fails the batch with exit code 4. See [example suite](../examples/suite.json) and [report](batch-report.json).

## v0.2 · Optional LLM judge

Try the [offline judge demo](http://127.0.0.1:8080/#judge) after startup. The verdicts are hand-written examples. For live evaluation, supply the actual generation evidence as a document ID to text map in each run's `contexts`. Set `RAGDIFF_JUDGE_URL` to the full Chat Completions endpoint, `RAGDIFF_JUDGE_MODEL` to the model ID and, if required, `RAGDIFF_JUDGE_API_KEY` in the server environment. Use `java -jar target/ragdiff.jar judge examples/judge-demo.json target/judged.json` or `POST /api/judge`. Live judging sends questions, answers and contexts to that endpoint and may incur costs. Exit 3 indicates judge errors.

Faithfulness measures the fraction of supported claims. Relevance is independently graded from 0 to 4. An answer is flagged when at least one claim is contradicted or lacks evidence. Quotes are checked against the provided text. Review flagged claims manually. See the [example](../examples/judge-demo.json) and [report](judge-report.json).

[中文](../README.md) · [Input](../examples/demo.json) · [Report](demo-report.json)

![Inspecting a single regression](detail.png)

## Run

Use JDK 17. The Maven wrapper downloads build dependencies on the first run. On Windows use `.\mvnw.cmd` in place of `sh mvnw`.

```bash
sh mvnw clean verify
java -jar target/ragdiff.jar
```

Open [localhost](http://127.0.0.1:8080). No database, hosted model or API key is required. The 18 example questions and both sets of predictions are synthetic. Open question 09 to see a correct document fall from rank 1 to rank 4 and an answer change from 100 GB to 10 GB.

## Evaluate your own runs

Match both runs by question ID and use [this input structure](../examples/minimal.json). Supply ranked document IDs, cited IDs, answer text, an explicit abstention flag and latency. Use the same document identifier scheme for both runs. For unanswerable questions, leave both `references` and `relevant` empty. The input limit is 2,000 pairs and 5 MiB.

```bash
java -jar target/ragdiff.jar eval examples/demo.json target/report.json
```

The output path must be new. Exit codes are 0 for success, 1 for invalid input or I/O errors and 2 for a failed gate. The report is still available on gate failure. The web service accepts the same JSON via `POST /api/evaluate`.

## What the numbers mean

- Answerable questions contribute to Recall@K, Precision@K, MRR@K, binary nDCG@K, exact match, token F1 and citation precision and recall. A valid citation must be both retrieved and marked relevant.
- Unanswerable questions contribute to abstention rate. All questions contribute to nearest-rank P95 latency.
- Differences are candidate minus baseline. Mean scores include paired percentile bootstrap intervals with 2,000 resamples when at least two pairs are available.
- Changing K re-evaluates retrieval against logged rankings. It does not generate new answers. Token overlap and citation IDs cannot establish factual correctness. Review flagged cases against the original evidence.
