package com.linktracker.application.exception;

public class InternalApiException extends RuntimeException {
    private final int status;
    public InternalApiException(int status, String code) { super(code); this.status = status; }
    public int status() { return status; }
}
