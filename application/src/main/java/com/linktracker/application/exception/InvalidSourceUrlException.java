package com.linktracker.application.exception;

public class InvalidSourceUrlException extends RuntimeException {

    public InvalidSourceUrlException() {
        super("Expected a GitHub/GitLab project URL or a Stack Overflow question URL");
    }
}
