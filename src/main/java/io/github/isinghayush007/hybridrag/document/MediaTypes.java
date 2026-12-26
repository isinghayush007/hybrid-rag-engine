package io.github.isinghayush007.hybridrag.document;

final class MediaTypes {

    private MediaTypes() {
    }

    static boolean matches(String contentType, String expected) {
        if (contentType == null) {
            return false;
        }
        int parameterStart = contentType.indexOf(';');
        String mediaType = parameterStart < 0 ? contentType : contentType.substring(0, parameterStart);
        return mediaType.trim().equalsIgnoreCase(expected);
    }
}
