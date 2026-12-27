package io.github.isinghayush007.hybridrag.document;

import io.github.isinghayush007.hybridrag.answer.ClaudeAnswerException;
import io.github.isinghayush007.hybridrag.answer.ClaudeProviderException;
import io.github.isinghayush007.hybridrag.answer.ClaudeTimeoutException;
import io.github.isinghayush007.hybridrag.retrieval.RetrievalUnavailableException;
import org.springframework.core.codec.DecodingException;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.server.ServerWebInputException;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(UnsupportedDocumentException.class)
    ResponseEntity<ProblemDetail> unsupported(UnsupportedDocumentException exception) {
        return problem(HttpStatus.BAD_REQUEST, exception.getCode(), exception.getMessage());
    }

    @ExceptionHandler(InvalidDocumentException.class)
    ResponseEntity<ProblemDetail> invalid(InvalidDocumentException exception) {
        return problem(HttpStatus.BAD_REQUEST, exception.getCode(), exception.getMessage());
    }

    @ExceptionHandler(DocumentNotFoundException.class)
    ResponseEntity<ProblemDetail> notFound(DocumentNotFoundException exception) {
        return problem(HttpStatus.NOT_FOUND, "DOCUMENT_NOT_FOUND", exception.getMessage());
    }

    @ExceptionHandler(ServerWebInputException.class)
    ResponseEntity<ProblemDetail> badInput(ServerWebInputException exception) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Malformed or missing request input");
    }

    @ExceptionHandler(MultipartException.class)
    ResponseEntity<ProblemDetail> malformedMultipart(MultipartException exception) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_MULTIPART_REQUEST", "Malformed multipart request");
    }

    @ExceptionHandler(DecodingException.class)
    ResponseEntity<ProblemDetail> malformedBody(DecodingException exception) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Malformed request body");
    }

    @ExceptionHandler(IngestionCapacityException.class)
    ResponseEntity<ProblemDetail> capacity(IngestionCapacityException exception) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "INGESTION_CAPACITY_EXCEEDED", exception.getMessage());
    }

    @ExceptionHandler(ClaudeTimeoutException.class)
    ResponseEntity<ProblemDetail> answerTimeout(ClaudeTimeoutException exception) {
        return problem(HttpStatus.GATEWAY_TIMEOUT, "ANSWER_PROVIDER_TIMEOUT", exception.getMessage());
    }

    @ExceptionHandler(ClaudeProviderException.class)
    ResponseEntity<ProblemDetail> answerProvider(ClaudeProviderException exception) {
        return problem(HttpStatus.BAD_GATEWAY, "ANSWER_PROVIDER_FAILURE", exception.getMessage());
    }

    @ExceptionHandler(ClaudeAnswerException.class)
    ResponseEntity<ProblemDetail> answerFailure(ClaudeAnswerException exception) {
        return problem(HttpStatus.BAD_GATEWAY, "ANSWER_PROVIDER_FAILURE", exception.getMessage());
    }

    @ExceptionHandler(RetrievalUnavailableException.class)
    ResponseEntity<ProblemDetail> retrievalUnavailable(RetrievalUnavailableException exception) {
        return problem(
                HttpStatus.SERVICE_UNAVAILABLE, "RETRIEVAL_UNAVAILABLE", exception.getMessage());
    }

    @ExceptionHandler({MaxUploadSizeExceededException.class, DataBufferLimitException.class})
    ResponseEntity<ProblemDetail> frameworkLimit(Exception exception) {
        return problem(HttpStatus.PAYLOAD_TOO_LARGE, "DOCUMENT_TOO_LARGE",
                "The upload exceeds the configured limit");
    }


    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(code);
        problem.setProperty("code", code);
        return ResponseEntity.status(status).body(problem);
    }
}