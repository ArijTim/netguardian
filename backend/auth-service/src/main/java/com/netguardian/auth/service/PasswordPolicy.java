package com.netguardian.auth.service;

import com.netguardian.common.web.ApiException;

/** ≥ 12 characters, at least one letter and one digit, not equal to the username. Max 128 (BCrypt input bound). */
public final class PasswordPolicy {

    private PasswordPolicy() {
    }

    public static String violation(String password, String username) {
        if (password == null || password.length() < 12) return "At least 12 characters with a letter and a digit";
        if (password.length() > 128) return "At most 128 characters";
        if (!password.chars().anyMatch(Character::isLetter) || !password.chars().anyMatch(Character::isDigit)) {
            return "At least 12 characters with a letter and a digit";
        }
        if (username != null && password.equalsIgnoreCase(username)) return "Must differ from the username";
        return null;
    }

    public static void check(String password, String username, String field) {
        String v = violation(password, username);
        if (v != null) throw ApiException.badRequest("Password too weak.", field, v);
    }
}
