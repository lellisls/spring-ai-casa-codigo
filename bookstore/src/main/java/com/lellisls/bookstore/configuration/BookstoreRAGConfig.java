package com.lellisls.bookstore.configuration;

import com.lellisls.bookstore.tools.FileUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Configuration
public class BookstoreRAGConfig {

    private static final Logger log = LoggerFactory.getLogger(BookstoreRAGConfig.class);

    private final EmbeddingModel embeddingModel;

    @Value("vectorstore-books.json")
    private String vectorStoreFilePath;

    @Value("classpath:/books.txt")
    private Resource books;

    BookstoreRAGConfig(EmbeddingModel embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    @Bean
    public SimpleVectorStore getSimpleVectorStoreBooks() throws IOException {
        var simpleVectorStore = SimpleVectorStore.builder(embeddingModel).build();
        var vectorStoreFile = FileUtil.getVectorStoreFile(vectorStoreFilePath);
        if(vectorStoreFile.exists()) {
            log.info("Using vector store from file: {}", vectorStoreFilePath);
            simpleVectorStore.load(vectorStoreFile);
        } else {
            long startTime = System.currentTimeMillis();
            log.info("Creating vector store. Loading...");
            List<Document> documents = Files.readAllLines(Path.of(books.getURI()))
                    .stream()
                    .filter(line -> !line.isBlank())
                    .map(line -> new Document(line, Map.of("document", "books.txt")))
                    .toList();
            log.info("Loaded books count: {}", documents.size());
            simpleVectorStore.add(documents);

            log.info("Storing...");
            long executionTime = System.currentTimeMillis() - startTime;
            log.info("Execution time: {} ms", executionTime);
        }
        return simpleVectorStore;
    }
}
