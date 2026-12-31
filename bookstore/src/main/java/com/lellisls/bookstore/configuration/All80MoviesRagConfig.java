package com.lellisls.bookstore.configuration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

@Configuration
public class All80MoviesRagConfig {
    private static final Logger log = LoggerFactory.getLogger(All80MoviesRagConfig.class);

    @Value("classpath:/movies-80s.txt")
    private Resource movies;

    private final EmbeddingModel embeddingModel;

    All80MoviesRagConfig(EmbeddingModel embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    @Bean
    public PgVectorStore getPgVectorStore(JdbcTemplate jdbcTemplate) throws IOException {
        var pgVectorStore = PgVectorStore.builder(jdbcTemplate, embeddingModel)
                .initializeSchema(true)
                .build();
        pgVectorStore.afterPropertiesSet();

        boolean tableExists = Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                SELECT EXISTS(
                    SELECT 1 FROM information_schema.tables
                    WHERE table_name = 'vector-store'
                )
                """, Boolean.class));
        if (tableExists) {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM vector_store", Integer.class);
            if (count != null && count > 0) {
                log.info("Vector Store already filled with {} entries, skipping data load.", count);
                return pgVectorStore;
            }
        }
        List<Document> documents = Files.readAllLines(Path.of(movies.getURI()))
                .stream()
                .filter(line -> !line.isBlank())
                .map(line -> new Document(line, Map.of("filename", "movies-80s.txt")))
                .toList();
        log.info("Movies loaded: {}", documents.size());
        var counter = new AtomicInteger(0);
        var batchSize = 10;
        for(int i = 0; i < documents.size(); i += batchSize)
        {
            List<Document> batch = documents.subList(i, Math.min(i + batchSize, documents.size()));
            pgVectorStore.add(batch);
            var processed = counter.addAndGet(batchSize);
            log.info("Processed: {}/{} ({}%)", processed, documents.size(), (int) (processed * 100) / documents.size());
        }
        return pgVectorStore;
    }
}
