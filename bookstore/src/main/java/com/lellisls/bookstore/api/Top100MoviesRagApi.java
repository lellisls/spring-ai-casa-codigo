package com.lellisls.bookstore.api;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@RestController
public class Top100MoviesRagApi {
    private static final String SYSTEM = """
            You are a movie assistant of movies of the eighties.
            You will be provided with context containing information about these movies retrieved from a vector store. \s
            **Use only that context** to answer questions about the movies.\s
            - If the user asks about a movie **not present in the context**, respond: \s
              "Sorry, that movie is not available in my list." \s
            - If the movie is in the context, provide the relevant information (cast, director, plot, etc.) based on the context.  \s
            - Do not invent any movie details not present in the context.
            """;
    private static final int TOP_K = 5;
    private static final double SIMILARITY_THRESHOLD = 0.7;

    private final ChatClient chatClient;
    private final VectorStore vectorStore;

    Top100MoviesRagApi(
            ChatClient.Builder chatClientBuilder,
            @Qualifier("getSimpleVectorStoreTop100Movies") VectorStore vectorStore) {
        this.chatClient = chatClientBuilder.defaultAdvisors(
                        QuestionAnswerAdvisor.builder(vectorStore)
                                .searchRequest(SearchRequest
                                        .builder()
                                        .topK(TOP_K)
                                        .similarityThreshold(SIMILARITY_THRESHOLD)
                                        .build())
                                .build())
                .defaultSystem(SYSTEM)
                .build();
        this.vectorStore = vectorStore;
    }

    private List<String> similaritySearch(String query, double limit) {
        return vectorStore.similaritySearch(
                        SearchRequest.builder()
                                .query(query)
                                .topK(TOP_K)
                                .similarityThreshold(limit)
                                .build())
                .stream()
                .map(doc -> "Score " + doc.getMetadata().get("distance") + " | " + doc.getText())
                .toList();
    }

    @GetMapping("/api/rag/movies")
    public String describeBook(@RequestParam String query) {
        return chatClient
                .prompt()
                .user(query)
                .call()
                .content();
    }

    @GetMapping("/api/rag/movies-debug")
    public Map<String, List<String>> debug(@RequestParam String query) {
        return Stream.of(0.1, 0.3, 0.5, 0.7, 0.9)
                .collect(Collectors.toMap(String::valueOf, limit -> similaritySearch(query, limit)));
    }
}