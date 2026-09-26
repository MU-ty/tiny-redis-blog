package dev.learning.blog.web;

import dev.learning.blog.article.ArticleNotFound;
import dev.learning.blog.article.ArticleForbidden;
import dev.learning.blog.article.VersionConflict;
import dev.learning.blog.auth.AuthConflict;
import dev.learning.blog.auth.AuthRequired;
import dev.learning.blog.auth.TooManyRequests;
import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(ArticleNotFound.class)
    public ProblemDetail notFound(ArticleNotFound e) { return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage()); }
    @ExceptionHandler(ArticleForbidden.class)
    public ProblemDetail forbidden(ArticleForbidden e) { return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage()); }
    @ExceptionHandler(VersionConflict.class)
    public ProblemDetail conflict(VersionConflict e) { return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage()); }
    @ExceptionHandler(AuthConflict.class)
    public ProblemDetail authConflict(AuthConflict e) { return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage()); }
    @ExceptionHandler(AuthRequired.class)
    public ProblemDetail unauthorized(AuthRequired e) { return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, e.getMessage()); }
    @ExceptionHandler(TooManyRequests.class)
    public ProblemDetail rateLimited(TooManyRequests e) { return ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()); }
    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
            ConstraintViolationException.class, HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ProblemDetail invalid(Exception e) { return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid request: check required fields, lengths, version and pagination bounds"); }
    @ExceptionHandler(DataAccessException.class)
    public ProblemDetail database(DataAccessException e) { return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Database temporarily unavailable"); }
}
