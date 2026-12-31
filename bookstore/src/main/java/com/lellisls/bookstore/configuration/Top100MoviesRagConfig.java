package com.lellisls.bookstore.configuration;

import com.lellisls.bookstore.tools.FileUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.reader.pdf.config.PdfDocumentReaderConfig;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

import java.util.List;

@Configuration
public class Top100MoviesRagConfig {
    private static final Logger log = LoggerFactory.getLogger(Top100MoviesRagConfig.class);
    private final EmbeddingModel embeddingModel;

    @Value("vectorstore-top100movies-80s.json")
    private String vectorStoreName;

    @Value("classpath:/imdb-100GreatestMoviesOfThe1980s.pdf")
    private Resource pdfAllMoviesOfThe80s;

    Top100MoviesRagConfig(EmbeddingModel embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    @Bean
    public SimpleVectorStore getSimpleVectorStoreTop100Movies() {
        var simpleVectorStore = SimpleVectorStore.builder(embeddingModel).build();
        var vectorStoreFile = FileUtil.getVectorStoreFile(vectorStoreName);
        if (vectorStoreFile.exists()) {
            log.info("Loading vector store from file: {}", vectorStoreFile);
            simpleVectorStore.load(vectorStoreFile);
        } else {
            var pdfReader = new PagePdfDocumentReader(pdfAllMoviesOfThe80s,
                    PdfDocumentReaderConfig.builder().withPagesPerDocument(1).build());
            List<Document> rawDocuments = pdfReader.get();
            log.info("Pages/paragraphs extracted: {}", rawDocuments.size());
            var textSplitter = TokenTextSplitter.builder()
                    .withChunkSize(10)
                    .withMinChunkSizeChars(5)
                    .withMinChunkLengthToEmbed(3)
                    .withMaxNumChunks(10000)
                    .withKeepSeparator(true)
                    .build();
            List<Document> documents = textSplitter.apply(rawDocuments)
                    .stream()
                    .peek(doc -> doc.getMetadata().put("source", "imdb-100GreatestMoviesOfThe1980s.pdf"))
                    .toList();
            log.info("VectorStore loaded with data!");
            simpleVectorStore.add(documents);
            log.info("Storing...");
            simpleVectorStore.save(vectorStoreFile);
        }

        return simpleVectorStore;
    }
}
