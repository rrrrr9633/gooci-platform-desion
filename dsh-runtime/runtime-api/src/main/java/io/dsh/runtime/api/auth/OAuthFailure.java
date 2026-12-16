package io.dsh.runtime.api.auth;

public final class OAuthFailure extends RuntimeException {
    private final String code;
    private final int status;
    public OAuthFailure(String code, int status) { super(code); this.code = code; this.status = status; }
    public String code() { return code; }
    public int status() { return status; }
}
