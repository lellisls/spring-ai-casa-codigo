# movies80 RAG load test (JMeter)

Exercises `GET http://localhost:8080/api/rag/movies80?query=<word>` on the bookstore
app. Each request picks one random word from `dictionary.txt` (636 words sampled from
`/usr/share/dict/words` plus movie-domain terms), so every sample embeds a different
query and runs the full RAG path: query embedding (local Ollama
`mxbai-embed-large`), pgvector similarity search, and a `gemma3:4b` chat completion.

## Files

- `movies80-test-plan.jmx` — the test plan. Thread group + one HTTP sampler with a
  JSR223 (Groovy) pre-processor that draws the random word, an HTTP-200 response
  assertion, and a duration assertion.
- `dictionary.txt` — one word per line; the pre-processor loads it once per JVM and
  picks a word uniformly at random per request.
- `run.sh` — headless CLI runner with an HTML dashboard.

## Run (CLI)

```zsh
cd jmeter
chmod +x run.sh
./run.sh              # 2 threads, 60 s
./run.sh 8 120        # 8 threads ramping over 5 s, 120 s duration
./run.sh 4 300 mydir  # custom dashboard directory
```

Each run writes `results-<timestamp>.jtl` and an HTML dashboard in `report-*/`.

## Run (GUI)

```zsh
jmeter -t movies80-test-plan.jmx
```

## Tunables (all `-J` properties)

| Property            | Default        | Meaning                                   |
|---------------------|----------------|-------------------------------------------|
| `threads`           | `2`            | Concurrent virtual users                  |
| `rampup`            | `5`            | Ramp-up seconds                            |
| `duration`          | `60`           | Test duration seconds                      |
| `host` / `port`     | `localhost`/`8080` | Target of the HTTP sampler            |
| `dictionaryPath`    | `dictionary.txt` | Resolved against the JMeter working dir |
| `responseTimeout`   | `120000`       | HTTP response timeout, ms                  |
| `maxResponseMillis` | `120000`       | Duration assertion budget, ms             |

Keep `threads` small (2-8). Each request does a local LLM completion; throughput is
bounded by Ollama, not by the app, so higher thread counts mostly build a queue in
Tomcat and inflate latency rather than raise requests/second.
