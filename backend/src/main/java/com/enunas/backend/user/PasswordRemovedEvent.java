package com.enunas.backend.user;

/** Published when the first Google login of a customer has removed the password of the account. */
public record PasswordRemovedEvent(String email) {
}
