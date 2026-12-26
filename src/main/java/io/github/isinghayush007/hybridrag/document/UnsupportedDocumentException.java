package io.github.isinghayush007.hybridrag.document;

public class UnsupportedDocumentException extends RuntimeException {

    private final String code;

    public UnsupportedDocumentException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
