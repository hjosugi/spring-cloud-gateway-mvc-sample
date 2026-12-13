package io.github.hjosugi.sampleapi.web;

/**
 * Error body. It carries no timestamp or request id, so the same request always
 * gets the same bytes.
 */
public record ApiError(String error, String message) {
}
