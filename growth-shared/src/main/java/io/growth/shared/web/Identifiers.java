package io.growth.shared.web;

import io.growth.shared.exception.Failure;

public final class Identifiers {
    private Identifiers() {}

    public static String valid(String id) {
        Failure.require(id.matches("[a-z0-9_-]{1,64}"), "INVALID_ID");
        return id;
    }
}
