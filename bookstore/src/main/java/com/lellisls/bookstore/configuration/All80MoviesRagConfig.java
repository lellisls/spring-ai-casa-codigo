package com.lellisls.bookstore.configuration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.EmbeddedDocument;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

@Configuration
public class All80MoviesRagConfig {
    private static final Logger log = LoggerFactory.getLogger(All80MoviesRagConfig.class);

    /**
     * Table created by {@link PgVectorStore} itself; referenced here only for the
     * "already ingested?" check.
     */
    private static final String VECTOR_TABLE = PgVectorStore.DEFAULT_TABLE_NAME;

    /**
     * Lines in movies-80s.txt are short titles (max ~131 chars), so a single Ollama
     * /api/embed request can carry hundreds of inputs. 256 texts per request cuts the
     * HTTP round trips roughly 25x compared with the previous batch-of-ten loop, while
     * keeping each request well inside the model's 512-token context per input.
     */
    private static final int EMBED_BATCH_SIZE = 256;

    /** Log ingestion progress at most every N documents. */
    private static final int PROGRESS_LOG_INTERVAL = 4_096;

    /**
     * Retries for a single embed+write batch. The local Ollama runner can briefly
     * return HTTP 400 wrapping a "Post ...: EOF" error while its llama-server slot is
     * being torn down or reloaded mid-request; such blips are transient.
     */
    private static final int BATCH_ATTEMPTS = 3;

    private static final long BATCH_RETRY_BACKOFF_MILLIS = 2_000;

    @Value("classpath:/movies-80s.txt")
    private Resource movies;

    /**
     * Must match the embedding width of spring.ai.ollama.embedding.model
     * (mxbai-embed-large = 1024); also used by the store's create-table DDL.
     */
    @Value("${spring.ai.vectorstore.pgvector.dimensions:1024}")
    private int embeddingDimensions;

    private final EmbeddingModel embeddingModel;

    All80MoviesRagConfig(EmbeddingModel embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    @Bean
    public PgVectorStore getPgVectorStore(JdbcTemplate jdbcTemplate) {
        var pgVectorStore = PgVectorStore.builder(jdbcTemplate, embeddingModel)
                .initializeSchema(true)
                .dimensions(embeddingDimensions)
                .build();
        pgVectorStore.afterPropertiesSet();

        Integer count = existingRowCount(jdbcTemplate);

        List<Document> documents;
        try {
            documents = Files.readAllLines(Path.of(movies.getURI()))
                    .stream()
                    .filter(line -> !line.isBlank())
                    .distinct()
                    .map(line -> new Document(deterministicId(line), line, Map.of("filename", "movies-80s.txt")))
                    .toList();
        }
        catch (IOException e) {
            throw new IllegalStateException("Failed to read movies-80s.txt", e);
        }
        log.info("Movies loaded: {}", documents.size());

        // Skip only when the table already holds every document; a partially ingested
        // table (e.g. after an aborted run) is resumed, not skipped, and the
        // deterministic ids below make the re-run upsert instead of duplicating rows.
        if (count != null && count >= documents.size()) {
            log.info("Table {} already holds {} of {} entries, skipping data load.", VECTOR_TABLE, count,
                    documents.size());
            return pgVectorStore;
        }
        if (count != null && count > 0) {
            log.info("Table {} holds {} of {} entries; resuming ingestion.", VECTOR_TABLE, count, documents.size());
        }

        long startTime = System.currentTimeMillis();

        // Apple M4: 4 performance + 6 efficiency cores, availableProcessors() == 10.
        // The local Ollama runner serves embeddings from a single llama-server slot
        // (-np 1), so requests beyond a handful only pile up in its queue and can
        // stress the runner into the transient EOF failures seen on 2026-12-31. Four
        // workers keep that queue full (embedding compute) while other threads write
        // finished batches to Postgres concurrently.
        int parallelism = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), 4));
        ExecutorService executor = Executors.newFixedThreadPool(parallelism);
        var processed = new AtomicInteger(0);
        try {
            var futures = new ArrayList<CompletableFuture<Void>>();
            for (int i = 0; i < documents.size(); i += EMBED_BATCH_SIZE) {
                List<Document> batch = documents.subList(i, Math.min(i + EMBED_BATCH_SIZE, documents.size()));
                futures.add(CompletableFuture.runAsync(
                        () -> ingestBatch(pgVectorStore, batch, documents.size(), processed), executor));
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        }
        catch (RuntimeException e) {
            throw new IllegalStateException(
                    "Parallel ingestion into " + VECTOR_TABLE + " failed after "
                            + processed.get() + "/" + documents.size() + " documents; "
                            + "a restart resumes it thanks to deterministic document ids",
                    e);
        }
        finally {
            executor.shutdown();
        }

        log.info("Ingested {} documents into {} in {} ms ({} parallel workers)", processed.get(), VECTOR_TABLE,
                System.currentTimeMillis() - startTime, parallelism);
        return pgVectorStore;
    }

    private void ingestBatch(PgVectorStore store, List<Document> batch, int total, AtomicInteger processed) {
        for (int attempt = 1; attempt <= BATCH_ATTEMPTS; attempt++) {
            try {
                // One Ollama embed request for the whole batch, then upsert() writes
                // the precomputed vectors without re-embedding them. Deterministic
                // document ids make the ON CONFLICT (id) clause a no-op overwrite for
                // batches already written by an earlier (aborted) ingestion run.
                List<float[]> embeddings = embeddingModel.embed(
                        batch.stream().map(Document::getText).toList());
                var entries = new ArrayList<EmbeddedDocument>(batch.size());
                for (int i = 0; i < batch.size(); i++) {
                    entries.add(new EmbeddedDocument(batch.get(i), embeddings.get(i)));
                }
                store.upsert(entries);

                int done = processed.addAndGet(batch.size());
                if (done % PROGRESS_LOG_INTERVAL < EMBED_BATCH_SIZE || done >= total) {
                    log.info("Processed: {}/{} ({}%)", done, total, done * 100 / total);
                }
                return;
            }
            catch (RuntimeException e) {
                if (attempt == BATCH_ATTEMPTS) {
                    throw e;
                }
                log.warn("Embedding batch of {} documents failed (attempt {}/{}), retrying in {} ms: {}",
                        batch.size(), attempt, BATCH_ATTEMPTS, BATCH_RETRY_BACKOFF_MILLIS, e.getMessage());
                try {
                    Thread.sleep(BATCH_RETRY_BACKOFF_MILLIS * attempt);
                }
                catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Ingestion interrupted", ie);
                }
            }
        }
    }

    /**
     * Stable UUID derived from the line itself (UUID v3 of the filename-prefixed text),
     * so every ingestion run computes the same id for the same movie line and the
     * store's upsert replaces rows instead of accumulating duplicates across restarts.
     */
    private static String deterministicId(String line) {
        return UUID.nameUUIDFromBytes(("movies-80s.txt\n" + line).getBytes(StandardCharsets.UTF_8)).toString();
    }

    /**
     * Returns the row count of the vector table, or null when the table does not exist
     * yet. Both schema and table name are the store defaults ("public"."vector_store");
     * they are unquoted identifiers, so Postgres folds them to lower case.
     */
    private Integer existingRowCount(JdbcTemplate jdbcTemplate) {
        try {
            return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM public." + VECTOR_TABLE, Integer.class);
        }
        catch (DataAccessException e) {
            return null;
        }
    }
}
