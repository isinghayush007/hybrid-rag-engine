package io.github.isinghayush007.hybridrag.document;

import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentView;
import io.github.isinghayush007.hybridrag.document.DocumentModels.IngestionResponse;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/v1/documents")
public class DocumentController {

    private final DocumentService documentService;
    private final DocumentIngestionService ingestionService;
    private final long maxUploadBytes;

    public DocumentController(
            DocumentService documentService,
            DocumentIngestionService ingestionService,
            RagProperties properties) {
        this.documentService = documentService;
        this.ingestionService = ingestionService;
        this.maxUploadBytes = properties.upload().maxBytes();
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<ResponseEntity<IngestionResponse>> upload(
            @RequestPart("file") FilePart file,
            @RequestPart(name = "sourceUri", required = false) String sourceUri) {
        return readContent(file)
                .flatMap(content -> documentService.register(
                        file.filename(), contentType(file), content, sourceUri))
                .map(result -> {
                    if (!ingestionService.ingestAsync(result.response().versionId())) {
                        throw new IngestionCapacityException();
                    }
                    return ResponseEntity
                            .status(result.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                            .body(result.response());
                });
    }

    @GetMapping
    public Flux<DocumentView> list() {
        return documentService.list();
    }

    @GetMapping("/{documentId}")
    public Mono<DocumentView> get(@PathVariable String documentId) {
        return documentService.get(documentId);
    }

    @DeleteMapping("/{documentId}")
    public Mono<ResponseEntity<Void>> delete(@PathVariable String documentId) {
        return documentService.delete(documentId)
                .thenReturn(ResponseEntity.noContent().build());
    }

    private Mono<byte[]> readContent(FilePart file) {
        int limit = (int) Math.min(maxUploadBytes, Integer.MAX_VALUE);
        return DataBufferUtils.join(file.content(), limit)
                .map(buffer -> {
                    try {
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                        return bytes;
                    } finally {
                        DataBufferUtils.release(buffer);
                    }
                });
    }

    private static String contentType(FilePart file) {
        MediaType contentType = file.headers().getContentType();
        return contentType == null ? null : contentType.toString();
    }
}