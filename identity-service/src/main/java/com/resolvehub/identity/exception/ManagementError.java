package com.resolvehub.identity.exception;

public class ManagementError extends RuntimeException {
    private final int status;

    public ManagementError(int status, String code) {
        super(code);
        this.status = status;
    }

    public int status() { return status; }

    public static ManagementError conflict() {
        return new ManagementError(409, "MEMBERSHIP_CONFLICT");
    }

    public static ManagementError missing() {
        return new ManagementError(404, "MEMBERSHIP_NOT_FOUND");
    }
}
