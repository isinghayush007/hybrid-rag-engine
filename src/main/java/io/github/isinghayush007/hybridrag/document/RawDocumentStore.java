package io.github.isinghayush007.hybridrag.document;

import io.github.isinghayush007.hybridrag.config.RagProperties;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Component
public class RawDocumentStore {

    private final Path root;

    public RawDocumentStore(RagProperties properties) {
        this.root = Path.of(properties.storage().path()).toAbsolutePath().normalize();
    }

    public Mono<Void> store(String contentSha256, byte[] content) {
        return Mono.fromRunnable(() -> storeBlocking(contentSha256, content))
                .subscribeOn(Schedulers.boundedElastic())
                .then();
    }

    public Mono<byte[]> load(String contentSha256) {
        return Mono.fromCallable(() -> Files.readAllBytes(pathFor(contentSha256)))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(IOException.class,
                        exception -> new IllegalStateException("Unable to read raw document", exception));
    }

    public Mono<Boolean> delete(String contentSha256) {
        return Mono.fromCallable(() -> Files.deleteIfExists(pathFor(contentSha256)))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(IOException.class,
                        exception -> new IllegalStateException("Unable to delete raw document", exception));
    }

    private void storeBlocking(String contentSha256, byte[] content) {
        Path target = pathFor(contentSha256);
        if (Files.exists(target)) {
            return;
        }
        try {
            Files.createDirectories(root);
            Path temporary = Files.createTempFile(root, contentSha256, ".tmp");
            try {
                Files.write(temporary, content);
                moveAtomically(temporary, target);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to store raw document", exception);
        }
    }

    private Path pathFor(String contentSha256) {
        if (!contentSha256.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Invalid content hash");
        }
        return root.resolve(contentSha256 + ".bin");
    }

    private void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}