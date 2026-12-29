package com.lellisls.bookstore.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BookstoreRAG {
    @GetMapping("/api/rag/describe-book")
    public String describeBook(@RequestParam String query) {
        return "Hello world";
    }
}