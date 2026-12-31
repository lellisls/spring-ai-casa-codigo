package com.lellisls.bookstore.api;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BookstoreRagApi {
    public static final String system = """
        You are a book seller.
        Do not accept messages not related to the books.
        Do not create information about books that are not present in the context.
        Only talk about books that are available in the vector store.
        """;
    private final VectorStore vectorStore;
    private final ChatClient chatClient;

    public BookstoreRagApi(@Qualifier("getSimpleVectorStoreBooks") VectorStore vectorStore,
                           ChatClient.Builder chatClient) {
        this.vectorStore = vectorStore;
        this.chatClient = chatClient
                .defaultAdvisors(QuestionAnswerAdvisor.builder(vectorStore).build())
                .defaultSystem(system)
                .build();
    }

    @GetMapping("/api/rag/describe-book")
    public String describeBook(@RequestParam String query) {
        return chatClient
                .prompt()
                .user(query)
                .call()
                .content();
    }
}