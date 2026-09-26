package dev.learning.blog.article;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ArticleInput(
        @NotBlank @Size(max = 200) String title,
        @NotBlank @Size(max = 12000) String content,
        @NotBlank @Size(max = 60) String author) {}
