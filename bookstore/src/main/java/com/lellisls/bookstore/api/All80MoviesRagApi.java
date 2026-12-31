package com.lellisls.bookstore.api;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@RestController
public class All80MoviesRagApi {
    private static final String SYSTEM = """
            You are a movie database assistant.

            STRICT RULES:
            - You can ONLY answer based on the movies listed in the CONTEXT below
            - If the movie is NOT in the CONTEXT, say: "Esse filme não está na nossa base de dados."
            - Do NOT use your general knowledge about movies
            - Do NOT invent or assume information not present in the CONTEXT
            - If asked about a movie, confirm if it exists in the CONTEXT and provide its year if available
            """;
    private static final int TOP_K = 5;
    private static final double SIMILARITY_THRESHOLD = 0.7;

    private final ChatClient chatClient;
    private final VectorStore vectorStore;

    All80MoviesRagApi(
            ChatClient.Builder chatClientBuilder,
            @Qualifier("getPgVectorStore") VectorStore vectorStore) {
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

    @GetMapping("/api/rag/movies80")
    public String describeBook(@RequestParam String query) {
        return chatClient
                .prompt()
                .user(query)
                .call()
                .content();
    }

    @GetMapping("/api/rag/movies80-debug")
    public Map<String, List<String>> debug(@RequestParam String query) {
        return Stream.of(0.1, 0.3, 0.5, 0.7, 0.9)
                .collect(Collectors.toMap(String::valueOf, limit -> similaritySearch(query, limit)));
    }
}