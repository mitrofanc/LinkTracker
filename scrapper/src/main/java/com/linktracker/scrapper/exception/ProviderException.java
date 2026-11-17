package com.linktracker.scrapper.exception;

public class ProviderException extends RuntimeException {
    private final String code;
    private final int status;
    private final long retryAfter;
    public ProviderException(String code, int status, long retryAfter) {
        super(code);
        this.code = code; this.status = status; this.retryAfter = retryAfter;
    }
    public String code() { return code; }
    public int status() { return status; }
    public long retryAfter() { return retryAfter; }
    public static ProviderException invalidResponse() { return new ProviderException("INVALID_PROVIDER_RESPONSE", 502, 0); }
}
