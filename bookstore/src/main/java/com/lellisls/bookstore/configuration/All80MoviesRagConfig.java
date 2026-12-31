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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
        if (count != null && count > 0) {
            log.info("Table {} already holds {} entries, skipping data load.", VECTOR_TABLE, count);
            return pgVectorStore;
        }

        List<Document> documents;
        try {
            documents = Files.readAllLines(Path.of(movies.getURI()))
                    .stream()
                    .filter(line -> !line.isBlank())
                    .map(line -> new Document(line, Map.of("filename", "movies-80s.txt")))
                    .toList();
        }
        catch (IOException e) {
            throw new IllegalStateException("Failed to read movies-80s.txt", e);
        }
        log.info("Movies loaded: {}", documents.size());

        long startTime = System.currentTimeMillis();

        // Apple M4: 4 performance + 6 efficiency cores, availableProcessors() == 10.
        // Ingestion threads are IO bound (local Ollama HTTP calls plus Postgres batch
        // writes), so one worker per core keeps new embedding requests queued in front
        // of the local model while earlier batches are concurrently written to Postgres.
        int parallelism = Math.max(1, Runtime.getRuntime().availableProcessors());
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
        finally {
            executor.shutdown();
        }

        log.info("Ingested {} documents into {} in {} ms ({} parallel workers)", processed.get(), VECTOR_TABLE,
                System.currentTimeMillis() - startTime, parallelism);
        return pgVectorStore;
    }

    private void ingestBatch(PgVectorStore store, List<Document> batch, int total, AtomicInteger processed) {
        // One Ollama embed request for the whole batch, then upsert() writes the
        // precomputed vectors without re-embedding them.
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
