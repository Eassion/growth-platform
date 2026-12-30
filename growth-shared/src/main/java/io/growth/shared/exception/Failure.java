package io.growth.shared.exception;

public class Failure extends RuntimeException {
    public Failure(String code) {
        super(code);
    }

    public static void require(boolean condition, String code) {
        if (!condition) throw new Failure(code);
    }
}
